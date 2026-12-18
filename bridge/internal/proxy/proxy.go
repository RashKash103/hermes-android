// Package proxy relays the app's WebSocket to a freshly ticketed gateway
// socket. Frames pass through unchanged, with one exception: approval answers
// must arrive through the signed REST endpoint, so approval.respond is refused
// here and never reaches the gateway.
package proxy

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"time"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

// BlockedMethods are refused on the app socket with the reason given.
var BlockedMethods = map[string]string{
	"approval.respond": "approval_requires_signature",
}

// Dialer opens gateway connections. *gateway.Dialer implements it.
type Dialer interface {
	Dial(ctx context.Context) (*gateway.Conn, error)
}

// Handler serves GET /v1/ws.
type Handler struct {
	Dialer Dialer
	Log    *slog.Logger
	// OnOpen and OnClose, if set, are told when a device's socket opens and closes.
	OnOpen  func(deviceID string)
	OnClose func(deviceID string)
}

func (h *Handler) log() *slog.Logger {
	if h.Log != nil {
		return h.Log
	}
	return slog.Default()
}

// ServeHTTP upgrades the app connection and relays until either side closes.
func (h *Handler) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	deviceID := ""
	if id.Device != nil {
		deviceID = id.Device.ID
	}
	// Dial upstream first so a gateway failure is a clean HTTP 502, not a socket
	// that opens and immediately closes.
	dialCtx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	up, err := h.Dialer.Dial(dialCtx)
	cancel()
	if err != nil {
		h.log().Error("gateway dial failed", "device", deviceID, "err", err)
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusBadGateway)
		_ = json.NewEncoder(w).Encode(map[string]string{"error": "gateway_unavailable"})
		return
	}
	defer up.WS.CloseNow()

	app, err := websocket.Accept(w, r, &websocket.AcceptOptions{Subprotocols: []string{gateway.Subprotocol}})
	if err != nil {
		return
	}
	defer app.CloseNow()
	app.SetReadLimit(gateway.MaxFrame)
	if app.Subprotocol() != gateway.Subprotocol {
		_ = app.Close(websocket.StatusPolicyViolation, "subprotocol hermes-gateway-v1 required")
		return
	}
	if h.OnOpen != nil {
		h.OnOpen(deviceID)
	}
	if h.OnClose != nil {
		defer h.OnClose(deviceID)
	}

	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	appOut := newWriter(ctx, app)

	if !appOut.send(up.Ready) {
		return
	}
	upOut := newWriter(ctx, up.WS)

	errc := make(chan error, 2)
	// gateway -> app
	go func() {
		for {
			_, raw, err := up.WS.Read(ctx)
			if err != nil {
				errc <- upstreamClosed{err}
				return
			}
			if !appOut.send(raw) {
				errc <- errors.New("app write failed")
				return
			}
		}
	}()
	// app -> gateway
	go func() {
		for {
			_, raw, err := app.Read(ctx)
			if err != nil {
				errc <- err
				return
			}
			if reply := refuse(raw); reply != nil {
				if !appOut.send(reply) {
					errc <- errors.New("app write failed")
					return
				}
				continue
			}
			if !upOut.send(raw) {
				errc <- upstreamClosed{errors.New("gateway write failed")}
				return
			}
		}
	}()
	err = <-errc
	// Close with a status before cancelling ctx: cancelling a Read's context
	// tears the connection down without a close frame.
	defer stop()
	var uc upstreamClosed
	switch {
	case errors.As(err, &uc):
		// Tell the app the gateway went away so it reconnects with a new ticket.
		code := websocket.CloseStatus(uc.err)
		if code == -1 {
			code = websocket.StatusGoingAway
		}
		h.log().Info("gateway closed app relay", "device", deviceID, "code", int(code))
		_ = app.Close(websocket.StatusTryAgainLater, "gateway closed")
	default:
		_ = up.WS.Close(websocket.StatusNormalClosure, "")
	}
}

type upstreamClosed struct{ err error }

func (u upstreamClosed) Error() string { return "upstream: " + u.err.Error() }

// refuse returns an error reply for a blocked request, or nil to forward it.
func refuse(raw []byte) []byte {
	var f gateway.Frame
	if json.Unmarshal(raw, &f) != nil || !f.IsRequest() {
		return nil
	}
	reason, blocked := BlockedMethods[f.Method]
	if !blocked {
		return nil
	}
	out, _ := json.Marshal(map[string]any{
		"jsonrpc": "2.0",
		"id":      f.ID,
		"error": map[string]any{
			"code":    4003,
			"message": reason,
			"data":    map[string]any{"reason": reason, "detail": "answer approvals with POST /v1/requests/{id}/respond signed by the approval key"},
		},
	})
	return out
}

// writer serializes writes to one socket from several goroutines.
type writer struct {
	ctx context.Context
	c   *websocket.Conn
	ch  chan []byte
	ok  chan bool
}

func newWriter(ctx context.Context, c *websocket.Conn) *writer {
	w := &writer{ctx: ctx, c: c, ch: make(chan []byte), ok: make(chan bool)}
	go func() {
		for {
			select {
			case raw := <-w.ch:
				wctx, cancel := context.WithTimeout(ctx, 30*time.Second)
				err := c.Write(wctx, websocket.MessageText, raw)
				cancel()
				w.ok <- err == nil
			case <-ctx.Done():
				return
			}
		}
	}()
	return w
}

func (w *writer) send(raw []byte) bool {
	select {
	case w.ch <- raw:
	case <-w.ctx.Done():
		return false
	}
	select {
	case ok := <-w.ok:
		return ok
	case <-w.ctx.Done():
		return false
	}
}
