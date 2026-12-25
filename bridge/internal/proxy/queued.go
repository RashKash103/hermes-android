package proxy

import "encoding/json"

// A message sent while a turn runs waits in Hermes' queue as an admission (Hermes 1.1,
// gateway/session_controls.py, gateway/session_queued_controls.py). The phone may take it back,
// hand it to the running turn, or read where it stands, by its admission id:
//   - prompt.cancel withdraws a queued admission, or stops the turn it started, as
//     session.interrupt does; stopping a turn can deny an open approval, never allow one.
//   - prompt.steer_queued gives the admission's text to the running agent with agent.steer, the
//     path session.steer takes: the person's words for the model, never a control. Hermes refuses
//     to steer a queued slash command. The text itself passed promptSubmit's check when sent.
//   - prompt.receipt only reads.
//
// All three are "authority" in serve mode (tests/hermes_cli/serve_handler_ledger.json).
func queuedRule(c *connState, params json.RawMessage) *refusal {
	var p struct {
		SessionID string `json:"session_id"`
	}
	_ = json.Unmarshal(params, &p)
	if !c.isAttached(p.SessionID) {
		return &refusal{"session_not_attached", "open the thread (session.create or session.resume) on this connection first"}
	}
	return nil
}
