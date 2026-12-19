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
	"sync"
	"time"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/userauth"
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
	// Paired, if set, says whether a device is still paired. Every open socket asks it every
	// RecheckEvery (default 30s) and closes when it says no: a phone revoked from the CLI, which
	// runs in another process, loses its socket within that time. CloseDevice is immediate.
	Paired       func(ctx context.Context, deviceID string) bool
	RecheckEvery time.Duration
	// ApprovalOpen, if set, says whether an approval is open in a session as the inbox watcher,
	// which follows every thread, sees it. A socket also refuses an approval word for an approval
	// it saw itself; either is enough.
	ApprovalOpen func(sessionID string) bool

	mu   sync.Mutex
	live map[string]map[chan string]struct{} // device id -> its relays' close channels
}

// CloseDevice closes every open socket of a device, as when it is revoked.
func (h *Handler) CloseDevice(deviceID string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for kill := range h.live[deviceID] {
		select {
		case kill <- "device revoked":
		default:
		}
	}
}

func (h *Handler) register(deviceID string) (kill chan string, done func()) {
	kill = make(chan string, 1)
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.live == nil {
		h.live = map[string]map[chan string]struct{}{}
	}
	if h.live[deviceID] == nil {
		h.live[deviceID] = map[chan string]struct{}{}
	}
	h.live[deviceID][kill] = struct{}{}
	return kill, func() {
		h.mu.Lock()
		defer h.mu.Unlock()
		delete(h.live[deviceID], kill)
		if len(h.live[deviceID]) == 0 {
			delete(h.live, deviceID)
		}
	}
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
	policy.elsewhere = h.ApprovalOpen
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	appOut := newWriter(ctx, app)

	if !appOut.send(up.Ready) {
		return
	}
	upOut := newWriter(ctx, up.WS)

	kill, unregister := h.register(deviceID)
	defer unregister()
	go h.watch(ctx, deviceID, userauth.Expiry(r.Context()), kill)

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
	select {
	case err = <-errc:
	case why := <-kill:
		// Revoked, or the sign-in ran out: the app must come back with valid credentials.
		h.log().Info("closing app relay", "device", deviceID, "why", why)
		_ = app.Close(websocket.StatusPolicyViolation, why)
		_ = up.WS.Close(websocket.StatusNormalClosure, "")
		return
	}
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

// watch sends on kill when the device is no longer paired or the sign-in expires.
func (h *Handler) watch(ctx context.Context, deviceID string, expiry time.Time, kill chan string) {
	every := h.RecheckEvery
	if every <= 0 {
		every = 30 * time.Second
	}
	tick := time.NewTicker(every)
	defer tick.Stop()
	var expired <-chan time.Time
	if !expiry.IsZero() {
		t := time.NewTimer(time.Until(expiry))
		defer t.Stop()
		expired = t.C
	}
	send := func(why string) {
		select {
		case kill <- why:
		default:
		}
	}
	for {
		select {
		case <-ctx.Done():
			return
		case <-expired:
			send("sign-in expired")
			return
		case <-tick.C:
			if h.Paired != nil && !h.Paired(ctx, deviceID) && ctx.Err() == nil {
				send("device revoked")
				return
			}
		}
	}
}
