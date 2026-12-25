package fakegateway

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

func (s *Server) submit(c *conn, id, text, submissionID string) (any, *rpcError) {
	s.mu.Lock()
	sess := s.sessions[id]
	if sess == nil || sess.deleted {
		s.mu.Unlock()
		return nil, refusal("not_found", nil)
	}
	if _, ok := sess.subs[c]; !ok {
		s.mu.Unlock()
		return nil, refusal("permission_denied", map[string]any{"detail": "SUBSCRIPTION_REQUIRED"})
	}
	if submissionID == "" {
		s.mu.Unlock()
		return nil, refusal("invalid_params", map[string]any{"fields": []string{"submission_id"}})
	}
	// Hermes keys an admission on its submission id: the same id again is the same turn.
	if adm, ok := sess.submissions[submissionID]; ok {
		seq := sess.seq
		s.mu.Unlock()
		return map[string]any{"admission_id": adm, "ref": map[string]any{"profile_id": s.ProfileID, "session_id": id},
			"sequence": seq, "status": "queued", "outcome": nil, "authority_epoch": 3, "execution_generation": nil}, nil
	}
	if sess.submissions == nil {
		sess.submissions = map[string]string{}
	}
	if sess.running {
		// Hermes 1.1 queues a message sent while a turn runs (intent "queue", gateway/session_authority.py):
		// it runs as the next turn, unless taken back (prompt.cancel) or steered in (prompt.steer_queued).
		adm := fmtID("adm")
		sess.submissions[submissionID] = adm
		sess.queue = append(sess.queue, queued{adm, submissionID, text})
		sess.admissionsLocked()[adm] = &admissionState{status: "queued"}
		seq := sess.seq
		s.mu.Unlock()
		return map[string]any{"admission_id": adm, "ref": map[string]any{"profile_id": s.ProfileID, "session_id": id},
			"sequence": seq, "status": "queued", "outcome": nil, "authority_epoch": 3, "execution_generation": nil}, nil
	}
	adm := fmtID("adm")
	sess.submissions[submissionID] = adm
	receipt := s.startLocked(sess, adm, submissionID, text)
	s.mu.Unlock()
	return receipt, nil
}

// startLocked starts a turn for one admission; the caller holds s.mu.
func (s *Server) startLocked(sess *session, adm, submissionID, text string) map[string]any {
	sess.generation++
	sess.running = true
	sess.admission = adm
	sess.started, sess.startedText = submissionID, text
	sess.admissionsLocked()[adm] = &admissionState{status: "started", generation: sess.generation}
	ctx, cancel := context.WithCancel(context.Background())
	sess.cancelTurn = cancel
	sess.appendMessage("user", withImageRefs(text, sess.attached))
	receipt := map[string]any{"admission_id": adm, "ref": map[string]any{"profile_id": s.ProfileID, "session_id": sess.id},
		"sequence": sess.seq, "status": "queued", "outcome": nil, "authority_epoch": 3, "execution_generation": nil}
	go s.runTurn(ctx, sess, text, sess.generation)
	return receipt
}

// nextQueuedLocked starts the oldest queued message once a turn ended; the caller holds s.mu.
func (s *Server) nextQueuedLocked(sess *session) {
	if sess.running || len(sess.queue) == 0 || sess.deleted {
		return
	}
	q := sess.queue[0]
	sess.queue = sess.queue[1:]
	s.startLocked(sess, q.admission, q.submission, q.text)
}

func (sess *session) admissionsLocked() map[string]*admissionState {
	if sess.admissions == nil {
		sess.admissions = map[string]*admissionState{}
	}
	return sess.admissions
}

// truncate drops the session's rows from the user row rowID on, before an edit's or a
// regenerate's new turn (tui_gateway/methods_prompt.py): consent first (4029), then a target that
// is still a user row (4018), and never while a turn runs (4009).
func (s *Server) truncate(id string, rowID int64, confirmed bool) *rpcError {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil || sess.deleted {
		return refusal("not_found", nil)
	}
	if !confirmed {
		return &rpcError{Code: 4029, Message: "truncation parameters require confirm_truncate=true"}
	}
	if sess.running {
		return &rpcError{Code: 4009, Message: "session busy"}
	}
	for i, m := range sess.messages {
		if m.RowID == rowID {
			if m.Role != "user" {
				break
			}
			sess.messages = sess.messages[:i]
			sess.revision++
			return nil
		}
	}
	return &rpcError{Code: 4018, Message: "the message to rewind to is no longer in this session"}
}

func (s *Server) interrupt(id string, generation int64) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	if generation != sess.generation {
		return nil, refusal("stale_generation", map[string]any{"execution_generation": sess.generation})
	}
	state := "idle"
	if sess.running && sess.cancelTurn != nil {
		sess.cancelTurn()
		state = "running"
	}
	return map[string]any{"ref": map[string]any{"profile_id": s.ProfileID, "session_id": id}, "instance_id": s.InstanceID,
		"authority_epoch": 3, "revision": sess.revision, "execution_generation": sess.generation, "execution_state": state}, nil
}

func (s *Server) steer(id string, generation int64, text string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	if !sess.running {
		return nil, refusal("steer_unavailable", nil)
	}
	if generation != sess.generation {
		return nil, refusal("stale_generation", map[string]any{"execution_generation": sess.generation})
	}
	sess.steers = append(sess.steers, text)
	return map[string]any{"status": "queued", "text": text, "execution_generation": generation, "authority_epoch": 3}, nil
}

func (s *Server) respondPrompt(c *conn, id, promptID string, generation int64, kind, answer string, include []int) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	// Only a connection subscribed to the session may answer (gateway/session_authority.py:1501-1502).
	if sess.subs[c] == "" {
		return nil, refusal("permission_denied", map[string]any{"subscription_required": true})
	}
	p := sess.prompts[promptID]
	if p == nil {
		return map[string]any{"status": "already_resolved", "prompt_id": promptID}, nil
	}
	if p.kind != kind {
		return nil, refusal("invalid_params", map[string]any{"fields": []string{"prompt_id"}})
	}
	if generation != p.generation {
		return nil, refusal("stale_generation", map[string]any{"execution_generation": p.generation})
	}
	if kind == "approval" {
		choices, _ := p.payload["choices"].([]string)
		valid := false
		for _, c := range choices {
			valid = valid || c == answer
		}
		if !valid {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"choice"}})
		}
		// A selection names jobs of this card, on an allow (approval/gate.py resolve_gateway_approval).
		jobs, _ := p.payload["jobs"].([]map[string]any)
		for _, i := range include {
			if answer == "deny" || i < 1 || i > len(jobs) {
				return nil, refusal("invalid_params", map[string]any{"fields": []string{"include"}})
			}
		}
		p.kept = include
	}
	delete(sess.prompts, promptID)
	p.answer <- answer
	s.publishLocked(sess, kind+".settled", map[string]any{"prompt_id": promptID, "execution_generation": generation})
	s.promptSettledLocked(sess, promptID)
	return map[string]any{"status": "resolved", "prompt_id": promptID}, nil
}

// ask publishes an approval or clarify event and waits for an answer.
func (s *Server) ask(ctx context.Context, sess *session, gen int64, kind string, payload map[string]any) (string, bool) {
	a, _, ok := s.askKept(ctx, sess, gen, kind, payload)
	return a, ok
}

// askKept is ask, also returning a job card's kept jobs (nil: every job).
func (s *Server) askKept(ctx context.Context, sess *session, gen int64, kind string, payload map[string]any) (string, []int, bool) {
	id := fmtID(kind)
	payload["kind"] = kind
	payload["prompt_id"] = id
	payload["execution_generation"] = gen
	payload["timeout_s"] = int(s.opts.PromptTimeout.Seconds())
	p := &prompt{kind: kind, payload: payload, generation: gen, answer: make(chan string, 1)}
	s.mu.Lock()
	sess.prompts[id] = p
	p.opened = time.Now()
	s.publishLocked(sess, kind+".request", payload)
	s.pluginEventLocked("prompt.opened", s.pluginPromptLocked(sess, id, p))
	s.mu.Unlock()
	timer := time.NewTimer(s.opts.PromptTimeout)
	defer timer.Stop()
	select {
	case a := <-p.answer:
		return a, p.kept, true
	case <-timer.C:
	case <-ctx.Done():
	}
	s.mu.Lock()
	if _, open := sess.prompts[id]; open {
		delete(sess.prompts, id)
		s.publishLocked(sess, kind+".settled", map[string]any{"prompt_id": id, "execution_generation": gen})
		s.promptSettledLocked(sess, id)
	}
	s.mu.Unlock()
	return "", nil, false
}

// serverRequest sends a true JSON-RPC request (sudo, secret) to subscribers.
// Like Hermes, it fails immediately when nobody is attached.
func (s *Server) serverRequest(ctx context.Context, sess *session, method string, params map[string]any) (json.RawMessage, bool) {
	s.mu.Lock()
	if len(sess.subs) == 0 {
		s.mu.Unlock()
		return nil, false
	}
	r := &serverRequest{id: "srq-" + randomHex(6), method: method, params: params, sessionID: sess.id, answer: make(chan json.RawMessage, 1)}
	params["session_id"] = sess.id
	sess.srqs[r.id] = r
	frame := map[string]any{"jsonrpc": "2.0", "id": r.id, "method": method, "params": params}
	for c := range sess.subs {
		c.send(frame)
	}
	// sudo and secret are PERSON_METHODS: the plugin hears of them too (gateway/session_prompt_hooks.py).
	s.pluginEventLocked("prompt.opened", map[string]any{"session_id": sess.id, "prompt_id": r.id, "kind": method,
		"execution_generation": sess.generation, "opened_at": float64(time.Now().UnixMilli()) / 1000})
	s.mu.Unlock()
	timer := time.NewTimer(120 * time.Second)
	defer timer.Stop()
	var result json.RawMessage
	ok := false
	reason := "timeout"
	select {
	case result = <-r.answer:
		ok, reason = result != nil, "resolved"
	case <-timer.C:
	case <-ctx.Done():
		reason = "interrupted"
	}
	s.mu.Lock()
	delete(sess.srqs, r.id)
	s.pluginEventLocked("prompt.settled", map[string]any{"session_id": sess.id, "prompt_id": r.id})
	cancel := map[string]any{"jsonrpc": "2.0", "method": "event", "params": map[string]any{
		"type": "request.cancel", "session_id": sess.id, "payload": map[string]any{"id": r.id, "method": method, "reason": reason}}}
	for c := range sess.subs {
		c.send(cancel)
	}
	s.mu.Unlock()
	return result, ok
}

func (s *Server) answerServerRequest(rawID json.RawMessage, result json.RawMessage, rpcErr json.RawMessage) {
	var id string
	if json.Unmarshal(rawID, &id) != nil {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, sess := range s.sessions {
		if r := sess.srqs[id]; r != nil {
			delete(sess.srqs, id)
			if len(rpcErr) > 0 {
				r.answer <- nil
			} else {
				r.answer <- result
			}
			return
		}
	}
}

// held keeps a turn working until a file named "release" is in the gateway's folder, two minutes at
// most, so a test decides when it ends. It reports whether the turn may go on: not once stopped.
func (s *Server) held(ctx context.Context) bool {
	for deadline := time.Now().Add(2 * time.Minute); time.Now().Before(deadline); {
		if _, err := os.Stat(filepath.Join(s.opts.Dir, "release")); err == nil {
			return true
		}
		select {
		case <-ctx.Done():
			return false
		case <-time.After(100 * time.Millisecond):
		}
	}
	return true
}

func (s *Server) runTurn(ctx context.Context, sess *session, text string, gen int64) {
	turnID := fmtID("turn")
	delay := s.opts.DeltaDelay
	if strings.Contains(text, "/slow") {
		delay = 200 * time.Millisecond
	}
	s.mu.Lock()
	userRow := sess.nextRow // submit stored the user's row just before this turn
	s.calls++
	phrase := s.skin.phrase(s.calls)
	s.mu.Unlock()
	s.mu.Lock()
	start := map[string]any{"turn_id": turnID}
	// Hermes 1.1: the prompt's public fields, so a viewer that didn't send it shows it live.
	if sess.started != "" {
		start["user_submission_id"] = sess.started
		start["user_text"] = sess.startedText
	}
	s.mu.Unlock()
	s.publish(sess, "message.start", start)
	s.mu.Lock()
	vanish := strings.Contains(text, "/vanish") && !s.vanished[sess.id+"\x00"+text]
	s.mu.Unlock()
	if vanish {
		// A turn that dies without a word, as when Hermes restarts mid-turn: the user's row
		// stays and nothing follows it. The app sees it once it reads the thread again.
		s.mu.Lock()
		if s.vanished == nil {
			s.vanished = map[string]bool{}
		}
		s.vanished[sess.id+"\x00"+text] = true
		sess.running = false
		sess.cancelTurn = nil
		s.mu.Unlock()
		return
	}
	// Hermes' thinking phrase for the model call; cleared when the call returns (agent/turn_api_call.py).
	s.publish(sess, "thinking.delta", map[string]any{"text": phrase})
	var reply strings.Builder
	var reasoning string // stored on the next assistant row, as Hermes does
	status, outcome := "complete", "completed"

	finish := func() {
		s.publish(sess, "thinking.delta", map[string]any{"text": ""})
		s.mu.Lock()
		rows := []int64{userRow}
		persisted := map[string]any{"complete": status == "complete", "user_row_id": userRow}
		if status == "complete" || reply.Len() > 0 || reasoning != "" {
			sess.appendRow(message{Role: "assistant", Content: reply.String(), Reasoning: reasoning})
			rows = append(rows, sess.nextRow)
			persisted["final_assistant_row_id"] = sess.nextRow
		}
		persisted["row_ids"] = rows
		// content, admission_id and outcome are the authority's additions to the contract
		// (gateway/session_authority.py:1217).
		payload := map[string]any{"text": reply.String(), "content": reply.String(), "admission_id": sess.admission,
			"outcome": outcome, "status": status, "persisted_turn": persisted}
		if status == "error" {
			payload["failure_reason"] = "fake failure"
		}
		s.publishLocked(sess, "message.complete", payload)
		if status != "interrupted" {
			result := "done"
			if status == "error" {
				result = "error"
			}
			s.pluginEventLocked("turn.ended", map[string]any{"session_id": sess.id, "turn_id": turnID, "outcome": result, "platform": "local"})
		}
		sess.running = false
		sess.cancelTurn = nil
		if a := sess.admissions[sess.admission]; a != nil {
			a.status, a.outcome = "terminal", outcome
		}
		for _, a := range sess.admissions {
			if a.steered && a.status == "started" && a.generation == gen {
				// Steered into this turn: it ends with it (session_queued_controls.py).
				a.status = "terminal"
				if status == "interrupted" {
					a.outcome = "interrupted"
					if a.steerEvidence == "" {
						a.steerEvidence = "needs_confirmation"
					}
				} else {
					a.outcome = "steered"
				}
			}
		}
		s.nextQueuedLocked(sess)
		s.mu.Unlock()
	}
	stream := func(words string) bool {
		segment := 0
		for i, w := range strings.Fields(words) {
			if i > 0 {
				w = " " + w
			}
			select {
			case <-ctx.Done():
				return false
			case <-time.After(delay):
			}
			s.publish(sess, "message.delta", map[string]any{"text": w, "turn_id": turnID, "segment": segment, "offset": reply.Len()})
			reply.WriteString(w)
		}
		return true
	}
	// Line by line, keeping newlines, for replies whose layout matters (fenced blocks).
	streamLines := func(text string) bool {
		for _, line := range strings.SplitAfter(text, "\n") {
			select {
			case <-ctx.Done():
				return false
			case <-time.After(delay):
			}
			s.publish(sess, "message.delta", map[string]any{"text": line, "turn_id": turnID, "segment": 0, "offset": reply.Len()})
			reply.WriteString(line)
		}
		return true
	}
	cancelled := func() {
		status, outcome = "interrupted", "cancelled"
		finish()
	}

	if strings.Contains(text, "/think") {
		thought := "Considering the request. The user wants a quick check, so list the working directory " +
			"first, then summarise what is there. Nothing here needs elevated rights, and the listing is " +
			"read-only, so no approval is needed before running it."
		for i, w := range strings.Fields(thought) {
			if i > 0 {
				w = " " + w
			}
			select {
			case <-ctx.Done():
				cancelled()
				return
			case <-time.After(delay * 2):
			}
			s.publish(sess, "reasoning.delta", map[string]any{"text": w})
			reasoning += w
		}
	}
	if strings.Contains(text, "/clarify") {
		answer, ok := s.ask(ctx, sess, gen, "clarify", map[string]any{"question": "Which branch?", "choices": []string{"main", "dev"}, "multi_select": false})
		if ctx.Err() != nil {
			cancelled()
			return
		}
		if !ok || answer == "" {
			answer = "(no answer)"
		}
		if !stream("Using branch " + answer + ".") {
			cancelled()
			return
		}
	}
	if strings.Contains(text, "/schedule") {
		// Hermes 1.1's batched "Schedule these jobs?" card (gateway/session_pending_controls.py register).
		jobs := []map[string]any{
			{"index": 1, "name": "Morning weather", "summary": "Every day at 7:00"},
			{"index": 2, "name": "Release check", "summary": "Mondays at 9:00"},
		}
		choice, kept, ok := s.askKept(ctx, sess, gen, "approval", map[string]any{
			"command": "cron_create", "description": "Two jobs that message you", "approval_kind": "schedule", "jobs": jobs,
			"why": "Hermes asks before saving a job that runs later.", "choices": []string{"once", "deny", "session", "always"}})
		if ctx.Err() != nil {
			cancelled()
			return
		}
		saved := []string{}
		for _, j := range jobs {
			if ok && choice != "deny" && (kept == nil || slices.Contains(kept, j["index"].(int))) {
				saved = append(saved, j["name"].(string))
			}
		}
		reply := "Scheduled nothing."
		if len(saved) > 0 {
			reply = "Scheduled " + strings.Join(saved, " and ") + "."
		}
		if !stream(reply) {
			cancelled()
			return
		}
	}
	if reply, ok := s.shortAsk(ctx, sess, text, stream); ok {
		if !stream(reply) {
			cancelled()
			return
		}
	}
	if i := strings.Index(text, "/ask-later "); i >= 0 {
		reply := s.askTurn(ctx, sess, text[i+len("/ask-later "):], false, func(id string) { stream("Left for the phone: ask " + id + ". ") })
		if !stream(reply) {
			cancelled()
			return
		}
	} else if i := strings.Index(text, "/ask "); i >= 0 {
		if !stream(s.askTurn(ctx, sess, text[i+len("/ask "):], true)) {
			cancelled()
			return
		}
	}
	if i := strings.Index(text, "/where "); i >= 0 {
		if !stream(s.whereTurn(ctx, sess, strings.TrimSpace(text[i+len("/where "):]))) {
			cancelled()
			return
		}
	}
	if i := strings.Index(text, "/phone "); i >= 0 {
		if !stream(s.phoneTurn(ctx, sess, strings.TrimSpace(text[i+len("/phone "):]))) {
			cancelled()
			return
		}
	}
	if strings.Contains(text, "/sudo") {
		res, ok := s.serverRequest(ctx, sess, "sudo", map[string]any{"command": "apt install cowsay"})
		var v struct {
			Value string `json:"value"`
		}
		_ = json.Unmarshal(res, &v)
		msg := "Sudo was skipped."
		if ok && v.Value != "" {
			msg = "Sudo password received."
		}
		if !stream(msg) {
			cancelled()
			return
		}
	}
	if strings.Contains(text, "/secret") {
		// gateway/session_secret_prompt.py: the value goes to the profile's .env, never to the model.
		res, ok := s.serverRequest(ctx, sess, "secret", map[string]any{
			"env_var": "OPENWEATHER_API_KEY", "prompt": "The weather tool needs an OpenWeather API key.",
		})
		var v struct {
			Value string `json:"value"`
		}
		_ = json.Unmarshal(res, &v)
		msg := "The secret was skipped."
		if ok && v.Value != "" {
			msg = "Saved OPENWEATHER_API_KEY."
		}
		if !stream(msg) {
			cancelled()
			return
		}
	}
	if strings.Contains(text, "/tool") || strings.Contains(text, "/approve") {
		approved := true
		if strings.Contains(text, "/approve") {
			choice, ok := s.ask(ctx, sess, gen, "approval", map[string]any{"command": "rm -rf build", "description": "recursive delete",
				"choices": []string{"once", "deny", "session", "always"}})
			if ctx.Err() != nil {
				cancelled()
				return
			}
			approved = ok && choice != "deny"
		}
		args := map[string]any{"command": "ls -la"}
		start := map[string]any{"tool_id": "call_1", "name": "terminal", "context": "ls -la", "tool_call_id": "call_1", "tool_name": "terminal", "args": args}
		s.publish(sess, "tool.generating", map[string]any{"name": "terminal"})
		s.publish(sess, "tool.start", start)
		complete := map[string]any{}
		for k, v := range start {
			complete[k] = v
		}
		complete["duration_s"] = 0.04
		if approved {
			complete["is_error"], complete["result"] = false, "total 0\ndrwxr-xr-x 2 hermes hermes 40 Dec 18 12:00 ."
		} else {
			complete["is_error"], complete["result"] = true, "BLOCKED: denied by user"
		}
		s.publish(sess, "tool.complete", complete)
		call := toolCall{ID: "call_1", Type: "function"}
		call.Function.Name, call.Function.Arguments = "terminal", `{"command":"ls -la"}`
		s.mu.Lock()
		sess.appendRow(message{Role: "assistant", ToolCalls: []toolCall{call}, Reasoning: reasoning})
		sess.appendRow(message{Role: "tool", Content: fmt.Sprint(complete["result"]), ToolCallID: "call_1", ToolName: "terminal"})
		s.mu.Unlock()
		reasoning = ""
	}
	if strings.Contains(text, "/desktop") {
		// Hermes working on its desktop (computer_use), which the phone can watch.
		start := map[string]any{"tool_id": "call_desk", "name": "computer_use", "context": "screenshot", "tool_call_id": "call_desk",
			"tool_name": "computer_use", "args": map[string]any{"action": "screenshot"}}
		s.publish(sess, "tool.start", start)
		complete := map[string]any{"duration_s": 0.2, "is_error": false, "result": "Took a screenshot."}
		for k, v := range start {
			complete[k] = v
		}
		s.publish(sess, "tool.complete", complete)
		call := toolCall{ID: "call_desk", Type: "function"}
		call.Function.Name, call.Function.Arguments = "computer_use", `{"action":"screenshot"}`
		s.mu.Lock()
		sess.appendRow(message{Role: "assistant", ToolCalls: []toolCall{call}})
		sess.appendRow(message{Role: "tool", Content: "Took a screenshot.", ToolCallID: "call_desk", ToolName: "computer_use"})
		s.mu.Unlock()
	}
	if _, what, ok := strings.Cut(text, "/remember"); ok {
		s.rememberTool(sess, strings.TrimSpace(what))
	}
	// A form on the "/releases" dashboard: Hermes takes it in and shows the dashboard again.
	formReply := ""
	if strings.HasPrefix(text, "Form ") && strings.Contains(text, `dashboard "Releases"`) {
		var title string
		title, formReply = s.addRelease(text)
		if title != "" {
			s.showReleases(sess)
		}
	}
	if strings.Contains(text, "/releases") {
		s.showReleases(sess)
	}
	if strings.Contains(text, "/pane") {
		s.showPane(sess)
	}
	if strings.Contains(text, "/live") {
		s.showLive(sess)
	}
	if strings.Contains(text, "/dashboard") {
		s.showDashboard(sess)
	}
	if strings.Contains(text, "/control") {
		s.startControl(sess)
	}
	if strings.Contains(text, "/checkpoint") {
		s.makeCheckpoint(sess, userRow)
	}
	if strings.Contains(text, "/show") {
		s.showArtifact(sess)
	}
	if strings.Contains(text, "/serve") {
		s.serve(sess)
	}
	if strings.Contains(text, "/progress") && !s.demoProgress(ctx, sess, text, delay) {
		cancelled()
		return
	}
	if strings.Contains(text, "/delegate") && !s.delegate(ctx, sess, delay) {
		cancelled()
		return
	}
	if strings.Contains(text, "/events") && !s.demoEvents(ctx, sess, turnID, userRow, delay) {
		cancelled()
		return
	}
	if strings.Contains(text, "/fail") {
		status, outcome = "error", "failed"
		finish()
		return
	}
	body := "You said: " + strings.TrimSpace(text)
	if formReply != "" {
		body = formReply
	}
	if files := s.takeAttached(sess); len(files) > 0 {
		names := make([]string, len(files))
		for i, f := range files {
			names[i] = path.Base(f)
		}
		body += fmt.Sprintf(" (with %d attached: %s)", len(files), strings.Join(names, ", "))
	}
	if strings.Contains(text, "/preview") {
		// Hermes Desktop's inline page (::preview), as a skill writes it: the file is the plugin's to read.
		body += "\n\nLisbon is sunny today.\n\n::preview{file=\"forecast.html\"}"
	}
	if strings.Contains(text, "/pullreq") {
		// A pull request link, which the phone shows as a card (plugin.hermes-android.pull_request).
		body += "\n\nI opened https://github.com/example/garden/pull/26 for it."
	}
	if strings.Contains(text, "/slow") {
		// Long enough to stop part-way through.
		body += strings.Repeat(" Still writing, one careful word at a time.", 6)
	}
	if reply.Len() > 0 {
		body = " " + body
	}
	if !stream(body) {
		cancelled()
		return
	}
	if strings.Contains(text, "/hold") && !s.held(ctx) {
		cancelled()
		return
	}
	if strings.Contains(text, "/artifacts") && !streamLines(artifactDemo) {
		cancelled()
		return
	}
	// Words steered in while the reply streamed reach the agent before it finishes.
	s.mu.Lock()
	steers := sess.steers
	sess.steers = nil
	for _, a := range sess.admissions {
		if a.steered && a.status == "started" && a.generation == gen {
			a.steerEvidence = "consumed" // a model response follows it
		}
	}
	s.mu.Unlock()
	if len(steers) > 0 && !stream(" (steered: "+strings.Join(steers, "; ")+")") {
		cancelled()
		return
	}
	finish()
	if strings.Contains(text, "/events") {
		s.publish(sess, "prompt.suggestion", map[string]any{"text": "Publish the release?", "turn_id": turnID})
	}
}

// queuedControl is prompt.cancel, prompt.steer_queued and prompt.receipt for one admission
// (gateway/session_controls.py cancel, gateway/session_queued_controls.py steer_queued).
func (s *Server) queuedControl(c *conn, method, id, adm string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil || sess.deleted {
		return nil, refusal("not_found", nil)
	}
	if _, ok := sess.subs[c]; !ok {
		return nil, refusal("permission_denied", map[string]any{"detail": "SUBSCRIPTION_REQUIRED"})
	}
	a := sess.admissions[adm]
	if a == nil {
		return nil, refusal("not_found", nil)
	}
	at := -1
	for i, q := range sess.queue {
		if q.admission == adm {
			at = i
		}
	}
	switch method {
	case "prompt.cancel":
		if at >= 0 {
			sess.queue = append(sess.queue[:at], sess.queue[at+1:]...)
			a.status, a.outcome = "terminal", "cancelled"
		} else if a.status == "started" && sess.running && sess.cancelTurn != nil && !a.steered {
			sess.cancelTurn() // its own turn: stopped, as session.interrupt does
		}
	case "prompt.steer_queued":
		if at < 0 {
			if a.status == "terminal" && a.steered && a.outcome == "interrupted" {
				return nil, refusal("admission_started", map[string]any{"field": "admission_id", "detail": "steer_evidence=" + a.steerEvidence})
			}
			return nil, refusal("admission_started", map[string]any{"field": "admission_id"})
		}
		if !sess.running {
			return nil, refusal("session_idle", nil)
		}
		text := sess.queue[at].text
		if strings.HasPrefix(strings.TrimSpace(text), "/") {
			return nil, refusal("unsupported_control", nil)
		}
		sess.queue = append(sess.queue[:at], sess.queue[at+1:]...)
		sess.steers = append(sess.steers, text)
		a.status, a.steered, a.generation = "started", true, sess.generation
	}
	receipt := map[string]any{"admission_id": adm, "ref": map[string]any{"profile_id": s.ProfileID, "session_id": id},
		"sequence": sess.seq, "status": a.status, "outcome": nullable(a.outcome), "authority_epoch": 3, "execution_generation": nil}
	if method == "prompt.receipt" && a.steerEvidence != "" && a.outcome == "interrupted" {
		receipt["steer_evidence"] = a.steerEvidence
	}
	return receipt, nil
}
