package proxy

import (
	"encoding/json"
)

// progressMethod is the hermes-android plugin's read of its progress trackers (progress.py
// listed): one by ref, a thread's, or every current one. It reads the files the show_progress tool
// writes and runs no turn, touches no prompt, so it can't answer or turn off an approval.
const progressMethod = "plugin.hermes-android.progress"

func progressRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if len(params) == 0 || string(params) == "null" {
		return nil
	}
	if json.Unmarshal(params, &p) != nil || len(p) > 1 {
		return &refusal{"invalid_params", progressMethod + " takes one of ref or session_id, or nothing"}
	}
	var v string
	switch {
	case len(p) == 0:
		return nil
	case p["ref"] != nil:
		if json.Unmarshal(p["ref"], &v) != nil || !artifactRef.MatchString(v) {
			return &refusal{"invalid_params", "ref must be 16 hex digits"}
		}
	case p["session_id"] != nil:
		if json.Unmarshal(p["session_id"], &v) != nil || !sessionTarget.MatchString(v) {
			return &refusal{"invalid_params", "session_id must be a session's id"}
		}
	default:
		return &refusal{"invalid_params", progressMethod + " takes one of ref or session_id, or nothing"}
	}
	return nil
}
