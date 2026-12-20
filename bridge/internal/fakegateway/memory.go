package fakegateway

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// A message with /remember stages a memory write for review, as Hermes does with
// memory.write_approval on (approval/write_approval.py stage_write): a record under
// <Dir>/pending/memory, and a memory tool result that says so. The plugin's memory_verdict
// applies or drops it (hermes_cli/write_approval_commands.py). command.dispatch's /memory needs a
// live session, as Hermes v1.0.7's session authority does (gateway/session_commands.py
// execute_command): without one it is refused as not_found.

func (s *Server) memoryDir() string { return filepath.Join(s.opts.Dir, "pending", "memory") }

// stageMemory writes a pending record and returns its id.
func (s *Server) stageMemory(content string) (string, error) {
	b := make([]byte, 4)
	_, _ = rand.Read(b)
	id := hex.EncodeToString(b)
	rec := map[string]any{
		"id": id, "subsystem": "memory", "action": "add", "summary": "add to user profile: " + content,
		"origin": "foreground", "created_at": float64(time.Now().UnixMilli()) / 1000,
		"payload": map[string]any{"action": "add", "target": "user", "content": content},
	}
	data, _ := json.Marshal(rec)
	if err := os.MkdirAll(s.memoryDir(), 0o700); err != nil {
		return "", err
	}
	return id, os.WriteFile(filepath.Join(s.memoryDir(), id+".json"), data, 0o600)
}

// Remembered lists what approved writes added to the user profile, for tests.
func (s *Server) Remembered() []string {
	data, _ := os.ReadFile(filepath.Join(s.opts.Dir, "memories", "USER.md"))
	var out []string
	for _, l := range strings.Split(string(data), "\n§\n") {
		if l = strings.TrimSpace(l); l != "" {
			out = append(out, l)
		}
	}
	return out
}

// memoryCommand answers /memory approve|reject <id> with Hermes' own wording.
func (s *Server) memoryCommand(arg string) string {
	words := strings.Fields(arg)
	if len(words) < 2 {
		return "Usage: /memory approve|reject <id>  (or 'all')"
	}
	verb, id := strings.ToLower(words[0]), words[1]
	if strings.ContainsAny(id, `/\.`) {
		return fmt.Sprintf("No pending memory write with id '%s'.", id)
	}
	path := filepath.Join(s.memoryDir(), id+".json")
	data, err := os.ReadFile(path) // #nosec G304 -- a fake, and id has no separators
	if err != nil {
		return fmt.Sprintf("No pending memory write with id '%s'.", id)
	}
	switch verb {
	case "approve", "apply":
		var rec struct {
			Payload struct {
				Content string `json:"content"`
			} `json:"payload"`
		}
		_ = json.Unmarshal(data, &rec)
		if strings.Contains(rec.Payload.Content, "conflict") {
			return "Approved 0 memory write(s).\nFailed:\n  " + id + ": Operation 1 (patch): Entry changed since it was staged, so this write was not applied: 'Old entry' is no longer in memory as reviewed. Recreate the change against the current entry or reject it; the pending record has been preserved. No operations were applied (batch is all-or-nothing)."
		}
		mem := filepath.Join(s.opts.Dir, "memories")
		_ = os.MkdirAll(mem, 0o700)
		f, err := os.OpenFile(filepath.Join(mem, "USER.md"), os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600) // #nosec G304 -- fixed name
		if err == nil {
			_, _ = f.WriteString(rec.Payload.Content + "\n§\n")
			_ = f.Close()
		}
		_ = os.Remove(path)
		return "Approved 1 memory write(s)."
	case "reject", "deny", "drop":
		_ = os.Remove(path)
		return fmt.Sprintf("Rejected pending memory write '%s'.", id)
	}
	return "Usage: /memory approve|reject <id>  (or 'all')"
}

// commandDispatch is the part of command.dispatch the fake has: /memory's review verbs.
func (s *Server) commandDispatch(params json.RawMessage) (any, *rpcError) {
	var p struct {
		Name      string `json:"name"`
		Arg       string `json:"arg"`
		SessionID string `json:"session_id"`
	}
	if e := decode(params, []string{"name", "arg", "session_id", "profile"}, &p); e != nil {
		return nil, e
	}
	s.mu.Lock()
	live := s.sessions[p.SessionID]
	s.mu.Unlock()
	if live == nil {
		return nil, refusal("not_found", nil)
	}
	if strings.TrimLeft(p.Name, "/") != "memory" {
		return nil, &rpcError{Code: 4018, Message: "not a quick/plugin/bundle/skill command: " + p.Name}
	}
	return exec(s.memoryCommand(p.Arg)), nil
}

// rememberTool runs the memory tool with the gate on: the write is staged, not applied.
func (s *Server) rememberTool(sess *session, content string) {
	if content == "" {
		content = "Prefers window seats"
	}
	id, err := s.stageMemory(content)
	result := map[string]any{"success": true, "staged": true, "pending_id": id,
		"message": "Memory write staged for approval. Review it with /memory pending."}
	if err != nil {
		result = map[string]any{"success": false, "error": err.Error()}
	}
	body, _ := json.Marshal(result)
	args := map[string]any{"action": "add", "target": "user", "content": content}
	start := map[string]any{"tool_id": "call_mem", "name": "memory", "context": content, "tool_call_id": "call_mem", "tool_name": "memory", "args": args}
	s.publish(sess, "tool.start", start)
	complete := map[string]any{"duration_s": 0.01, "is_error": false, "result": string(body)}
	for k, v := range start {
		complete[k] = v
	}
	s.publish(sess, "tool.complete", complete)
	call := toolCall{ID: "call_mem", Type: "function"}
	argJSON, _ := json.Marshal(args)
	call.Function.Name, call.Function.Arguments = "memory", string(argJSON)
	s.mu.Lock()
	sess.appendRow(message{Role: "assistant", ToolCalls: []toolCall{call}})
	sess.appendRow(message{Role: "tool", Content: string(body), ToolCallID: "call_mem", ToolName: "memory"})
	s.mu.Unlock()
}

// memoryVerdict is plugin.hermes-android.memory_verdict: one write approved or rejected, no session.
func (s *Server) memoryVerdict(params json.RawMessage) (any, *rpcError) {
	var p struct {
		Verdict string `json:"verdict"`
		ID      string `json:"id"`
	}
	if e := decode(params, []string{"verdict", "id"}, &p); e != nil {
		return nil, e
	}
	if (p.Verdict != "approve" && p.Verdict != "reject") || p.ID == "" || p.ID == "all" {
		return map[string]any{"error": "memory_verdict takes verdict approve or reject and one write's id"}, nil
	}
	return map[string]any{"output": s.memoryCommand(p.Verdict + " " + p.ID)}, nil
}
