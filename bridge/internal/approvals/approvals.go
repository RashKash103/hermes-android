// Package approvals answers Hermes prompts for a phone: approvals, which its approval key
// signed, and questions.
//
// The app socket can never answer an approval (internal/proxy/policy.go). The bridge does it on
// a connection of its own: Hermes takes approval.respond only from a connection subscribed to the
// session (gateway/session_authority.py:1494-1513), so it attaches without the transcript, answers
// and closes, which detaches it.
package approvals

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

// Choices are the answers Hermes offers (gateway/session_pending_controls.py:19-39). Which of
// them a given prompt allows is Hermes' to check.
var Choices = map[string]bool{"once": true, "session": true, "always": true, "deny": true}

// Answer is one approval answer.
type Answer struct {
	SessionID  string
	Generation int64
	PromptID   string
	Choice     string
	// Include is a batched job card's kept jobs (1-based); nil for every other answer.
	Include []int
}

// ErrAlreadyResolved means the prompt was answered elsewhere, timed out or the turn ended.
var ErrAlreadyResolved = errors.New("already resolved")

// RefusedError is Hermes refusing the answer, with its reason (stale_generation, invalid_params…).
type RefusedError struct{ Reason string }

func (e *RefusedError) Error() string { return "hermes refused the answer: " + e.Reason }

// Responder sends answers to the gateway.
type Responder struct {
	Dialer *gateway.Dialer
}

// Respond answers the prompt. It returns ErrAlreadyResolved or a *RefusedError when Hermes
// did not take it.
func (r *Responder) Respond(ctx context.Context, a Answer) error {
	params := map[string]any{
		"session_id": a.SessionID, "execution_generation": a.Generation, "prompt_id": a.PromptID, "choice": a.Choice,
	}
	if a.Include != nil {
		params["include"] = a.Include
	}
	return r.call(ctx, a.SessionID, "approval.respond", params)
}

// Clarification answers a question Hermes asked (a clarify prompt).
type Clarification struct {
	SessionID  string
	Generation int64
	PromptID   string
	Answer     string
}

// Clarify answers a question. Hermes refuses it unless the prompt is a clarify
// (gateway/session_pending_controls.py:83), so it can never answer an approval.
func (r *Responder) Clarify(ctx context.Context, c Clarification) error {
	return r.call(ctx, c.SessionID, "clarify.respond", map[string]any{
		"session_id": c.SessionID, "execution_generation": c.Generation, "prompt_id": c.PromptID, "answer": c.Answer,
	})
}

func (r *Responder) call(ctx context.Context, sessionID, method string, params map[string]any) error {
	conn, err := r.Dialer.Dial(ctx)
	if err != nil {
		return err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "answered")
	if _, err := gateway.Call(ctx, conn.WS, 1, "session.resume", map[string]any{"session_id": sessionID, "omit_messages": true}); err != nil {
		return refused(err)
	}
	res, err := gateway.Call(ctx, conn.WS, 2, method, params)
	if err != nil {
		return refused(err)
	}
	var out struct {
		Status string `json:"status"`
	}
	if err := json.Unmarshal(res, &out); err != nil {
		return fmt.Errorf("%s result: %w", method, err)
	}
	switch out.Status {
	case "resolved":
		return nil
	case "already_resolved":
		return ErrAlreadyResolved
	}
	return fmt.Errorf("%s status %q", method, out.Status)
}

func refused(err error) error {
	var rpcErr *gateway.RPCError
	if !errors.As(err, &rpcErr) {
		return err
	}
	var data struct {
		Reason string `json:"reason"`
	}
	_ = json.Unmarshal(rpcErr.Data, &data)
	if data.Reason == "" {
		data.Reason = rpcErr.Message
	}
	return &RefusedError{Reason: data.Reason}
}
