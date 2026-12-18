package gateway

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"

	"github.com/coder/websocket"
)

// Subprotocol is the gateway WebSocket subprotocol.
const Subprotocol = "hermes-gateway-v1"

// TicketProtocolPrefix carries the ticket as a second offered subprotocol.
const TicketProtocolPrefix = "hermes-gateway-ticket."

// MaxFrame is the largest frame accepted from either side. Snapshots from
// session.resume carry whole transcripts, so this is generous.
const MaxFrame = 32 << 20

// Frame is the part of a JSON-RPC frame the bridge looks at. Everything else
// is relayed untouched.
type Frame struct {
	JSONRPC string          `json:"jsonrpc,omitempty"`
	ID      json.RawMessage `json:"id,omitempty"`
	Method  string          `json:"method,omitempty"`
	Params  json.RawMessage `json:"params,omitempty"`
	Result  json.RawMessage `json:"result,omitempty"`
	Error   *RPCError       `json:"error,omitempty"`
}

// RPCError is a JSON-RPC error object.
type RPCError struct {
	Code    int             `json:"code"`
	Message string          `json:"message"`
	Data    json.RawMessage `json:"data,omitempty"`
}

func (e *RPCError) Error() string { return fmt.Sprintf("rpc error %d: %s", e.Code, e.Message) }

// IsRequest reports whether the frame is a request (has a method and an id).
func (f *Frame) IsRequest() bool { return f.Method != "" && len(f.ID) > 0 && string(f.ID) != "null" }

// IsNotification reports whether the frame is a notification (method, no id).
func (f *Frame) IsNotification() bool {
	return f.Method != "" && (len(f.ID) == 0 || string(f.ID) == "null")
}

// EventParams are the params of a method:"event" notification.
type EventParams struct {
	Type                string          `json:"type"`
	SessionID           string          `json:"session_id,omitempty"`
	Payload             json.RawMessage `json:"payload,omitempty"`
	ReplayEpoch         string          `json:"replay_epoch,omitempty"`
	Seq                 *int64          `json:"seq,omitempty"`
	AuthorityEpoch      *int64          `json:"authority_epoch,omitempty"`
	ExecutionGeneration *int64          `json:"execution_generation,omitempty"`
	AdmissionID         string          `json:"admission_id,omitempty"`
}

// ReadyPayload is the payload of the first gateway.ready event.
type ReadyPayload struct {
	ReplayEpoch      string `json:"replay_epoch"`
	ResumedHandshake bool   `json:"resumed_handshake"`
	SessionAuthority bool   `json:"session_authority"`
	Heartbeat        bool   `json:"heartbeat"`
}

// Dialer opens authenticated gateway connections.
type Dialer struct {
	Control *Control
	// HTTPClient is used for the WebSocket handshake, for tests.
	HTTPClient *http.Client
}

// Conn is an open gateway socket and the raw gateway.ready frame it started with.
type Conn struct {
	WS       *websocket.Conn
	Ready    []byte
	Identity *Identity
}

// Dial identifies the gateway, mints a ticket and opens the socket. It checks
// the subprotocol and the gateway.ready frame and fails with IncompatibleError
// if the gateway is not one the bridge can use.
func (d *Dialer) Dial(ctx context.Context) (*Conn, error) {
	id, err := d.Control.Identify(ctx)
	if err != nil {
		return nil, err
	}
	ticket, err := d.Control.SessionTicket(ctx, id)
	var refused *RefusedError
	if errors.As(err, &refused) && refused.Stale() {
		// The gateway restarted between identify and session-ticket.
		if id, err = d.Control.Identify(ctx); err != nil {
			return nil, err
		}
		ticket, err = d.Control.SessionTicket(ctx, id)
	}
	if err != nil {
		return nil, err
	}
	ws, resp, err := websocket.Dial(ctx, id.WebSocketURL(), &websocket.DialOptions{
		HTTPClient:   d.HTTPClient,
		Subprotocols: []string{Subprotocol, TicketProtocolPrefix + ticket.Ticket},
	})
	if err != nil {
		if resp != nil {
			return nil, fmt.Errorf("gateway dial: HTTP %d: %w", resp.StatusCode, err)
		}
		return nil, fmt.Errorf("gateway dial: %w", err)
	}
	ws.SetReadLimit(MaxFrame)
	if ws.Subprotocol() != Subprotocol {
		_ = ws.Close(websocket.StatusProtocolError, "subprotocol")
		return nil, &IncompatibleError{Reason: fmt.Sprintf("gateway selected subprotocol %q", ws.Subprotocol())}
	}
	_, ready, err := ws.Read(ctx)
	if err != nil {
		return nil, fmt.Errorf("gateway closed before gateway.ready: %w", err)
	}
	if err := checkReady(ready); err != nil {
		_ = ws.Close(websocket.StatusProtocolError, "unexpected first frame")
		return nil, err
	}
	return &Conn{WS: ws, Ready: ready, Identity: id}, nil
}

func checkReady(raw []byte) error {
	var f Frame
	if err := json.Unmarshal(raw, &f); err != nil {
		return &IncompatibleError{Reason: "first frame is not JSON"}
	}
	var ev EventParams
	if f.Method != "event" || json.Unmarshal(f.Params, &ev) != nil || ev.Type != "gateway.ready" {
		return &IncompatibleError{Reason: "first frame is not gateway.ready"}
	}
	var p ReadyPayload
	if err := json.Unmarshal(ev.Payload, &p); err != nil {
		return &IncompatibleError{Reason: "gateway.ready payload is not an object"}
	}
	if !p.SessionAuthority {
		return &IncompatibleError{Reason: "gateway.ready does not advertise session_authority"}
	}
	return nil
}
