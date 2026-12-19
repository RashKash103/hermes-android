package fakegateway

import "time"

// sessionControl is the goal and loop a session runs ("/control" starts both), as
// tui_gateway/methods_session_control.py reports them.
type sessionControl struct {
	goalTitle, goalStatus string
	turnsUsed, maxTurns   int
	loopPrompt, loopStat  string
	loopEvery, loopTicks  int
}

func (c *sessionControl) snapshot() map[string]any {
	out := map[string]any{"goal": nil, "loop": nil, "heartbeat": nil, "revision": "", "updated_at": nil}
	if c == nil {
		return out
	}
	if c.goalStatus != "" && c.goalStatus != "cleared" {
		out["goal"] = map[string]any{"title": c.goalTitle, "status": c.goalStatus, "turns_used": c.turnsUsed,
			"max_turns": c.maxTurns, "contract": map[string]any{}, "subgoals": []string{"Tests pass"}, "gates": []any{}}
	}
	if c.loopStat != "" && c.loopStat != "cleared" {
		out["loop"] = map[string]any{"prompt": c.loopPrompt, "status": c.loopStat, "mode": "interval",
			"interval_seconds": c.loopEvery, "ticks_fired": c.loopTicks,
			"next_due_at": float64(time.Now().Add(time.Duration(c.loopEvery) * time.Second).Unix())}
	}
	out["revision"] = c.goalStatus + "/" + c.loopStat
	return out
}

// startControl gives the session a goal and a loop and tells its viewers.
func (s *Server) startControl(sess *session) {
	s.mu.Lock()
	sess.control = &sessionControl{goalTitle: "Ship the release", goalStatus: "active", turnsUsed: 2, maxTurns: 8,
		loopPrompt: "Check the nightly build", loopStat: "active", loopEvery: 300, loopTicks: 3}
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

func (s *Server) controlAction(id, action string) (any, *rpcError) {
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
