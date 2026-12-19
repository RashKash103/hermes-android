// Package proxy relays the app's WebSocket to a freshly ticketed gateway
// socket. Frames pass through unchanged, but the app may only call the methods
// in policy.go: approvals must arrive through the signed REST endpoint, so
// everything that answers or switches off an approval is refused here and never
// reaches the gateway.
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

	policy := newConnState()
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
			policy.fromGateway(raw)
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
			reply, forward := policy.fromApp(raw)
			if reply != nil {
				h.log().Info("refused app request", "device", deviceID, "reply", string(reply))
				if !appOut.send(reply) {
					errc <- errors.New("app write failed")
					return
				}
			}
			if forward == nil {
				continue
			}
			if !upOut.send(forward) {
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
