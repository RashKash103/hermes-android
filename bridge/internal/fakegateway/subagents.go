package fakegateway

import (
	"context"
	"fmt"
	"strconv"
	"strings"
	"time"
)

// A delegated child, as delegate_task runs one: its own rows, readable through session.transcript
// with subagent_id, steerable with subagent.steer and stoppable with subagent.interrupt
// (tui_gateway/methods_subagents.py, methods_session.py "subagent.steer").
type child struct {
	id, goal, sessionID string
	rows                []message
	nextRow             int64
	running             bool
	steers              []string
	cancel              context.CancelFunc
}

func (ch *child) append(m message) {
	ch.nextRow++
	m.RowID, m.Timestamp = ch.nextRow, float64(time.Now().UnixMilli())/1000
	ch.rows = append(ch.rows, m)
}

// childSteps are the tool calls the fake child makes, one per step.
var childSteps = []struct{ tool, args, result string }{
	{"read_file", `{"path":"CHANGELOG.md"}`, "# Changelog\n## Unreleased"},
	{"terminal", `{"command":"git log --oneline -5"}`, "a1b2c3d Fix the flaky test\n9f8e7d6 Bump the version"},
	{"search_files", `{"pattern":"TODO"}`, "2 matches"},
	{"patch", `{"path":"CHANGELOG.md"}`, "applied"},
}

// delegate runs one child to the end, as the parent's delegate_task tool waits for it. A step takes
// twenty-five stream delays, so "/delegate /slow" gives a person seconds to steer or stop it.
func (s *Server) delegate(ctx context.Context, sess *session, delay time.Duration) bool {
	s.mu.Lock()
	s.childCount++
	n := s.childCount
	cctx, cancel := context.WithCancel(ctx)
	ch := &child{id: fmt.Sprintf("sa_%d", n), goal: "Check the changelog against the merged PRs",
		sessionID: fmt.Sprintf("%s_child%d", sess.id, n), running: true, cancel: cancel}
	ch.append(message{Role: "user", Content: ch.goal})
	if sess.children == nil {
		sess.children = map[string]*child{}
	}
	sess.children[ch.id] = ch
	s.mu.Unlock()
	defer cancel()

	payload := func(extra map[string]any) map[string]any {
		p := map[string]any{"subagent_id": ch.id, "goal": ch.goal, "task_index": 0, "task_count": 1,
			"delegation_id": "del_" + ch.id, "child_session_id": ch.sessionID, "depth": 0}
		for k, v := range extra {
			p[k] = v
		}
		return p
	}
	s.publish(sess, "subagent.spawn_requested", payload(map[string]any{"text": ch.goal}))
	s.publish(sess, "subagent.start", payload(map[string]any{"text": ch.goal, "model": "fake-model"}))
	started := time.Now()
	status, summary := "completed", "The changelog lists every merged PR."
	for i, step := range childSteps {
		select {
		case <-cctx.Done():
			status, summary = "interrupted", "Stopped before it finished."
		case <-time.After(delay * 25):
		}
		if status != "completed" {
			break
		}
		call := toolCall{ID: fmt.Sprintf("%s_call%d", ch.id, i), Type: "function"}
		call.Function.Name, call.Function.Arguments = step.tool, step.args
		s.mu.Lock()
		for _, text := range ch.steers {
			ch.append(message{Role: "user", Content: text})
			ch.append(message{Role: "assistant", Content: "Understood: " + text})
		}
		ch.steers = nil
		ch.append(message{Role: "assistant", ToolCalls: []toolCall{call}})
		ch.append(message{Role: "tool", Content: step.result, ToolCallID: call.ID, ToolName: step.tool})
		s.mu.Unlock()
		s.publish(sess, "subagent.tool", payload(map[string]any{"tool_name": step.tool, "tool_preview": step.args, "text": step.args}))
	}
	s.mu.Lock()
	ch.append(message{Role: "assistant", Content: summary})
	ch.running = false
	s.mu.Unlock()
	s.publish(sess, "subagent.complete", payload(map[string]any{"status": status, "summary": summary, "text": summary,
		"duration_seconds": time.Since(started).Seconds(), "input_tokens": 1200, "output_tokens": 300}))
	return ctx.Err() == nil
}

func (s *Server) ownedChild(sessionID, id string) (*child, *rpcError) {
	sess := s.sessions[sessionID]
	if sess == nil || sess.deleted {
		return nil, refusal("not_found", nil)
	}
	return sess.children[id], nil
}

func (s *Server) steerChild(sessionID, id, text string) (any, *rpcError) {
	if strings.TrimSpace(text) == "" {
		return nil, &rpcError{Code: 4002, Message: "text is required"}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	ch, e := s.ownedChild(sessionID, id)
	if e != nil {
		return nil, e
	}
	status := "rejected"
	if ch != nil && ch.running {
		ch.steers = append(ch.steers, strings.TrimSpace(text))
		status = "queued"
	}
	return map[string]any{"status": status, "subagent_id": id, "text": text}, nil
}

func (s *Server) interruptChild(sessionID, id string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	ch, e := s.ownedChild(sessionID, id)
	if e != nil {
		return nil, e
	}
	found := ch != nil && ch.running
	if found {
		ch.cancel()
	}
	return map[string]any{"found": found, "subagent_id": id}, nil
}

// childTranscript pages a child's rows oldest first; the cursor is the count of rows already read.
func (s *Server) childTranscript(sessionID, id, cursor string, limit int) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	ch, e := s.ownedChild(sessionID, id)
	if e != nil {
		return nil, e
	}
	out := map[string]any{"session_id": sessionID, "subagent_id": id, "rows": []any{}, "next_cursor": nil, "reset": false, "available": false}
	if ch == nil {
		return out, nil
	}
	from := 0
	if cursor != "" {
		n, err := strconv.Atoi(cursor)
		if err != nil || n < 0 || n > len(ch.rows) {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"cursor"}})
		}
		from = n
	}
	to := min(from+limit, len(ch.rows))
	rows := []map[string]any{}
	for _, r := range displayMessages(ch.rows[from:to]) {
		r["row_kind"] = "message"
		rows = append(rows, r)
	}
	out["rows"], out["next_cursor"], out["available"] = rows, strconv.Itoa(to), true
	out["running"], out["child_session_id"] = ch.running, ch.sessionID
	return out, nil
}

// listChildren is subagent.list: the session's children still running, and no failed background
// delegations (the fake runs none).
func (s *Server) listChildren(sessionID string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[sessionID]
	if sess == nil {
		return nil, &rpcError{Code: 4001, Message: "session not found or not owned by this transport"}
	}
	live := []map[string]any{}
	for _, ch := range sess.children {
		if !ch.running {
			continue
		}
		live = append(live, map[string]any{"subagent_id": ch.id, "parent_id": nil, "depth": 0, "goal": ch.goal,
			"delegation_id": "del_" + ch.id, "model": "fake-model", "status": "running", "tool_count": len(ch.rows) / 2,
			"accepting_steer": true, "child_session_id": ch.sessionID})
	}
	return map[string]any{"subagents": live, "delegations": []any{}}, nil
}
