package proxy

import (
	"encoding/json"
)

// session.control runs one of a closed set of goal, loop and heartbeat actions on a session
// (tui_gateway/methods_session_control.py, Hermes v1.0.7). The phone gets the ones that pause,
// resume, stop or clear, and subgoals, which are text the judge checks. Left out: anything named
// goal.gate (Hermes refuses those here too: a gate is a shell command run with no approval).
// goal.unwait only lifts a wait on a process; a resumed goal or loop runs ordinary turns, whose
// tool calls still ask for approval.
var controlActions = map[string]bool{
	"goal.pause": true, "goal.resume": true, "goal.clear": true, "goal.unwait": true,
	"loop.pause": true, "loop.resume": true, "loop.stop": true,
	"subgoal.add": true, "subgoal.remove": true, "subgoal.clear": true,
	"heartbeat.pause": true, "heartbeat.resume": true, "heartbeat.clear": true,
}

var controlParams = map[string]bool{"session_id": true, "action": true, "args": true, "profile": true}

func controlRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if err := json.Unmarshal(params, &p); err != nil {
		return &refusal{"invalid_params", "session.control takes an object"}
	}
	for k := range p {
		if !controlParams[k] {
			return &refusal{"invalid_params", "session.control doesn't take " + k}
		}
	}
	var action string
	if err := json.Unmarshal(p["action"], &action); err != nil || !controlActions[action] {
		return &refusal{"operation_not_allowed", "that control isn't available from the phone"}
	}
	return nil
}
