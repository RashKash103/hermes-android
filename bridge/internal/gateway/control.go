// Package gateway connects to the Hermes gateway: it mints tickets on the local
// control socket and dials the gateway's JSON-RPC WebSocket over loopback.
//
// Protocol notes and citations into the Hermes source: docs/spikes/protocol.md.
package gateway

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/url"
	"slices"
	"strings"
	"time"
)

// ControlProtocol is the control socket protocol version this bridge speaks.
const ControlProtocol = 1

// RuntimeProtocol is the gateway runtime protocol this bridge supports.
const RuntimeProtocol = 1

// RequiredCapabilities must all appear in identify's capabilities.
var RequiredCapabilities = []string{"session-authority-v1"}

// ControlRequest is one control-socket request line.
type ControlRequest struct {
	Protocol int            `json:"protocol"`
	ID       any            `json:"id"`
	Verb     string         `json:"verb"`
	Params   map[string]any `json:"params,omitempty"`
}

// ControlReply is one control-socket reply line.
type ControlReply struct {
	OK       bool            `json:"ok"`
	Protocol int             `json:"protocol"`
	ID       any             `json:"id"`
	Result   json.RawMessage `json:"result,omitempty"`
	Error    string          `json:"error,omitempty"`
}

// Identity is identify's result: the runtime descriptor.
type Identity struct {
	RuntimeProtocol int      `json:"runtime_protocol"`
	State           string   `json:"state"`
	InstanceID      string   `json:"instance_id"`
	AuthorityEpoch  int64    `json:"authority_epoch"`
	APIOrigin       string   `json:"api_origin"`
	Capabilities    []string `json:"capabilities"`
	CodeSHA         string   `json:"code_sha"`
	ServedProfiles  []struct {
		Home      string `json:"home"`
		ProfileID string `json:"profile_id"`
	} `json:"served_profiles"`
}

// Ticket is session-ticket's result.
type Ticket struct {
	Ticket           string `json:"ticket"`
	ExpiresInSeconds int    `json:"expires_in_seconds"`
	InstanceID       string `json:"instance_id"`
	ProfileID        string `json:"profile_id"`
	RuntimeProtocol  int    `json:"runtime_protocol"`
}

// RefusedError is a control-socket error reply, e.g.
// "PermissionError: stale runtime instance".
type RefusedError struct{ Message string }

func (e *RefusedError) Error() string { return "gateway refused: " + e.Message }

// Stale reports whether the instance changed and identify must be repeated.
func (e *RefusedError) Stale() bool { return strings.Contains(e.Message, "stale runtime instance") }

// IncompatibleError means the gateway does not offer what the bridge depends on.
// The bridge fails loudly on it instead of retrying.
type IncompatibleError struct{ Reason string }

func (e *IncompatibleError) Error() string { return "incompatible Hermes gateway: " + e.Reason }

// Control talks to $HERMES_HOME/gateway.sock.
type Control struct {
	SocketPath string
	Timeout    time.Duration
}

func (c *Control) timeout() time.Duration {
	if c.Timeout > 0 {
		return c.Timeout
	}
	return 5 * time.Second
}

// Call sends one request and reads one reply. A connection carries exactly one exchange.
func (c *Control) Call(ctx context.Context, req ControlRequest) (*ControlReply, error) {
	ctx, cancel := context.WithTimeout(ctx, c.timeout())
	defer cancel()
	var d net.Dialer
	conn, err := d.DialContext(ctx, "unix", c.SocketPath)
	if err != nil {
		return nil, fmt.Errorf("control socket: %w", err)
	}
	defer conn.Close()
	if dl, ok := ctx.Deadline(); ok {
		_ = conn.SetDeadline(dl)
	}
	line, err := json.Marshal(req)
	if err != nil {
		return nil, err
	}
	if _, err := conn.Write(append(line, '\n')); err != nil {
		return nil, fmt.Errorf("control socket write: %w", err)
	}
	r := bufio.NewReaderSize(conn, 64<<10)
	raw, err := r.ReadBytes('\n')
	if err != nil && len(raw) == 0 {
		return nil, fmt.Errorf("control socket read: %w", err)
	}
	var reply ControlReply
	if err := json.Unmarshal(raw, &reply); err != nil {
		return nil, fmt.Errorf("control socket reply is not JSON: %w", err)
	}
	if !reply.OK {
		return &reply, &RefusedError{Message: reply.Error}
	}
	return &reply, nil
}

// Identify returns the runtime descriptor and checks it against what the bridge requires.
func (c *Control) Identify(ctx context.Context) (*Identity, error) {
	reply, err := c.Call(ctx, ControlRequest{Protocol: ControlProtocol, ID: 1, Verb: "identify"})
	if err != nil {
		return nil, err
	}
	var id Identity
	if err := json.Unmarshal(reply.Result, &id); err != nil {
		return nil, fmt.Errorf("identify result: %w", err)
	}
	if err := id.Check(); err != nil {
		return nil, err
	}
	return &id, nil
}

// NotReadyError means the gateway is starting, draining or settling a conflict: wait and retry.
// Until it is ready, identify can lack the runtime fields (capabilities among them), so nothing
// else in it is judged yet.
type NotReadyError struct{ State string }

func (e *NotReadyError) Error() string { return fmt.Sprintf("gateway not ready (state %q)", e.State) }

// Check validates the descriptor the way Hermes's own clients do
// (hermes_cli/gateway_runtime.py, discover): readiness first, then what the bridge needs.
func (id *Identity) Check() error {
	if id.State != "ready" {
		return &NotReadyError{State: id.State}
	}
	if id.RuntimeProtocol != RuntimeProtocol {
		return &IncompatibleError{Reason: fmt.Sprintf("runtime_protocol %d, bridge supports %d", id.RuntimeProtocol, RuntimeProtocol)}
	}
	for _, capability := range RequiredCapabilities {
		if !slices.Contains(id.Capabilities, capability) {
			return &IncompatibleError{Reason: "missing capability " + capability}
		}
	}
	if id.InstanceID == "" || len(id.ServedProfiles) == 0 || id.ServedProfiles[0].ProfileID == "" {
		return &IncompatibleError{Reason: "identify has no instance_id or served profile"}
	}
	u, err := url.Parse(id.APIOrigin)
	if err != nil || u.Scheme != "http" || u.Port() == "" {
		return &IncompatibleError{Reason: fmt.Sprintf("api_origin %q is not an http URL with a port", id.APIOrigin)}
	}
	if ip := net.ParseIP(u.Hostname()); ip == nil || !ip.IsLoopback() {
		return &IncompatibleError{Reason: fmt.Sprintf("api_origin %q is not loopback", id.APIOrigin)}
	}
	return nil
}

// ProfileID is the default served profile.
func (id *Identity) ProfileID() string { return id.ServedProfiles[0].ProfileID }

// WebSocketURL derives the gateway socket URL from api_origin.
func (id *Identity) WebSocketURL() string {
	return "ws" + strings.TrimPrefix(id.APIOrigin, "http") + "/api/ws"
}

// SessionTicketRequest builds the public session-ticket request.
func SessionTicketRequest(profileID, instanceID string) ControlRequest {
	return ControlRequest{
		Protocol: ControlProtocol,
		ID:       1,
		Verb:     "session-ticket",
		Params:   map[string]any{"profile_id": profileID, "instance_id": instanceID, "purpose": "interactive"},
	}
}

// SessionTicket mints a single-use, 30-second ticket for one WebSocket dial.
func (c *Control) SessionTicket(ctx context.Context, id *Identity) (*Ticket, error) {
	reply, err := c.Call(ctx, SessionTicketRequest(id.ProfileID(), id.InstanceID))
	if err != nil {
		return nil, err
	}
	var t Ticket
	if err := json.Unmarshal(reply.Result, &t); err != nil {
		return nil, fmt.Errorf("session-ticket result: %w", err)
	}
	if t.Ticket == "" || len(t.Ticket) > 256 {
		return nil, errors.New("session-ticket returned an invalid ticket")
	}
	if t.RuntimeProtocol != RuntimeProtocol || t.InstanceID != id.InstanceID || t.ProfileID != id.ProfileID() {
		return nil, &IncompatibleError{Reason: "session-ticket reply does not echo the requested binding"}
	}
	return &t, nil
}
