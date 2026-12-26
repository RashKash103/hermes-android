package fakegateway

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"slices"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
)

// conn is one client WebSocket. Frames go through an ordered queue drained by
// a single writer, so events reach each client in publish order.
type conn struct {
	s      *Server
	ws     *websocket.Conn
	out    chan []byte
	ctx    context.Context
	cancel context.CancelFunc
	once   sync.Once
	// device is the phone this socket declared (client.capabilities {device}); nil for none or Off.
	// Guarded by the Server's mu.
	device map[string]any
}

// send queues a frame. A peer too slow to keep up is disconnected, like the
// real gateway's fanout overflow (close 1011).
func (c *conn) send(v any) {
	raw, err := json.Marshal(v)
	if err != nil {
		return
	}
	select {
	case c.out <- raw:
	case <-c.ctx.Done():
	default:
		go c.close(websocket.StatusInternalError, "fanout overflow")
	}
}

func (c *conn) writeLoop() {
	for {
		select {
		case raw := <-c.out:
			ctx, cancel := context.WithTimeout(c.ctx, 5*time.Second)
			err := c.ws.Write(ctx, websocket.MessageText, raw)
			cancel()
			if err != nil {
				c.close(websocket.StatusInternalError, "send deadline")
				return
			}
		case <-c.ctx.Done():
			return
		}
	}
}

func (c *conn) close(code websocket.StatusCode, reason string) {
	c.once.Do(func() {
		_ = c.ws.Close(code, reason)
		c.cancel()
	})
}

func (s *Server) serveWS(w http.ResponseWriter, r *http.Request) {
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	loopback := host == "127.0.0.1" || host == "::1"
	var protocols []string
	for _, h := range r.Header.Values("Sec-WebSocket-Protocol") {
		for p := range strings.SplitSeq(h, ",") {
			protocols = append(protocols, strings.TrimSpace(p))
		}
	}
	if len(protocols) == 0 {
		http.Error(w, "ticket required", http.StatusForbidden)
		return
	}
	ws, err := websocket.Accept(w, r, &websocket.AcceptOptions{
		Subprotocols:       []string{"hermes-gateway-v1"},
		InsecureSkipVerify: true, // Origin is checked below, like Hermes does after accept.
	})
	if err != nil {
		return
	}
	ws.SetReadLimit(32 << 20)
	var tickets []string
	base := false
	for _, p := range protocols {
		if p == "hermes-gateway-v1" {
			base = true
		} else if t, ok := strings.CutPrefix(p, "hermes-gateway-ticket."); ok {
			tickets = append(tickets, t)
		}
	}
	if !loopback || r.Header.Get("Origin") != "" || !base || len(tickets) != 1 || !s.redeem(tickets[0]) {
		_ = ws.Close(4403, "forbidden")
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	c := &conn{s: s, ws: ws, ctx: ctx, cancel: cancel, out: make(chan []byte, 4096)}
	go c.writeLoop()
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		_ = ws.Close(1013, "closed")
		cancel()
		return
	}
	s.conns[c] = struct{}{}
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		delete(s.conns, c)
		for _, sess := range s.sessions {
			delete(sess.subs, c)
		}
		s.mu.Unlock()
		cancel()
	}()

	s.mu.Lock()
	skin := s.skin.payload
	s.mu.Unlock()
	c.send(map[string]any{"jsonrpc": "2.0", "method": "event", "params": map[string]any{
		"type": "gateway.ready",
		"payload": map[string]any{
			"skin": skin, "skin_etag": "fake-" + skin["name"].(string), "change_events": true, "heartbeat": true,
			"replay_epoch": s.InstanceID[:8], "resumed_handshake": true, "session_authority": true, "reply_surface": true,
		},
	}})
	for {
		_, raw, err := ws.Read(ctx)
		if err != nil {
			return
		}
		s.mu.Lock()
		s.received = append(s.received, json.RawMessage(slices.Clone(raw)))
		s.mu.Unlock()
		var f struct {
			ID     json.RawMessage `json:"id"`
			Method string          `json:"method"`
			Params json.RawMessage `json:"params"`
			Result json.RawMessage `json:"result"`
			Error  json.RawMessage `json:"error"`
		}
		if err := json.Unmarshal(raw, &f); err != nil {
			c.send(map[string]any{"jsonrpc": "2.0", "id": nil, "error": map[string]any{"code": -32700, "message": "parse error"}})
			continue
		}
		if f.Method == "" {
			// A response to a server request.
			s.answerServerRequest(f.ID, f.Result, f.Error)
			continue
		}
		go func() {
			result, rpcErr := s.dispatch(c, f.Method, f.Params)
			if len(f.ID) == 0 {
				return
			}
			resp := map[string]any{"jsonrpc": "2.0", "id": f.ID}
			if rpcErr != nil {
				resp["error"] = rpcErr
			} else {
				resp["result"] = result
			}
			c.send(resp)
		}()
	}
}

// rpcError is the JSON-RPC error object.
type rpcError struct {
	Code    int            `json:"code"`
	Message string         `json:"message"`
	Data    map[string]any `json:"data,omitempty"`
}

func unknownMethod(m string) *rpcError {
	return &rpcError{Code: -32601, Message: "unknown method: " + m + " — not available on this Hermes backend", Data: map[string]any{"reason": "unknown_method"}}
}

func refusal(reason string, extra map[string]any) *rpcError {
	data := map[string]any{"reason": reason}
	for k, v := range extra {
		data[k] = v
	}
	return &rpcError{Code: 4001, Message: reason, Data: data}
}

// decode unmarshals params, refusing keys outside allowed like the authority does.
func decode(params json.RawMessage, allowed []string, into any) *rpcError {
	if len(params) == 0 || string(params) == "null" {
		params = json.RawMessage("{}")
	}
	var keys map[string]json.RawMessage
	if err := json.Unmarshal(params, &keys); err != nil {
		return refusal("invalid_params", nil)
	}
	var bad []string
	for k := range keys {
		if !slices.Contains(allowed, k) {
			bad = append(bad, k)
		}
	}
	if len(bad) > 0 {
		sort.Strings(bad)
		return refusal("invalid_params", map[string]any{"fields": bad})
	}
	if into != nil {
		if err := json.Unmarshal(params, into); err != nil {
			return refusal("invalid_params", map[string]any{"detail": err.Error()})
		}
	}
	return nil
}

var serverRequestKinds = []string{"approval", "clarify", "secret", "sudo"}

func (s *Server) dispatch(c *conn, method string, params json.RawMessage) (any, *rpcError) {
	if v, err, ok := s.adminCall(method, params); ok {
		return v, err
	}
	switch method {
	case "gateway.ping":
		return map[string]any{"ok": true}, nil
	case "client.capabilities":
		var p struct {
			Device map[string]any `json:"device"`
		}
		if e := decode(params, []string{"server_requests", "desktop_local", "client", "device"}, &p); e != nil {
			return nil, e
		}
		if c != nil && strings.Contains(string(params), `"device"`) {
			s.declareDevice(c, p.Device)
		}
		return map[string]any{"server_requests": serverRequestKinds, "declines_not_shown": true, "device_bridge": true}, nil
	case "client.hello":
		var p struct {
			Watermarks    map[string]int64  `json:"watermarks"`
			SessionEpochs map[string]string `json:"session_epochs"`
		}
		if e := decode(params, []string{"capabilities", "watermarks", "session_epochs", "replay_epoch", "session_profiles"}, &p); e != nil {
			return nil, e
		}
		var replays []any
		for sid, mark := range p.Watermarks {
			replays = append(replays, s.eventsSince(sid, mark, p.SessionEpochs[sid]))
		}
		return map[string]any{
			"capabilities_result": map[string]any{"server_requests": serverRequestKinds, "declines_not_shown": true},
			"skin_etag":           "fake", "per_session_replay": replays, "open_requests": s.openRequests(""),
		}, nil
	case "runtime.describe":
		return map[string]any{
			"instance_id": s.InstanceID, "profile_id": s.ProfileID, "authority_epoch": 3,
			"capabilities": []string{"durable-admission-v1", "event-replay-v1", "session-client-v1", "session-transcript-v1",
				"session-list-picker-v1", "session-list-cursor-v1", "client-identity-v1"},
			"session_create": map[string]any{
				"sources":    []string{"acp", "cli", "gui", "oneshot", "tool", "tui"},
				"parameters": []string{"client", "model", "project_id", "reasoning", "request_id", "source", "title"},
			},
		}, nil
	case "session.create":
		var p struct {
			Source    string  `json:"source"`
			Title     string  `json:"title"`
			ProjectID *string `json:"project_id"`
		}
		if e := decode(params, []string{"client", "model", "project_id", "reasoning", "request_id", "source", "title", "profile"}, &p); e != nil {
			return nil, e
		}
		if p.Source == "" {
			p.Source = "cli"
		}
		// gateway/session_policy.py:508-511: row metadata only, never checked against projects.db.
		if p.ProjectID != nil && (strings.TrimSpace(*p.ProjectID) == "" || len(*p.ProjectID) > 256) {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"project_id"}})
		}
		sess := s.newSession(p.Source, p.Title)
		s.mu.Lock()
		sess.projectID = p.ProjectID
		s.mu.Unlock()
		return s.subscribe(c, sess.id, false)
	case "session.resume":
		var p struct {
			SessionID string `json:"session_id"`
			Display   bool   `json:"display_projection"`
		}
		if e := decode(params, []string{"session_id", "profile", "title", "latest", "workspace", "source", "editor",
			"defer_history", "omit_messages", "cols", "display_projection"}, &p); e != nil {
			return nil, e
		}
		return s.subscribe(c, p.SessionID, p.Display)
	case "session.detach":
		var p struct {
			SessionID      string `json:"session_id"`
			SubscriptionID string `json:"subscription_id"`
		}
		if e := decode(params, []string{"session_id", "subscription_id", "end_reason", "reset_to_session_id"}, &p); e != nil {
			return nil, e
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		sess := s.sessions[p.SessionID]
		detached := sess != nil && sess.subs[c] != ""
		if detached {
			delete(sess.subs, c)
		}
		return map[string]any{"session_id": p.SessionID, "subscription_id": p.SubscriptionID, "detached": detached}, nil
	case "session.list":
		var p sessionListParams
		if e := decode(params, []string{"profile", "scope", "limit", "title", "include_hidden", "workspace", "picker", "query", "cursor"}, &p); e != nil {
			return nil, e
		}
		return s.listSessions(p), nil
	case "session.active_list":
		if e := decode(params, []string{"profile", "current_session_id"}, nil); e != nil {
			return nil, e
		}
		return s.activeList(), nil
	case "session.events.since":
		var p struct {
			SessionID    string `json:"session_id"`
			LastSequence int64  `json:"last_sequence"`
			ReplayEpoch  string `json:"replay_epoch"`
		}
		if e := decode(params, []string{"session_id", "last_sequence", "last_seen", "replay_epoch"}, &p); e != nil {
			return nil, e
		}
		if !s.exists(p.SessionID) {
			return nil, refusal("not_found", nil)
		}
		return s.eventsSince(p.SessionID, p.LastSequence, p.ReplayEpoch), nil
	case "session.transcript":
		var p struct {
			SessionID  string `json:"session_id"`
			SubagentID string `json:"subagent_id"`
			Cursor     string `json:"cursor"`
			Limit      int    `json:"limit"`
			Order      string `json:"order"`
		}
		if e := decode(params, []string{"session_id", "subagent_id", "cursor", "limit", "order", "inline_images"}, &p); e != nil {
			return nil, e
		}
		if p.SubagentID != "" {
			if p.Limit <= 0 || p.Limit > 500 {
				p.Limit = 100
			}
			return s.childTranscript(p.SessionID, p.SubagentID, p.Cursor, p.Limit)
		}
		return s.transcript(p.SessionID, p.Limit, p.Order)
	case "image.attach_bytes", "media.attach_bytes":
		var p struct {
			SessionID string `json:"session_id"`
			Content   string `json:"content_base64"`
			Data      string `json:"data"`
			Filename  string `json:"filename"`
		}
		if e := decode(params, []string{"session_id", "content_base64", "data", "filename", "ext"}, &p); e != nil {
			return nil, e
		}
		kind := "image"
		if method == "media.attach_bytes" {
			kind = "media"
		}
		return s.attachBytes(p.SessionID, kind, p.Content+p.Data, p.Filename)
	case "plugin.hermes-android.input_image":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		var p struct {
			Path string `json:"path"`
		}
		if e := decode(params, []string{"path"}, &p); e != nil {
			return nil, e
		}
		return s.inputImage(p.Path), nil
	case "file.attach":
		var p struct {
			SessionID string `json:"session_id"`
			DataURL   string `json:"data_url"`
			Name      string `json:"name"`
		}
		if e := decode(params, []string{"session_id", "path", "data_url", "name"}, &p); e != nil {
			return nil, e
		}
		return s.attachFile(p.SessionID, p.DataURL, p.Name)
	case "image.detach":
		var p struct {
			SessionID string `json:"session_id"`
			Path      string `json:"path"`
		}
		if e := decode(params, []string{"session_id", "path"}, &p); e != nil {
			return nil, e
		}
		return s.detach(p.SessionID, p.Path)
	case "process.list":
		var p struct {
			SessionID string `json:"session_id"`
		}
		if e := decode(params, []string{"session_id", "profile"}, &p); e != nil {
			return nil, e
		}
		return s.listProcesses(p.SessionID)
	case "session.control", "session.control.read":
		var p struct {
			SessionID string         `json:"session_id"`
			Action    string         `json:"action"`
			Args      map[string]any `json:"args"`
		}
		if e := decode(params, []string{"session_id", "action", "args", "profile"}, &p); e != nil {
			return nil, e
		}
		if method == "session.control.read" {
			return s.controlRead(p.SessionID)
		}
		return s.controlAction(p.SessionID, p.Action, p.Args)
	case "prompt.btw":
		var p struct {
			SessionID string `json:"session_id"`
			Text      string `json:"text"`
		}
		if e := decode(params, []string{"session_id", "text", "attachments"}, &p); e != nil {
			return nil, e
		}
		return s.btw(p.SessionID, p.Text)
	case "cron.manage":
		return s.cronManage(params)
	case "session.context_breakdown":
		var p struct {
			SessionID string `json:"session_id"`
		}
		if e := decode(params, []string{"session_id"}, &p); e != nil {
			return nil, e
		}
		return s.contextBreakdown(p.SessionID)
	case "rollback.list", "rollback.diff", "rollback.restore":
		var p struct {
			SessionID string `json:"session_id"`
			Hash      string `json:"hash"`
			FilePath  string `json:"file_path"`
		}
		if e := decode(params, []string{"session_id", "hash", "file_path", "all", "profile"}, &p); e != nil {
			return nil, e
		}
		switch method {
		case "rollback.list":
			return s.listCheckpoints(p.SessionID)
		case "rollback.diff":
			return s.diffCheckpoint(p.SessionID, p.Hash)
		}
		return s.restoreCheckpoint(p.SessionID, p.Hash, p.FilePath)
	case "process.kill":
		var p struct {
			SessionID string `json:"session_id"`
			ProcessID string `json:"process_id"`
		}
		if e := decode(params, []string{"session_id", "process_id", "profile"}, &p); e != nil {
			return nil, e
		}
		if p.ProcessID == "" {
			return nil, &rpcError{Code: 4012, Message: "process_id required"}
		}
		return s.killProcess(p.SessionID, p.ProcessID)
	case "subagent.list":
		var p struct {
			SessionID string `json:"session_id"`
		}
		if e := decode(params, []string{"session_id"}, &p); e != nil {
			return nil, e
		}
		return s.listChildren(p.SessionID)
	case "subagent.steer", "subagent.interrupt":
		var p struct {
			SessionID  string `json:"session_id"`
			SubagentID string `json:"subagent_id"`
			Text       string `json:"text"`
		}
		if e := decode(params, []string{"session_id", "subagent_id", "text"}, &p); e != nil {
			return nil, e
		}
		if p.SubagentID == "" {
			return nil, &rpcError{Code: 4000, Message: "subagent_id required"}
		}
		if method == "subagent.steer" {
			return s.steerChild(p.SessionID, p.SubagentID, p.Text)
		}
		return s.interruptChild(p.SessionID, p.SubagentID)
	case "prompt.submit":
		var p struct {
			SessionID    string `json:"session_id"`
			Text         string `json:"text"`
			SubmissionID string `json:"submission_id"`
			InputID      string `json:"input_id"`
			TruncateRow  int64  `json:"truncate_before_row_id"`
			Confirm      bool   `json:"confirm_truncate"`
		}
		if e := decode(params, []string{"session_id", "text", "submission_id", "input_id", "attachments", "queued",
			"model_override", "display_kind", "title_preview", "profile", "truncate_before_row_id", "confirm_truncate",
			"confirm_empty_truncate", "confirm_deep_truncate", "surface", "voice_context", "voice_turn", "interrupted"}, &p); e != nil {
			return nil, e
		}
		if p.TruncateRow != 0 {
			if e := s.truncate(p.SessionID, p.TruncateRow, p.Confirm); e != nil {
				return nil, e
			}
		}
		return s.submit(c, p.SessionID, p.Text, p.SubmissionID+p.InputID)
	case "prompt.cancel", "prompt.steer_queued", "prompt.receipt":
		var p struct {
			SessionID   string `json:"session_id"`
			AdmissionID string `json:"admission_id"`
		}
		if e := decode(params, []string{"session_id", "admission_id", "profile", "include_result"}, &p); e != nil {
			return nil, e
		}
		return s.queuedControl(c, method, p.SessionID, p.AdmissionID)
	case "session.interrupt":
		var p struct {
			SessionID           string `json:"session_id"`
			ExecutionGeneration int64  `json:"execution_generation"`
		}
		if e := decode(params, []string{"session_id", "execution_generation", "hold_queue"}, &p); e != nil {
			return nil, e
		}
		return s.interrupt(p.SessionID, p.ExecutionGeneration)
	case "session.steer":
		var p struct {
			SessionID           string `json:"session_id"`
			ExecutionGeneration int64  `json:"execution_generation"`
			Text                string `json:"text"`
		}
		if e := decode(params, []string{"session_id", "execution_generation", "text", "voice_aside", "attachments"}, &p); e != nil {
			return nil, e
		}
		return s.steer(p.SessionID, p.ExecutionGeneration, p.Text)
	case "approval.respond", "clarify.respond":
		var p struct {
			SessionID           string `json:"session_id"`
			ExecutionGeneration int64  `json:"execution_generation"`
			PromptID            string `json:"prompt_id"`
			Choice              string `json:"choice"`
			Answer              string `json:"answer"`
			Include             []int  `json:"include"`
		}
		allowed := []string{"session_id", "execution_generation", "prompt_id", "choice", "include"}
		if method == "clarify.respond" {
			allowed = []string{"session_id", "execution_generation", "prompt_id", "answer"}
		}
		if e := decode(params, allowed, &p); e != nil {
			return nil, e
		}
		answer := p.Choice
		if method == "clarify.respond" {
			answer = p.Answer
		}
		return s.respondPrompt(c, p.SessionID, p.PromptID, p.ExecutionGeneration, strings.TrimSuffix(method, ".respond"), answer, p.Include)
	case "config.set":
		// Only the per-session reasoning switch (gateway/session_busy_controls.py:111-129).
		var p struct {
			SessionID string `json:"session_id"`
			Key       string `json:"key"`
			Value     string `json:"value"`
		}
		if e := decode(params, []string{"session_id", "key", "value", "profile"}, &p); e != nil {
			return nil, e
		}
		if p.Key != "show_reasoning" || !s.exists(p.SessionID) {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"key"}})
		}
		on := "0"
		switch strings.ToLower(p.Value) {
		case "on", "1", "true":
			on = "1"
		}
		return map[string]any{"key": "show_reasoning", "value": on, "scope": "session"}, nil
	case "session.mutate":
		var p struct {
			SessionID        string          `json:"session_id"`
			RequestID        string          `json:"request_id"`
			ExpectedRevision int64           `json:"expected_revision"`
			Operation        string          `json:"operation"`
			Payload          json.RawMessage `json:"payload"`
			ExpectedGen      *int64          `json:"expected_generation"`
		}
		if e := decode(params, []string{"session_id", "request_id", "expected_revision", "operation", "payload", "expected_generation"}, &p); e != nil {
			return nil, e
		}
		return s.mutate(p.SessionID, p.ExpectedRevision, p.ExpectedGen, p.Operation, p.Payload)
	case "projects.list", "projects.get", "projects.create", "projects.update", "projects.archive", "projects.delete",
		"projects.tree", "projects.project_sessions":
		return s.projectMethod(method, params)
	case "llm.oneshot":
		var p struct {
			Instructions string `json:"instructions"`
			Input        string `json:"input"`
		}
		if e := decode(params, []string{"profile", "template", "instructions", "input", "variables", "task", "temperature", "max_tokens", "session_id"}, &p); e != nil {
			return nil, e
		}
		return map[string]any{"text": s.oneshot(p.Instructions, p.Input)}, nil
	case pluginPromptsMethod:
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.pluginPrompts(), nil
	case "plugin.hermes-android.image":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		var p struct {
			URL string `json:"url"`
		}
		if e := decode(params, []string{"url"}, &p); e != nil {
			return nil, e
		}
		return fakeCover(p.URL), nil
	case "plugin.hermes-android.phone_ask", "plugin.hermes-android.phone_answer":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.phoneAskCall(strings.TrimPrefix(method, "plugin.hermes-android."), params)
	case "plugin.hermes-android.memory_verdict":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.memoryVerdict(params)
	case "display.status", "display.thumbnail":
		return s.displayCall(method), nil
	case "session.archive", "session.delete":
		// Hermes v1.0.8's serve mode, as deployed: both refused as unknown (serve_handler_ledger.json).
		return nil, unknownMethod(method)
	case "plugin.hermes-android.make_image", "plugin.hermes-android.pictures", "plugin.hermes-android.picture", "plugin.hermes-android.delete_picture":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.pictureCall(strings.TrimPrefix(method, "plugin.hermes-android."), params)
	case "plugin.hermes-android.kanban":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return kanbanBoard(params)
	case "plugin.hermes-android.search_messages":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.searchMessages(params)
	case "plugin.hermes-android.archive_session", "plugin.hermes-android.delete_session":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.pluginArchiveOrDelete(method, params)
	case "plugin.hermes-android.about":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return map[string]any{"hermes": "1.1.1", "commit": "4f19896848cf"}, nil
	case "plugin.hermes-android.progress":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.listProgress(params)
	case "plugin.hermes-android.archived_sessions":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.archivedSessions(params)
	case "plugin.hermes-android.set_temporary", "plugin.hermes-android.end_temporary":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.temporary(method, params)
	case "plugin.hermes-android.thread_flags":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.threadFlags(params)
	case "plugin.hermes-android.cron_jobs":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.cronJobs()
	case "plugin.hermes-android.cron_runs":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.cronRunsOf(params)
	case "plugin.hermes-android.cron_run_of":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.cronRunOf(params)
	case "plugin.hermes-android.artifacts":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.listArtifacts(), nil
	case "plugin.hermes-android.archive_artifact", "plugin.hermes-android.delete_artifact":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		var p struct {
			ID       string `json:"id"`
			Archived bool   `json:"archived"`
		}
		if e := decode(params, []string{"id", "archived"}, &p); e != nil {
			return nil, e
		}
		return s.putAwayArtifact(p.ID, p.Archived, method == "plugin.hermes-android.delete_artifact"), nil
	case "plugin.hermes-android.artifact":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		var p struct {
			ID  string `json:"id"`
			Ref string `json:"ref"`
		}
		if e := decode(params, []string{"id", "ref"}, &p); e != nil {
			return nil, e
		}
		return s.storedArtifact(p.ID, p.Ref), nil
	case "plugin.hermes-android.refresh_artifact":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.refreshArtifact(params)
	case "plugin.hermes-android.voice_status", "plugin.hermes-android.voice_session",
		"plugin.hermes-android.voice_release", "plugin.hermes-android.speak", "plugin.hermes-android.voice_sample":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		return s.voice(method, params)
	case "plugin.hermes-android.pull_request":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		var p struct {
			URL string `json:"url"`
		}
		if e := decode(params, []string{"url", "profile"}, &p); e != nil {
			return nil, e
		}
		// Any pull request is the same one here: open, its checks partly through.
		return map[string]any{
			"url": p.URL, "repo": "example/garden", "number": 26, "title": "Plant peas in March", "state": "open",
			"author": "sam", "additions": 42, "deletions": 3, "files": 2, "comments": 1, "updated_at": "2026-12-23T10:00:00Z",
			"checks": map[string]int{"passed": 3, "failed": 0, "running": 1},
		}, nil
	case "plugin.hermes-android.transcribe":
		if s.opts.NoPlugin {
			return nil, unknownMethod(method)
		}
		var p struct {
			Audio string `json:"audio_base64"`
			Ext   string `json:"ext"`
		}
		if e := decode(params, []string{"audio_base64", "ext"}, &p); e != nil {
			return nil, e
		}
		// The fake hears the same words every time; it says how much audio it got.
		n := len(p.Audio) * 3 / 4
		if n == 0 {
			return map[string]any{"error": "audio is missing or too long"}, nil
		}
		return map[string]any{"text": fmt.Sprintf("Voice note of %d bytes: remind me to call Sam", n)}, nil
	case "commands.catalog":
		if e := decode(params, []string{"session_id", "profile"}, nil); e != nil {
			return nil, e
		}
		return fakeCatalog(), nil
	case "slash.exec":
		return s.slashExec(params)
	case "command.dispatch":
		return s.commandDispatch(params)
	case "model.options":
		var p struct {
			SessionID string `json:"session_id"`
			Refresh   bool   `json:"refresh"`
		}
		if e := decode(params, []string{"profile", "session_id", "explicit_only", "include_unconfigured", "refresh", "picker_usage"}, &p); e != nil {
			return nil, e
		}
		return s.modelOptions(p.SessionID, p.Refresh)
	case "provider.auth.status":
		// The fake signs in to no provider by OAuth: nothing to watch (provider_auth_monitor.py
		// leaves out the absent ones).
		return map[string]any{"providers": []any{}}, nil
	case "provider.auth.refresh":
		var p struct {
			Provider string `json:"provider"`
		}
		if e := decode(params, []string{"provider", "profile"}, &p); e != nil {
			return nil, e
		}
		if p.Provider == "" {
			return nil, &rpcError{Code: 4002, Message: "provider is required"}
		}
		return map[string]any{"health": map[string]any{"provider": p.Provider, "provider_label": p.Provider, "status": "absent",
			"cli_command": "hermes auth add " + p.Provider, "checked_at": float64(time.Now().Unix())}}, nil
	default:
		return nil, unknownMethod(method)
	}
}

func (s *Server) exists(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.sessions[id] != nil
}

func fmtID(prefix string) string { return fmt.Sprintf("%s_%s", prefix, randomHex(6)) }
