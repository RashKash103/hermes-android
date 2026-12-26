package proxy

import (
	"encoding/json"
	"strings"
)

// Every method the app socket allows takes an exact parameter list: the parameters the app sends
// today, each of its type. The gateway's behaviour depends on parameters as much as on methods
// (prompt.submit's attachments name host files; session.create's yolo turns approvals off), so a
// parameter nobody reviewed never reaches it. With the bridge's own re-encoding (canon.go) the
// gateway then sees exactly these keys and values.

// kind is what a parameter's value may be.
type kind int

const (
	str     kind = iota // a string
	num                 // a number
	boolean             // true or false
	scalar              // a string, number, boolean or null
	nullStr             // a string or null
	object              // an object or null, checked by the method's own rule
)

// shape is an object's exact keys. A nested object is a shape of its own.
type shape map[string]any // kind, shape or list

// list is an array of at most max objects of one shape.
type list struct {
	of  shape
	max int
}

func (l list) fits(v any) bool {
	items, ok := v.([]any)
	if !ok || len(items) > l.max {
		return false
	}
	for _, it := range items {
		if !l.of.fits(it) {
			return false
		}
	}
	return true
}

// fits reports whether v is an object with only shape's keys, each of its kind.
func (s shape) fits(v any) bool {
	obj, ok := v.(map[string]any)
	if !ok {
		return false
	}
	for k, val := range obj {
		want, ok := s[k]
		if !ok {
			return false
		}
		switch w := want.(type) {
		case kind:
			if !w.fits(val) {
				return false
			}
		case shape:
			if !w.fits(val) {
				return false
			}
		case list:
			if !w.fits(val) {
				return false
			}
		}
	}
	return true
}

func (k kind) fits(v any) bool {
	switch v.(type) {
	case string:
		return k == str || k == scalar || k == nullStr
	case json.Number:
		return k == num || k == scalar
	case bool:
		return k == boolean || k == scalar
	case nil:
		return k == scalar || k == nullStr || k == object
	case map[string]any:
		return k == object
	}
	return false
}

var (
	session      = shape{"session_id": str}
	clientInfo   = shape{"name": str, "version": str, "kind": str}
	mutateFields = shape{"session_id": str, "request_id": str, "operation": str, "expected_revision": num, "expected_generation": num}
	// session.mutate's payload, per operation the app sends (ThreadRepository.mutate, Folders).
	mutatePayloads = map[string]shape{
		"branch":    {"through_message_id": scalar},
		"model":     {"model": str, "provider": str, "confirm": scalar},
		"reasoning": {"effort": nullStr},
		"sidebar": {
			"project_membership": shape{"state": str, "project_id": str},
			"pinned":             boolean, "hidden": boolean, "unread": boolean,
		},
		"rename":   {"title": str},
		"compress": {},
		"reset":    {},
	}
)

// paramShapes are the parameters of the methods whose rule is only their shape.
var paramShapes = map[string]shape{
	"gateway.ping":        {},
	"client.hello":        {"capabilities": shape{"server_requests": boolean, "client": clientInfo}},
	"client.capabilities": {"server_requests": boolean, "device": object}, // device: device.go
	"runtime.describe":    {},
	// No yolo (approvals off), no api_key or base_url (credentials stay off the bridge).
	"session.create":       {"source": str, "project_id": str, "client": clientInfo},
	"session.resume":       {"session_id": str, "last_sequence": num, "replay_epoch": str, "omit_messages": boolean, "display_projection": boolean},
	"session.detach":       {"session_id": str, "subscription_id": str},
	"session.list":         {"scope": str, "picker": boolean, "limit": num, "query": str, "cursor": scalar, "include_hidden": boolean},
	"session.active_list":  {},
	"session.events.since": {"session_id": str, "last_sequence": num, "replay_epoch": str},
	"session.transcript":   {"session_id": str, "subagent_id": str, "cursor": scalar, "limit": num, "order": str},
	"session.interrupt":    {"session_id": str, "execution_generation": num},
	"session.steer":        {"session_id": str, "text": str, "execution_generation": num},
	// No attachments (host paths), unattended, api_text, model_override, profile and the rest.
	"prompt.submit": {
		"session_id": str, "text": str, "submission_id": str,
		"truncate_before_row_id": scalar, "confirm_truncate": boolean, "confirm_empty_truncate": boolean,
		// A call's turn (policy.go promptSubmit, voice.go): model input and routing only.
		"surface": str, "voice_context": str, "voice_turn": boolean, "interrupted": boolean,
	},
	// A message waiting behind the running turn, by its admission (Hermes 1.1; queued.go).
	"prompt.cancel":             {"session_id": str, "admission_id": str},
	"prompt.steer_queued":       {"session_id": str, "admission_id": str},
	"prompt.receipt":            {"session_id": str, "admission_id": str},
	"clarify.respond":           {"session_id": str, "prompt_id": str, "answer": str, "execution_generation": num},
	"subagent.steer":            {"session_id": str, "subagent_id": str, "text": str},
	"subagent.interrupt":        {"session_id": str, "subagent_id": str},
	"subagent.list":             session,
	"subagent.roster":           session,
	"process.list":              session,
	"process.kill":              {"session_id": str, "process_id": str},
	"session.control.read":      session,
	"session.context_breakdown": session,
	"rollback.list":             session,
	"rollback.diff":             {"session_id": str, "hash": str},
	"config.get":                {"session_id": str, "key": str},
	"config.set":                {"session_id": str, "key": str, "value": scalar},
	"model.options":             {"session_id": str, "explicit_only": boolean, "refresh": boolean},
	"provider.auth.refresh":     {"provider": str},
	"projects.list":             {},
	"projects.tree":             {"preview_limit": num},
	"projects.get":              {"id": str},
	"projects.project_sessions": {"project_id": str, "limit": num},
	"projects.create":           {"name": str, "color": str},
	"projects.update":           {"id": str, "name": str, "color": str},
	"projects.archive":          {"id": str},
	"projects.delete":           {"id": str},
}

// paramsRefusal checks params against the method's shape, if it has one: nil when they fit.
func paramsRefusal(method string, params map[string]any) *refusal {
	s, ok := paramShapes[method]
	if !ok || s.fits(params) {
		return nil
	}
	var extra []string
	for k := range params {
		if _, ok := s[k]; !ok {
			extra = append(extra, k)
		}
	}
	detail := method + " takes only the parameters the app sends"
	if len(extra) > 0 {
		detail += "; not " + strings.Join(extra, ", ")
	}
	return &refusal{"invalid_params", detail}
}

// mutatePayloadFits checks session.mutate's payload against its operation's shape.
func mutatePayloadFits(operation string, payload any) bool {
	s, ok := mutatePayloads[operation]
	return ok && s.fits(payload)
}
