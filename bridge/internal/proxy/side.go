package proxy

import "encoding/json"

// maxSideQuestion bounds a /btw question, as the composer bounds a message.
const maxSideQuestion = 8000

// btwRule is prompt.btw (tui_gateway/methods_prompt.py): a side question answered from a snapshot
// of the thread with every tool denied at dispatch (agent/side_question.py), so it can't run
// anything that needs an approval, and its text never reaches the main session, where a bare "yes"
// could answer one. Only the session and the question pass: no attachments.
// prompt.background stays off: it runs a full agent with tools in the background.
func btwRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", "prompt.btw takes only session_id and text from the app"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	for k := range p {
		if k != "session_id" && k != "text" {
			return deny
		}
	}
	var text string
	if json.Unmarshal(p["text"], &text) != nil || text == "" || len(text) > maxSideQuestion {
		return deny
	}
	return nil
}
