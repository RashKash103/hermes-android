package fakegateway

import (
	"context"
	"encoding/json"
	"fmt"
	"sort"
	"strconv"
	"strings"
	"time"
)

const ringSize = 512

// message is a stored row as Hermes keeps it: assistant rows may carry tool_calls and
// reasoning, and each tool result is its own row.
type message struct {
	Role       string     `json:"role"`
	Content    string     `json:"content"`
	RowID      int64      `json:"row_id"`
	Timestamp  float64    `json:"timestamp"`
	ToolCalls  []toolCall `json:"tool_calls,omitempty"`
	ToolCallID string     `json:"tool_call_id,omitempty"`
	ToolName   string     `json:"tool_name,omitempty"`
	Reasoning  string     `json:"reasoning,omitempty"`
}

type toolCall struct {
	ID       string `json:"id"`
	Type     string `json:"type"`
	Function struct {
		Name      string `json:"name"`
		Arguments string `json:"arguments"`
	} `json:"function"`
}

// skillInvocation is a skill turn as the user typed it, "/name instruction", the way Hermes shows
// one in history (session_rules/turns.py describe_skill_invocation).
func skillInvocation(m message) (string, bool) {
	const prefix = `[IMPORTANT: The user has invoked the "`
	const instruction = "The user has provided the following instruction alongside the skill invocation: "
	if m.Role != "user" || !strings.HasPrefix(m.Content, prefix) {
		return "", false
	}
	rest := m.Content[len(prefix):]
	end := strings.IndexByte(rest, '"')
	if end < 0 {
		return "", false
	}
	out := "/" + rest[:end]
	if i := strings.Index(m.Content, instruction); i >= 0 {
		out += " " + strings.TrimSpace(m.Content[i+len(instruction):])
	}
	return out, true
}

// displayMessages projects stored rows the way Hermes' TUI does for display_projection
// (tui_gateway/session_history.py _history_to_messages): tool rows become {name, context, args}
// without their output, assistant rows keep their reasoning, and empty rows are dropped.
func displayMessages(msgs []message) []map[string]any {
	calls := map[string]toolCall{}
	out := []map[string]any{}
	for _, m := range msgs {
		for _, c := range m.ToolCalls {
			calls[c.ID] = c
		}
		switch m.Role {
		case "tool":
			name := m.ToolName
			var args map[string]any
			if c, ok := calls[m.ToolCallID]; ok {
				name = c.Function.Name
				_ = json.Unmarshal([]byte(c.Function.Arguments), &args)
			}
			if name == "" {
				name = "tool"
			}
			row := map[string]any{"role": "tool", "name": name, "context": "", "tool_call_id": m.ToolCallID, "timestamp": m.Timestamp}
			if cmd, ok := args["command"].(string); ok {
				row["context"] = cmd
			}
			if len(args) > 0 {
				row["args"] = args
			}
			out = append(out, row)
		case "user", "assistant":
			if strings.TrimSpace(m.Content) == "" && m.Reasoning == "" {
				continue
			}
			row := map[string]any{"role": m.Role, "text": m.Content, "timestamp": m.Timestamp, "row_id": m.RowID}
			if invocation, ok := skillInvocation(m); ok {
				row["text"], row["display_kind"] = invocation, "skill_invocation"
			}
			if m.Reasoning != "" {
				row["reasoning"] = m.Reasoning
			}
			out = append(out, row)
		}
	}
	return out
}

type event struct {
	params map[string]any
	seq    int64
}

type prompt struct {
	kind       string // approval or clarify
	payload    map[string]any
	generation int64
	answer     chan string
	opened     time.Time
	// kept is a job card's answered selection (approval.respond include), set before answer is sent.
	kept []int
}

type serverRequest struct {
	id        string
	method    string
	params    map[string]any
	sessionID string
	answer    chan json.RawMessage
}

type session struct {
	id         string
	title      string
	source     string
	startedAt  float64
	lastActive float64
	messages   []message
	nextRow    int64
	events     []event
	seq        int64
	epoch      string
	revision   int64
	model      string // "" is the profile default
	provider   string
	effort     string
	generation int64
	running    bool
	cancelTurn context.CancelFunc
	admission  string
	steers     []string
	children   map[string]*child // delegated children by subagent_id
	procs      map[string]*process
	attached   []string // files queued for the next turn
	// submissions maps each submission id to its admission: a repeat is the same turn.
	submissions map[string]string
	// queue is what was sent while a turn ran, waiting in order (Hermes 1.1's admissions FIFO);
	// admissions is where each sent message stands, for prompt.receipt.
	queue      []queued
	admissions map[string]*admissionState
	// started is the submission that started the running turn, and its text (message.start).
	started, startedText string
	prompts              map[string]*prompt
	srqs                 map[string]*serverRequest
	subs                 map[*conn]string // conn -> subscription id
	deleted              bool
	archived             bool // out of session.list and the project tree, as Hermes' archived flag
	// projectID is the row's project_id: nil infers from folders, "" is detached (Home).
	projectID *string
	pinned    bool // the sidebar pin (session.mutate sidebar {pinned})
	hidden    bool // out of session.list unless include_hidden (sidebar {hidden})
	// readAt is Hermes' last_read_at watermark: nil never tracked (read), 0 marked unread.
	readAt      *float64
	checkpoints []*checkpoint
	control     *sessionControl
}

func (s *Server) newSession(source, title string) *session {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.newSessionLocked(source, title)
}

func (s *Server) newSessionLocked(source, title string) *session {
	now := float64(time.Now().UnixMilli()) / 1000
	sess := &session{
		id: time.Now().UTC().Format("20060102_150405_") + randomHex(4), title: title, source: source,
		startedAt: now, lastActive: now, epoch: randomHex(8), revision: 1,
		prompts: map[string]*prompt{}, srqs: map[string]*serverRequest{}, subs: map[*conn]string{},
	}
	s.sessions[sess.id] = sess
	s.order = append(s.order, sess.id)
	return sess
}

// CreateSession adds a session directly, e.g. to stand in for a Matrix DM.
func (s *Server) CreateSession(source, title string, history ...string) string {
	sess := s.newSession(source, title)
	s.mu.Lock()
	defer s.mu.Unlock()
	for i, text := range history {
		role := "user"
		if i%2 == 1 {
			role = "assistant"
		}
		sess.appendMessage(role, text)
	}
	return sess.id
}

func (sess *session) appendMessage(role, content string) {
	sess.appendRow(message{Role: role, Content: content})
}

func (sess *session) appendRow(m message) {
	sess.nextRow++
	now := float64(time.Now().UnixMilli()) / 1000
	m.RowID, m.Timestamp = sess.nextRow, now
	sess.messages = append(sess.messages, m)
	sess.lastActive = now
}

func (s *Server) subscribe(c *conn, id string, display bool) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil || sess.deleted {
		return nil, refusal("not_found", nil)
	}
	sub, ok := sess.subs[c]
	if !ok {
		sub = fmtID("sub")
		sess.subs[c] = sub
	}
	snap := s.snapshotLocked(sess, sub)
	if display {
		snap["display_messages"] = displayMessages(sess.messages)
	}
	return snap, nil
}

func (s *Server) snapshotLocked(sess *session, sub string) map[string]any {
	prompts := []any{}
	for _, p := range sess.prompts {
		prompts = append(prompts, p.payload)
	}
	return map[string]any{
		"session_id": sess.id, "stored_session_id": sess.id,
		"messages": append([]message{}, sess.messages...), "messages_omitted": nil, "display_messages": nil,
		"message_count": len(sess.messages), "running": sess.running, "authority_epoch": 3,
		"replay_epoch": sess.epoch, "last_sequence": sess.seq, "subscription_id": sub,
		"revision": sess.revision, "execution_generation": sess.generation,
		"pending": []any{}, "queue_held": nil, "prompts": prompts,
		"info":          sess.infoLocked(),
		"open_requests": s.openRequestsLocked(sess.id),
	}
}

type sessionListParams struct {
	Scope  string `json:"scope"`
	Limit  int    `json:"limit"`
	Picker bool   `json:"picker"`
	Query  string `json:"query"`
	Cursor string `json:"cursor"`
	// IncludeHidden lists hidden threads too, as Hermes' include_hidden.
	IncludeHidden bool `json:"include_hidden"`
}

// unread is Hermes' rule (persistence/sqlite/conversation/_store/sessions.py session_unread):
// activity after the last_read_at watermark, none tracked being read.
func (sess *session) unread() bool {
	return sess.readAt != nil && sess.lastActive > *sess.readAt
}

func (s *Server) listSessions(p sessionListParams) map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	var list []*session
	for _, id := range s.order {
		sess := s.sessions[id]
		if sess.deleted || sess.archived || (sess.hidden && !p.IncludeHidden) {
			continue
		}
		// As Hermes: a thread working now is left to session.active_list and the project tree.
		if p.Scope == "stored" && p.Query == "" && sess.running {
			continue
		}
		if p.Query != "" && !strings.Contains(strings.ToLower(sess.title+" "+lastText(sess)), strings.ToLower(p.Query)) {
			continue
		}
		list = append(list, sess)
	}
	sort.SliceStable(list, func(i, j int) bool { return list[i].lastActive > list[j].lastActive })
	limit := p.Limit
	if limit <= 0 || limit > 200 {
		limit = 200
	}
	start := 0
	if p.Cursor != "" {
		for i, sess := range list {
			if sess.id == p.Cursor {
				start = i
			}
		}
	}
	var next any
	end := min(start+limit, len(list))
	if end < len(list) {
		next = list[end].id
	}
	rows := []map[string]any{}
	for _, sess := range list[start:end] {
		row := map[string]any{
			"session_id": sess.id, "id": sess.id, "title": nullable(sess.title), "source": sess.source,
			"started_at": sess.startedAt, "message_count": len(sess.messages), "running": sess.running, "model": "fake-model",
		}
		if p.Picker {
			row["preview"] = firstUserText(sess)
			row["last_reply"] = lastText(sess)
			row["last_active_at"] = sess.lastActive
			row["pinned"] = sess.pinned
		}
		rows = append(rows, row)
	}
	out := map[string]any{"sessions": rows, "scope": p.Scope}
	if p.Scope == "stored" {
		out["next_cursor"] = next
	}
	return out
}

func (s *Server) activeList() map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	rows := []map[string]any{}
	for _, id := range s.order {
		sess := s.sessions[id]
		if sess.deleted {
			continue
		}
		status := "idle"
		if len(sess.prompts) > 0 {
			status = "waiting"
		} else if sess.running {
			status = "working"
		}
		rows = append(rows, map[string]any{"id": sess.id, "title": sess.title, "status": status, "source": sess.source,
			"message_count": len(sess.messages), "last_active": sess.lastActive, "started_at": sess.startedAt,
			"preview": firstUserText(sess), "model": "fake-model", "current": false, "session_key": nil})
	}
	return map[string]any{"sessions": rows}
}

func nullable(s string) any {
	if s == "" {
		return nil
	}
	return s
}

func firstUserText(sess *session) string {
	for _, m := range sess.messages {
		if m.Role == "user" {
			return m.Content
		}
	}
	return ""
}

// lastText is the newest message as Hermes shapes last_reply (_shape_preview): newlines made
// spaces, cut to 60 characters.
func lastText(sess *session) string {
	if len(sess.messages) == 0 {
		return ""
	}
	text := strings.TrimSpace(sess.messages[len(sess.messages)-1].Content)
	text = strings.NewReplacer("\n", " ", "\r", " ").Replace(text)
	if r := []rune(text); len(r) > 60 {
		return string(r[:60]) + "..."
	}
	return text
}

func (s *Server) transcript(id string, limit int, order string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil || sess.deleted {
		return nil, refusal("not_found", nil)
	}
	if limit <= 0 || limit > 500 {
		limit = 100
	}
	msgs := sess.messages
	if order == "latest" && len(msgs) > limit {
		msgs = msgs[len(msgs)-limit:]
	} else if len(msgs) > limit {
		msgs = msgs[:limit]
	}
	// The rows are session.resume's display rows (tui_gateway/contracts/canonical_stored_reads.py):
	// text, reasoning, and tool rows with their arguments.
	rows := displayMessages(msgs)
	for _, r := range rows {
		r["row_kind"] = "message"
	}
	return map[string]any{"session_id": id, "rows": rows, "next_cursor": nil, "reset": false}, nil
}

// publishLocked stamps an event, adds it to the replay ring and fans it out.
func (s *Server) publishLocked(sess *session, typ string, payload map[string]any) {
	sess.seq++
	params := map[string]any{"type": typ, "session_id": sess.id, "payload": payload, "replay_epoch": sess.epoch, "seq": sess.seq}
	if sess.running {
		params["authority_epoch"] = 3
		params["execution_generation"] = sess.generation
		params["admission_id"] = sess.admission
	}
	sess.events = append(sess.events, event{params: params, seq: sess.seq})
	if len(sess.events) > ringSize {
		sess.events = sess.events[len(sess.events)-ringSize:]
	}
	frame := map[string]any{"jsonrpc": "2.0", "method": "event", "params": params}
	for c := range sess.subs {
		c.send(frame)
	}
}

func (s *Server) publish(sess *session, typ string, payload map[string]any) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.publishLocked(sess, typ, payload)
}

func (s *Server) eventsSince(id string, last int64, epoch string) map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	out := map[string]any{"events": []any{}, "truncated": false, "snapshot_required": false, "count": 0, "open_requests": []any{}}
	if sess == nil {
		out["session_id"] = id
		out["error"] = "not_found"
		return out
	}
	out["session_id"] = id
	out["latest_seq"], out["last_sequence"] = sess.seq, sess.seq
	out["epoch"], out["replay_epoch"] = sess.epoch, sess.epoch
	oldest := sess.seq + 1
	if len(sess.events) > 0 {
		oldest = sess.events[0].seq
	}
	if (epoch != "" && epoch != sess.epoch) || last > sess.seq || last+1 < oldest {
		out["truncated"], out["snapshot_required"] = true, true
		return out
	}
	events := []any{}
	for _, e := range sess.events {
		if e.seq > last {
			events = append(events, e.params)
		}
	}
	out["events"], out["count"] = events, len(events)
	out["open_requests"] = s.openRequestsLocked(id)
	return out
}

func (s *Server) openRequests(sessionID string) []any {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.openRequestsLocked(sessionID)
}

func (s *Server) openRequestsLocked(sessionID string) []any {
	out := []any{}
	for _, sess := range s.sessions {
		if sessionID != "" && sess.id != sessionID {
			continue
		}
		for _, r := range sess.srqs {
			out = append(out, map[string]any{"id": r.id, "method": r.method, "params": r.params})
		}
	}
	return out
}

func (s *Server) mutate(id string, expectedRevision int64, expectedGeneration *int64, op string, payload json.RawMessage) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil || sess.deleted {
		return nil, refusal("not_found", nil)
	}
	if expectedRevision != sess.revision {
		return nil, refusal("revision_conflict", map[string]any{"revision": sess.revision, "execution_generation": sess.generation})
	}
	switch op {
	case "model":
		// persistence/authority/runtime.py:78 requires the generation fence for model.
		if expectedGeneration == nil {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"expected_generation"}})
		}
		if *expectedGeneration != sess.generation {
			return nil, refusal("stale_generation", map[string]any{"revision": sess.revision, "execution_generation": sess.generation})
		}
		if sess.running {
			return nil, refusal("session_busy", nil)
		}
		return s.pickModelLocked(sess, payload)
	case "reasoning":
		if sess.running {
			return nil, refusal("session_busy", nil)
		}
		return s.setEffortLocked(sess, payload)
	case "rename":
		var p struct {
			Title string `json:"title"`
		}
		if err := json.Unmarshal(payload, &p); err != nil || strings.TrimSpace(p.Title) == "" {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload.title"}})
		}
		sess.title = p.Title
		sess.revision++
		s.publishLocked(sess, "session.title", map[string]any{"session_id": sess.id, "title": sess.title})
		s.sessionsChangedLocked(sess.id)
	case "sidebar":
		out, e := s.sidebarLocked(sess, payload)
		if e != nil {
			return nil, e
		}
		out["session_id"], out["revision"], out["operation"], out["applied"] = id, sess.revision, op, true
		return out, nil
	case "delete":
		if sess.running {
			return nil, refusal("session_busy", nil)
		}
		sess.deleted = true
		sess.revision++
	case "compress", "reset":
		// Both publish a new transcript target: fenced by generation, refused while a turn runs
		// (persistence/sqlite/authority/_runtime_guards.py require_target_advanceable).
		if expectedGeneration == nil || *expectedGeneration != sess.generation {
			return nil, refusal("stale_generation", map[string]any{"revision": sess.revision, "execution_generation": sess.generation})
		}
		if sess.running {
			return nil, refusal("session_busy", nil)
		}
		if string(payload) != "{}" && len(payload) != 0 {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload"}})
		}
		out := map[string]any{"session_id": id, "operation": op, "applied": true}
		if op == "compress" {
			out["summary"] = compressLocked(sess)
		} else {
			sess.messages = nil
		}
		sess.revision++
		sess.generation++
		out["revision"], out["execution_generation"], out["message_count"] = sess.revision, sess.generation, len(sess.messages)
		s.sessionsChangedLocked(sess.id)
		return out, nil
	case "branch":
		if expectedGeneration == nil || *expectedGeneration != sess.generation {
			return nil, refusal("stale_generation", map[string]any{"revision": sess.revision, "execution_generation": sess.generation})
		}
		var p struct {
			Title   string `json:"title"`
			Through int64  `json:"through_message_id"`
		}
		if err := json.Unmarshal(payload, &p); err != nil || p.Through < 0 {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload"}})
		}
		title := p.Title
		if title == "" {
			title = strings.TrimSpace(sess.title + " (branch)")
		}
		child := s.newSessionLocked(sess.source, title)
		for _, m := range sess.messages {
			if p.Through > 0 && m.RowID > p.Through {
				break
			}
			child.appendRow(message{Role: m.Role, Content: m.Content, ToolCalls: m.ToolCalls, ToolCallID: m.ToolCallID, ToolName: m.ToolName, Reasoning: m.Reasoning})
		}
		return map[string]any{"session_id": id, "revision": sess.revision, "operation": op, "applied": true,
			"branched_session_id": child.id, "title": title}, nil
	default:
		return nil, refusal("unsupported_control", nil)
	}
	return map[string]any{"session_id": id, "revision": sess.revision, "operation": op, "applied": true}, nil
}

// compressLocked keeps the last two messages and replaces the rest with a summary, and says so as
// Hermes' manual compression report does (agent/manual_compression_feedback.py): a headline, the
// approximate request size before and after, and noop when there was nothing to remove.
func compressLocked(sess *session) map[string]any {
	tokens := func(ms []message) int {
		n := fakeSystemTokens
		for _, m := range ms {
			n += len(m.Content)/4 + 4
		}
		return n
	}
	before, count := tokens(sess.messages), len(sess.messages)
	if count < 4 {
		return map[string]any{
			"noop": true, "aborted": false, "blocked_by_data_policy": false, "refused_would_grow": false, "fallback_used": false,
			"headline":   fmt.Sprintf("No changes from compression: %d messages", count),
			"token_line": fmt.Sprintf("Approx request size: ~%s tokens (unchanged)", thousands(before)), "note": nil,
		}
	}
	kept := append([]message{}, sess.messages[count-2:]...)
	summary := message{Role: "assistant", Content: fmt.Sprintf("(Summary of the %d earlier messages.)", count-2)}
	sess.messages = nil
	sess.appendRow(summary)
	for _, m := range kept {
		sess.appendRow(m)
	}
	return map[string]any{
		"noop": false, "aborted": false, "blocked_by_data_policy": false, "refused_would_grow": false, "fallback_used": false,
		"headline":   fmt.Sprintf("Compressed: %d → %d messages", count, len(sess.messages)),
		"token_line": fmt.Sprintf("Approx request size: ~%s → ~%s tokens", thousands(before), thousands(tokens(sess.messages))),
		"note":       nil,
	}
}

// fakeSystemTokens stands in for the system prompt and tools every request carries.
const fakeSystemTokens = 6200

// thousands writes n with commas, as Python's {:,}.
func thousands(n int) string {
	s := strconv.Itoa(n)
	for i := len(s) - 3; i > 0; i -= 3 {
		s = s[:i] + "," + s[i:]
	}
	return s
}

// queued is a message waiting behind the running turn.
type queued struct {
	admission, submission, text string
}

// admissionState is where one sent message stands: queued, started (running, or steered into the
// running turn) or terminal, with Hermes' outcome, and for a steered one whether it was read.
type admissionState struct {
	status, outcome, steerEvidence string
	steered                        bool
	generation                     int64
}
