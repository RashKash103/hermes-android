package approvals

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"time"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

// ValueKinds are the server requests a phone may answer with a value: a sudo password, or a
// secret Hermes saves to the profile's .env (tui_gateway/contracts/server_requests.py:20-30).
var ValueKinds = map[string]bool{"sudo": true, "secret": true}

// Value answers one sudo or secret request. An empty Value skips it: sudo then fails and the
// secret is "skipped" (gateway/session_sudo_prompt.py, session_secret_prompt.py).
type Value struct {
	SessionID string
	RequestID string // srq-…
	Value     string
}

// Request is what the request asked, as Hermes holds it: for the audit log and for checking
// the phone answered the request it showed.
type Request struct {
	Method string
	// Shown is the command (sudo) or the variable's name (secret).
	Shown string
}

// ErrUnconfirmed means the answer was sent but Hermes didn't say it settled the request in time.
var ErrUnconfirmed = errors.New("hermes did not confirm the answer")

// settleWait bounds the wait for Hermes's request.cancel after the answer.
const settleWait = 5 * time.Second

// Provide answers a sudo or secret request on the bridge's own connection: it attaches (Hermes
// takes a server request's answer only from a connection subscribed to the session,
// gateway/session_server_requests.py:80-88), finds the request among the open ones, sends the
// value and waits for request.cancel with reason "resolved". The value is never logged.
func (r *Responder) Provide(ctx context.Context, v Value) (*Request, error) {
	conn, err := r.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "answered")
	raw, err := gateway.Call(ctx, conn.WS, 1, "session.resume", map[string]any{"session_id": v.SessionID, "omit_messages": true})
	if err != nil {
		return nil, refused(err)
	}
	var snap struct {
		OpenRequests []struct {
			ID     string `json:"id"`
			Method string `json:"method"`
			Params struct {
				Command string `json:"command"`
				EnvVar  string `json:"env_var"`
			} `json:"params"`
		} `json:"open_requests"`
	}
	if err := json.Unmarshal(raw, &snap); err != nil {
		return nil, fmt.Errorf("session.resume result: %w", err)
	}
	var req *Request
	for _, o := range snap.OpenRequests {
		if o.ID != v.RequestID {
			continue
		}
		if !ValueKinds[o.Method] {
			return nil, &RefusedError{Reason: "not_a_value_request"}
		}
		req = &Request{Method: o.Method, Shown: o.Params.Command}
		if o.Method == "secret" {
			req.Shown = o.Params.EnvVar
		}
	}
	if req == nil {
		return nil, ErrAlreadyResolved
	}
	frame, err := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": v.RequestID, "result": map[string]any{"value": v.Value}})
	if err != nil {
		return req, err
	}
	if err := conn.WS.Write(ctx, websocket.MessageText, frame); err != nil {
		return req, err
	}
	// A response frame gets no reply (gateway/session_controls.py:382-387): request.cancel says
	// it settled, and why.
	wait, cancel := context.WithTimeout(ctx, settleWait)
	defer cancel()
	for {
		_, msg, err := conn.WS.Read(wait)
		if err != nil {
			return req, ErrUnconfirmed
		}
		var f gateway.Frame
		if json.Unmarshal(msg, &f) != nil || f.Method != "event" {
			continue
		}
		var e struct {
			Type    string `json:"type"`
			Payload struct {
				ID     string `json:"id"`
				Reason string `json:"reason"`
			} `json:"payload"`
		}
		if json.Unmarshal(f.Params, &e) != nil || e.Type != "request.cancel" || e.Payload.ID != v.RequestID {
			continue
		}
		if e.Payload.Reason == "resolved" {
			return req, nil
		}
		return req, ErrAlreadyResolved
	}
}
