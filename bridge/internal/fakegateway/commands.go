package fakegateway

import (
	"encoding/json"
	"fmt"
	"strings"
)

// The fake's slash commands: a few of each kind Hermes has (gateway/session_commands.py), plus the
// ones the bridge must keep off the phone, so its policy can be tried against them.

// fakeCatalog is commands.catalog's shape (tui_gateway/contracts/tools_commands.py:236-254).
func fakeCatalog() map[string]any {
	session := [][]string{
		{"/help", "Show help"}, {"/status", "Session status"}, {"/title", "Rename this session"},
		{"/plan", "Plan before acting"}, {"/new", "Start a new session"}, {"/stop", "Stop the run"},
		{"/yolo", "Toggle approvals off"},
	}
	user := [][]string{{"/ok", "alias → /approve"}}
	plugin := [][]string{{"/hello", "Say hello"}}
	skill := [][]string{{"/release-notes", "Draft release notes from the merged pull requests"}}
	var pairs [][]string
	pairs = append(append(append(append(pairs, session...), user...), plugin...), skill...)
	canon := map[string]string{"/compact": "/compress"}
	commands := map[string]any{}
	for _, p := range session {
		canon[p[0]] = p[0]
		exec := p[0] != "/new" && p[0] != "/stop"
		commands[p[0]] = map[string]any{"argument_mode": nil, "desktop": nil, "slash_exec": exec}
	}
	commands["/approve"] = map[string]any{"argument_mode": nil, "desktop": "hidden", "slash_exec": true}
	canon["/ok"], canon["/hello"] = "/ok", "/hello"
	return map[string]any{
		"pairs": pairs, "sub": map[string]any{"/reasoning": []string{"low", "medium", "high"}}, "canon": canon,
		"commands": commands,
		"categories": []any{
			map[string]any{"name": "Session", "pairs": session},
			map[string]any{"name": "User commands", "pairs": user},
			map[string]any{"name": "Plugin commands", "pairs": plugin},
		},
		"skills":               map[string]any{"/release-notes": map[string]any{"usage": 2, "origin": "local"}},
		"skill_count":          1,
		"plugin_commands":      map[string]string{"hello": "Say hello"},
		"plugin_busy_commands": []string{}, "retired": map[string]string{}, "warning": "", "plugin_discovery_error": "",
	}
}

func (s *Server) slashExec(params json.RawMessage) (any, *rpcError) {
	var p struct {
		SessionID string `json:"session_id"`
		Command   string `json:"command"`
	}
	if e := decode(params, []string{"session_id", "command", "profile", "ask_owner", "attachments"}, &p); e != nil {
		return nil, e
	}
	parts := strings.SplitN(strings.TrimLeft(strings.TrimSpace(p.Command), "/"), " ", 2)
	name, arg := strings.ToLower(parts[0]), ""
	if len(parts) > 1 {
		arg = strings.TrimSpace(parts[1])
	}
	if name == "ok" { // the quick alias, resolved here as Hermes does (_resolve_alias)
		name = "approve"
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[p.SessionID]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	switch name {
	case "help":
		return exec("/status  Session status\n/title  Rename this session\n/plan  Plan before acting"), nil
	case "status":
		state := "idle"
		if sess.running {
			state = "running"
		}
		return exec(fmt.Sprintf("Session: %s\nTitle: %s\nModel: fake-model\nState: %s", sess.id, sess.title, state)), nil
	case "loop":
		prompt, every := parseLoop(arg)
		if prompt == "" {
			return exec("Usage: /loop [interval] <prompt> [--times N] [--until ...]"), nil
		}
		if sess.control == nil {
			sess.control = &sessionControl{}
		}
		sess.control.loopPrompt, sess.control.loopStat, sess.control.loopEvery, sess.control.loopTicks = prompt, "active", every, 0
		s.publishLocked(sess, "session.control.update", map[string]any{"control": sess.control.snapshot()})
		return exec("Loop started: " + prompt), nil
	case "title":
		if arg == "" {
			return exec("Title: " + sess.title), nil
		}
		sess.title = arg
		s.publishLocked(sess, "session.title", map[string]any{"session_id": sess.id, "title": sess.title})
		return exec("Title set to " + arg), nil
	case "plan":
		return map[string]any{"type": "send", "message": "Make a step-by-step plan, then wait for my go-ahead: " + arg,
			"display": "/plan " + arg, "notice": "Planning first"}, nil
	case "release-notes":
		msg := `[IMPORTANT: The user has invoked the "release-notes" skill, indicating they want you to follow its instructions. The full skill content is loaded below.]` +
			"\n\nDraft release notes from the merged pull requests."
		if arg != "" {
			msg += "\n\nThe user has provided the following instruction alongside the skill invocation: " + arg
		}
		return map[string]any{"type": "skill", "name": "release-notes", "message": msg,
			"display": strings.TrimSpace("/release-notes " + arg)}, nil
	case "approve", "yolo":
		// What the bridge must never let through: the fake does it, as Hermes would.
		return exec("/" + name + " ran"), nil
	default:
		return nil, refusal("unsupported_command", nil)
	}
}

func exec(output string) map[string]any { return map[string]any{"type": "exec", "output": output} }
