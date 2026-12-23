package proxy

import (
	"encoding/json"
	"regexp"
)

// Archiving and deleting threads. Checked against Hermes v1.0.7 (tui_gateway/methods_session.py):
//   - session.archive sets or clears the archived flag on a session and its lineage
//     (persistence set_archived) and fires the on_session_delete plugin hook. It touches no
//     approval: approvals live with a running turn, and nothing in Hermes' core listens to the hook.
//   - session.delete removes a stored session and its transcripts, and refuses one that is
//     running (4023), so there is no turn left with an approval to answer.
//
// Only session_id (and archived) pass: profile, which would reach another profile's store, stays off.
var sessionTarget = regexp.MustCompile(`^[A-Za-z0-9_.:-]{1,128}$`)

func sessionArchiveRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", "session.archive takes a session_id and archived (true or false)"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil || len(p) != 2 {
		return deny
	}
	var id string
	var archived bool
	if json.Unmarshal(p["session_id"], &id) != nil || !sessionTarget.MatchString(id) ||
		p["archived"] == nil || json.Unmarshal(p["archived"], &archived) != nil {
		return deny
	}
	return nil
}

func sessionDeleteRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", "session.delete takes only a session_id"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil || len(p) != 1 {
		return deny
	}
	var id string
	if json.Unmarshal(p["session_id"], &id) != nil || !sessionTarget.MatchString(id) {
		return deny
	}
	return nil
}

// Hermes v1.0.8's serve mode refuses session.archive and session.delete as unknown methods
// (tests/hermes_cli/serve_handler_ledger.json: "authority refuses (-32601)"), so the hermes-android
// plugin does the same through Hermes' own session store (internal/hermesplugin/hermes-android
// archive_session, delete_session), with the same parameters. delete_session takes only archived
// threads, and refuses one a turn still holds.
const (
	archiveSessionMethod = "plugin.hermes-android.archive_session"
	deleteSessionMethod  = "plugin.hermes-android.delete_session"
)

// Temporary threads (internal/hermesplugin/hermes-android temporary.py). set_temporary marks a
// thread: the plugin's pre_tool_call hook then blocks Hermes' memory and skill_manage tools in it,
// which only keeps something from being saved. end_temporary deletes a marked thread and refuses
// any other, so it reaches no thread the app socket couldn't already archive and delete. Neither
// runs a turn, nor answers or turns off an approval.
const (
	setTemporaryMethod = "plugin.hermes-android.set_temporary"
	endTemporaryMethod = "plugin.hermes-android.end_temporary"
)

// onlySessionID admits params of just {session_id}, a thread id.
func onlySessionID(method string) check {
	return func(_ *connState, params json.RawMessage) *refusal {
		deny := &refusal{"invalid_params", method + " takes only a session_id"}
		var p map[string]json.RawMessage
		if json.Unmarshal(params, &p) != nil || len(p) != 1 {
			return deny
		}
		var id string
		if json.Unmarshal(p["session_id"], &id) != nil || !sessionTarget.MatchString(id) {
			return deny
		}
		return nil
	}
}

// archivedMethod is the hermes-android plugin's list of archived threads
// (internal/hermesplugin/hermes-android archived_sessions), read through Hermes' read-only store
// reader: session.list never lists archived sessions. It runs no turn and changes nothing.
const archivedMethod = "plugin.hermes-android.archived_sessions"

func archivedRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", archivedMethod + " takes an optional limit (1-100) and offset"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	for k, v := range p {
		var n int
		if (k != "limit" && k != "offset") || json.Unmarshal(v, &n) != nil || n < 0 || (k == "limit" && (n < 1 || n > 100)) {
			return deny
		}
	}
	return nil
}

// threadFlagsMethod is the hermes-android plugin's read of which listed threads are hidden or
// unread (internal/hermesplugin/hermes-android thread_flags), through Hermes' read-only store
// reader: session.list's rows carry neither. It runs no turn and changes nothing.
const threadFlagsMethod = "plugin.hermes-android.thread_flags"

// maxThreadFlags matches the plugin's MAX_FLAGS.
const maxThreadFlags = 200

func threadFlagsRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", threadFlagsMethod + " takes only session_ids, a list of 1-200 thread ids"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil || len(p) != 1 {
		return deny
	}
	var ids []string
	if json.Unmarshal(p["session_ids"], &ids) != nil || len(ids) < 1 || len(ids) > maxThreadFlags {
		return deny
	}
	for _, id := range ids {
		if !sessionTarget.MatchString(id) {
			return deny
		}
	}
	return nil
}
