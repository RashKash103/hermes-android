package fakegateway

import (
	"regexp"
	"strconv"
	"strings"
	"time"
)

// sessionControl is the goal and loop a session runs ("/control" starts both), as
// tui_gateway/methods_session_control.py reports them.
type sessionControl struct {
	goalTitle, goalStatus string
	turnsUsed, maxTurns   int
	loopPrompt, loopStat  string
	loopEvery, loopTicks  int
	subgoals              []string
	goalCreatedAt         float64
}

func (c *sessionControl) snapshot() map[string]any {
	out := map[string]any{"goal": nil, "loop": nil, "heartbeat": nil, "revision": "", "updated_at": nil}
	if c == nil {
		return out
	}
	if c.goalStatus != "" && c.goalStatus != "cleared" {
		out["goal"] = map[string]any{"title": c.goalTitle, "status": c.goalStatus, "turns_used": c.turnsUsed,
			"max_turns": c.maxTurns, "contract": map[string]any{}, "subgoals": append([]string{}, c.subgoals...), "gates": []any{},
			"created_at": c.goalCreatedAt}
	}
	if c.loopStat != "" && c.loopStat != "cleared" {
		mode := "interval"
		if c.loopEvery == 0 {
			mode = "self_paced"
		}
		out["loop"] = map[string]any{"prompt": c.loopPrompt, "status": c.loopStat, "mode": mode,
			"interval_seconds": float64(c.loopEvery), "ticks_fired": c.loopTicks,
			"next_due_at": float64(time.Now().Add(time.Duration(c.loopEvery) * time.Second).Unix())}
	}
	out["revision"] = c.goalStatus + "/" + c.loopStat
	return out
}

// startControl gives the session a goal and a loop and tells its viewers.
func (s *Server) startControl(sess *session) {
	s.mu.Lock()
	sess.control = &sessionControl{goalTitle: "Ship the release", goalStatus: "active", turnsUsed: 2, maxTurns: 8,
		loopPrompt: "Check the nightly build", loopStat: "active", loopEvery: 300, loopTicks: 3,
		subgoals: []string{"Tests pass"}, goalCreatedAt: 1766620800.5}
	snap := sess.control.snapshot()
	s.mu.Unlock()
	s.publish(sess, "session.control.update", map[string]any{"control": snap})
}

var controlNext = map[string][2]string{
	"goal.pause": {"goal", "paused"}, "goal.resume": {"goal", "active"}, "goal.clear": {"goal", "cleared"},
	"loop.pause": {"loop", "paused"}, "loop.resume": {"loop", "active"}, "loop.stop": {"loop", "cleared"},
}

func (s *Server) controlRead(id string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	return map[string]any{"control": sess.control.snapshot()}, nil
}

func (s *Server) controlAction(id, action string, args map[string]any) (any, *rpcError) {
	if action == "subgoal.add" {
		return s.addSubgoal(id, args)
	}
	next, ok := controlNext[action]
	if !ok {
		return nil, &rpcError{Code: 4004, Message: "unknown action: " + action}
	}
	s.mu.Lock()
	sess := s.sessions[id]
	if sess == nil {
		s.mu.Unlock()
		return nil, refusal("not_found", nil)
	}
	if sess.control == nil {
		sess.control = &sessionControl{}
	}
	if next[0] == "goal" {
		sess.control.goalStatus = next[1]
	} else {
		sess.control.loopStat = next[1]
	}
	snap := sess.control.snapshot()
	s.mu.Unlock()
	s.publish(sess, "session.control.update", map[string]any{"control": snap})
	return map[string]any{"control": snap, "dispatch": map[string]any{}}, nil
}

// addSubgoal appends a subgoal, refusing it for a goal replaced since the phone showed it
// (hermes_cli/goals/manager.py add_subgoal: expected_title, expected_created_at).
func (s *Server) addSubgoal(id string, args map[string]any) (any, *rpcError) {
	text, _ := args["text"].(string)
	if strings.TrimSpace(text) == "" {
		return nil, &rpcError{Code: 4004, Message: "subgoal text is required"}
	}
	s.mu.Lock()
	sess := s.sessions[id]
	if sess == nil {
		s.mu.Unlock()
		return nil, refusal("not_found", nil)
	}
	c := sess.control
	if c == nil || c.goalStatus == "" || c.goalStatus == "cleared" {
		s.mu.Unlock()
		return nil, &rpcError{Code: 5031, Message: "no goal is set"}
	}
	title, hasTitle := args["expected_title"].(string)
	created, hasCreated := args["expected_created_at"].(float64)
	if (hasTitle && title != c.goalTitle) || (hasCreated && created != c.goalCreatedAt) {
		s.mu.Unlock()
		return nil, &rpcError{Code: 5031, Message: "the goal changed since it was shown"}
	}
	c.subgoals = append(c.subgoals, strings.TrimSpace(text))
	snap := c.snapshot()
	s.mu.Unlock()
	s.publish(sess, "session.control.update", map[string]any{"control": snap})
	return map[string]any{"control": snap, "dispatch": map[string]any{}}, nil
}

// contextBreakdown is session.context_breakdown, in the shape of agent/context_breakdown.py:
// the parts add up to the demo's usage (45.1k of 128k), the conversation growing with the thread.
func (s *Server) contextBreakdown(id string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	conversation := 21000 + 400*len(sess.messages)
	parts := []struct {
		id, label string
		tokens    int
	}{
		{"system_prompt", "System prompt", 3200},
		{"tool_definitions", "Tool definitions", 12400},
		{"rules", "Rules", 1800},
		{"skills", "Skills", 4100},
		{"memory", "Memory", 2600},
		{"conversation", "Conversation", conversation},
	}
	categories := make([]map[string]any, 0, len(parts))
	total := 0
	for _, p := range parts {
		categories = append(categories, map[string]any{"id": p.id, "label": p.label, "tokens": p.tokens,
			"color": "var(--context-usage-" + p.id + ")"})
		total += p.tokens
	}
	return map[string]any{
		"categories": categories, "estimated_total": total,
		"context_max": 128000, "context_used": total, "context_percent": total * 100 / 128000,
		"context_source": "provider_usage", "context_estimated": false, "model": "fake-model",
		"context_files": []any{},
	}, nil
}

var (
	loopFlags    = regexp.MustCompile(`(?:^|\s)--(?:forever|later)(?:\s|$)`)
	loopTimes    = regexp.MustCompile(`\s--times\s+\S+`)
	loopUntil    = regexp.MustCompile(`(?s)\s--until\s+.+$`)
	loopInterval = regexp.MustCompile(`^(\d+)([smhd])$`)
)

// parseLoop reads "/loop [interval] <prompt> [flags]" as hermes_cli/loops.py does, in short:
// the prompt and the interval in seconds (0 for self-paced).
func parseLoop(arg string) (prompt string, every int) {
	raw := strings.TrimSpace(arg)
	for loopFlags.MatchString(raw) {
		raw = strings.TrimSpace(loopFlags.ReplaceAllString(raw, " "))
	}
	raw = strings.TrimSpace(loopTimes.ReplaceAllString(raw, ""))
	raw = strings.TrimSpace(loopUntil.ReplaceAllString(raw, ""))
	parts := strings.SplitN(raw, " ", 2)
	if m := loopInterval.FindStringSubmatch(parts[0]); m != nil && len(parts) == 2 {
		n, _ := strconv.Atoi(m[1])
		every = n * map[string]int{"s": 1, "m": 60, "h": 3600, "d": 86400}[m[2]]
		raw = strings.TrimSpace(parts[1])
	}
	return raw, every
}
