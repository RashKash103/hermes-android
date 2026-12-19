// Package api serves the bridge's app-facing HTTP API (contract/bridge-api.yaml).
package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/mainthread"
	"github.com/RashKash103/hermes-android/bridge/internal/push"
	"github.com/RashKash103/hermes-android/bridge/internal/store"
	"github.com/RashKash103/hermes-android/bridge/internal/userauth"
)

// Store is the subset of store.Store the API needs.
type Store interface {
	auth.DeviceStore
	RedeemPairingCode(ctx context.Context, code, name, deviceKey, approvalKey, authSubject string) (*store.Device, error)
	SetPush(ctx context.Context, id, transport, target string) error
	Ping(ctx context.Context) error
	UserDevices(ctx context.Context, subject string) ([]*store.Device, error)
	RevokeDevice(ctx context.Context, id string) error
	NewPairingCode(ctx context.Context, ttl time.Duration) (string, error)
	NewInvite(ctx context.Context, ttl time.Duration, subject string) (string, error)
	UserState(ctx context.Context, subject string) (int64, string, error)
	PutUserState(ctx context.Context, subject string, expected int64, body string) (int64, error)
	Audit(ctx context.Context, deviceID, requestID, action, detail string) error
}

// EndpointChecker validates UnifiedPush endpoints before they are stored.
type EndpointChecker interface {
	CheckEndpoint(endpoint string) error
}

// GatewayStatus reports whether the gateway is reachable, for /healthz.
type GatewayStatus func(ctx context.Context) error

// Server holds the API's dependencies.
type Server struct {
	// UserAuth is the sign-in every request but /healthz and GET /v1/auth must carry, on top of
	// the device signature. Nil means none.
	UserAuth  userauth.Checker
	Store     Store
	Verifier  *auth.Verifier
	WebSocket http.Handler
	// Sockets, if set, closes a revoked device's open sockets (the proxy.Handler).
	Sockets     interface{ CloseDevice(deviceID string) }
	UnifiedPush EndpointChecker
	FCMEnabled  bool
	Gateway     GatewayStatus
	Foreground  *Foreground
	Log         *slog.Logger
	// PairLimiter throttles pairing attempts. Default: 5 per minute.
	PairLimiter *RateLimiter
	// Main finds the Matrix DM's session. Nil disables GET /v1/main.
	Main MainResolver
	// Invite builds the pairing link for a code (config.PairingURI). Nil disables POST
	// /v1/pairing-codes: the bridge has no public URL to put in it.
	Invite func(code string) string
	// Approvals answers approvals for POST /v1/requests/{id}/respond. Nil: 503.
	Approvals ApprovalResponder
	// Inbox lists the prompts open across every thread, for GET /v1/inbox. Nil: always empty.
	Inbox Inbox
	// Describer reads one prompt's payload, for GET /v1/requests/{id}.
	Describer PromptDescriber
	// PairingTTL is how long a code made by POST /v1/pairing-codes lasts. Default: 10 minutes.
	PairingTTL time.Duration
	// Threads serves /v1/sessions/{id}/summary, /messages and /interrupt. Nil: 503.
	Threads ThreadClient
	// Memory serves /v1/memory/pending: the memory writes Hermes staged for review. Nil: none.
	Memory MemoryWrites
	// Artifacts is the hermes-android plugin's artifact folder, for GET /v1/artifacts/{id}. Empty: 503.
	Artifacts string
}

// MainResolver is mainthread.Resolver.
type MainResolver interface {
	Resolve(ctx context.Context) (*mainthread.Main, error)
}

// Handler builds the router.
func (s *Server) Handler() http.Handler {
	if s.PairLimiter == nil {
		s.PairLimiter = NewRateLimiter(5, time.Minute)
	}
	if s.Foreground == nil {
		s.Foreground = NewForeground()
	}
	if s.UserAuth == nil {
		s.UserAuth = userauth.None{}
	}
	mux := http.NewServeMux()
	mux.HandleFunc("POST /v1/pair", s.pair)
	authed := s.Verifier.Middleware
	mux.Handle("PUT /v1/devices/{id}/push", authed(http.HandlerFunc(s.setPush)))
	mux.Handle("PUT /v1/devices/self/foreground", authed(http.HandlerFunc(s.setForeground)))
	if s.WebSocket != nil {
		mux.Handle("GET /v1/ws", authed(s.WebSocket))
	}
	mux.Handle("GET /v1/main", authed(http.HandlerFunc(s.main)))
	mux.Handle("GET /v1/devices", authed(http.HandlerFunc(s.devices)))
	mux.Handle("DELETE /v1/devices/{id}", authed(http.HandlerFunc(s.revoke)))
	mux.Handle("POST /v1/pairing-codes", authed(http.HandlerFunc(s.newPairingCode)))
	mux.Handle("GET /v1/state", authed(http.HandlerFunc(s.state)))
	mux.Handle("GET /v1/inbox", authed(http.HandlerFunc(s.inboxList)))
	mux.Handle("GET /v1/requests/{id}", authed(http.HandlerFunc(s.request)))
	mux.Handle("POST /v1/requests/{id}/respond", authed(http.HandlerFunc(s.respond)))
	mux.Handle("POST /v1/requests/{id}/answer", authed(http.HandlerFunc(s.answer)))
	mux.Handle("POST /v1/requests/{id}/value", authed(http.HandlerFunc(s.provide)))
	mux.Handle("PUT /v1/state", authed(http.HandlerFunc(s.putState)))
	mux.Handle("GET /v1/memory/pending", authed(http.HandlerFunc(s.memoryPending)))
	mux.Handle("POST /v1/memory/pending/{id}/approve", authed(http.HandlerFunc(s.memoryApprove)))
	mux.Handle("POST /v1/memory/pending/{id}/reject", authed(http.HandlerFunc(s.memoryReject)))
	mux.Handle("GET /v1/sessions/recent", authed(http.HandlerFunc(s.threadsRecent)))
	mux.Handle("GET /v1/artifacts/{id}", authed(http.HandlerFunc(s.artifact)))
	mux.Handle("GET /v1/sessions/{id}/summary", authed(http.HandlerFunc(s.threadSummary)))
	mux.Handle("POST /v1/sessions/{id}/messages", authed(http.HandlerFunc(s.threadSend)))
	mux.Handle("POST /v1/sessions/{id}/interrupt", authed(http.HandlerFunc(s.threadInterrupt)))
	mux.Handle("POST /v1/sessions/{id}/rollback", authed(http.HandlerFunc(s.threadRestore)))

	// Only these two answer without a sign-in.
	public := http.NewServeMux()
	public.HandleFunc("GET /healthz", s.healthz)
	public.HandleFunc("GET /v1/auth", s.authMethod)
	public.Handle("/", userauth.Middleware(s.UserAuth, mux))
	return public
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, status int, code, message string) {
	body := map[string]string{"error": code}
	if message != "" {
		body["message"] = message
	}
	writeJSON(w, status, body)
}

func (s *Server) log() *slog.Logger {
	if s.Log != nil {
		return s.Log
	}
	return slog.Default()
}

func (s *Server) healthz(w http.ResponseWriter, r *http.Request) {
	status, gw := "ok", "connected"
	if err := s.Store.Ping(r.Context()); err != nil {
		status = "degraded"
	}
	if s.Gateway != nil {
		ctx, cancel := context.WithTimeout(r.Context(), 3*time.Second)
		defer cancel()
		if err := s.Gateway(ctx); err != nil {
			status, gw = "degraded", "disconnected"
		}
	}
	code := http.StatusOK
	if status != "ok" {
		code = http.StatusServiceUnavailable
	}
	writeJSON(w, code, map[string]string{"status": status, "gateway": gw})
}

// decodeStrict reads a JSON object, rejecting unknown fields and trailing data.
func decodeStrict(r io.Reader, v any) error {
	dec := json.NewDecoder(io.LimitReader(r, 64<<10))
	dec.DisallowUnknownFields()
	if err := dec.Decode(v); err != nil {
		return err
	}
	if dec.More() {
		return errors.New("trailing data")
	}
	return nil
}

func (s *Server) pair(w http.ResponseWriter, r *http.Request) {
	if !s.PairLimiter.Allow() {
		writeError(w, http.StatusTooManyRequests, "rate_limited", "too many pairing attempts; wait a minute")
		return
	}
	var req struct {
		Code        string `json:"code"`
		Name        string `json:"name"`
		DeviceKey   string `json:"device_key"`
		ApprovalKey string `json:"approval_key"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	req.Name = strings.TrimSpace(req.Name)
	if req.Code == "" || req.Name == "" || len(req.Name) > 64 {
		writeError(w, http.StatusBadRequest, "invalid_request", "code and a name of at most 64 characters are required")
		return
	}
	for _, k := range []string{req.DeviceKey, req.ApprovalKey} {
		if _, err := auth.ParsePublicKey(k); err != nil {
			writeError(w, http.StatusBadRequest, "invalid_key", err.Error())
			return
		}
	}
	if req.DeviceKey == req.ApprovalKey {
		writeError(w, http.StatusBadRequest, "invalid_key", "device_key and approval_key must differ")
		return
	}
	subject := userauth.Subject(r.Context())
	dev, err := s.Store.RedeemPairingCode(r.Context(), req.Code, req.Name, req.DeviceKey, req.ApprovalKey, subject)
	if errors.Is(err, store.ErrConflict) {
		writeError(w, http.StatusForbidden, "invalid_code", "pairing code is unknown, expired or already used")
		return
	}
	if err != nil {
		s.log().Error("pair", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	s.log().Info("device paired", "device", dev.ID, "name", dev.Name, "user", subject)
	writeJSON(w, http.StatusCreated, map[string]string{"device_id": dev.ID})
}

func (s *Server) setPush(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	if r.PathValue("id") != id.Device.ID {
		writeError(w, http.StatusForbidden, "forbidden", "a device may only set its own push transport")
		return
	}
	var req struct {
		Transport string `json:"transport"`
		Token     string `json:"token,omitempty"`
		Endpoint  string `json:"endpoint,omitempty"`
		P256DH    string `json:"p256dh,omitempty"`
		Auth      string `json:"auth,omitempty"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	var target string
	switch req.Transport {
	case "fcm":
		if !s.FCMEnabled {
			writeError(w, http.StatusBadRequest, "transport_unavailable", "this bridge has no FCM credentials")
			return
		}
		if req.Token == "" || len(req.Token) > 4096 || req.Endpoint != "" || req.P256DH != "" || req.Auth != "" {
			writeError(w, http.StatusBadRequest, "invalid_request", "fcm needs token only")
			return
		}
		target = req.Token
	case "unifiedpush":
		if s.UnifiedPush == nil {
			writeError(w, http.StatusBadRequest, "transport_unavailable", "UnifiedPush is not enabled on this bridge")
			return
		}
		if req.Endpoint == "" || len(req.Endpoint) > 2048 || req.Token != "" {
			writeError(w, http.StatusBadRequest, "invalid_request", "unifiedpush needs endpoint only")
			return
		}
		if err := s.UnifiedPush.CheckEndpoint(req.Endpoint); err != nil {
			writeError(w, http.StatusBadRequest, "invalid_endpoint", err.Error())
			return
		}
		keys := push.WebPushKeys{P256DH: req.P256DH, Auth: req.Auth}
		if (keys.P256DH == "") != (keys.Auth == "") {
			writeError(w, http.StatusBadRequest, "invalid_request", "p256dh and auth go together")
			return
		}
		if keys.P256DH != "" {
			if err := keys.Validate(); err != nil {
				writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
				return
			}
		}
		target = push.UnifiedPushTarget{Endpoint: req.Endpoint, WebPushKeys: keys}.Encode()
	case "none":
		if req.Token != "" || req.Endpoint != "" || req.P256DH != "" || req.Auth != "" {
			writeError(w, http.StatusBadRequest, "invalid_request", "none takes no target")
			return
		}
	default:
		writeError(w, http.StatusBadRequest, "invalid_request", "transport must be fcm, unifiedpush or none")
		return
	}
	if err := s.Store.SetPush(r.Context(), id.Device.ID, req.Transport, target); err != nil {
		s.log().Error("set push", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) setForeground(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	var req struct {
		SessionID *string `json:"session_id"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	session := ""
	if req.SessionID != nil {
		session = *req.SessionID
	}
	s.Foreground.Set(id.Device.ID, session)
	w.WriteHeader(http.StatusNoContent)
}

// Foreground tracks which session each device shows, so the bridge does not
// push for a conversation the operator is looking at.
type Foreground struct {
	mu   sync.Mutex
	now  func() time.Time
	ttl  time.Duration
	byID map[string]foregroundEntry
}

type foregroundEntry struct {
	session string
	expires time.Time
}

// NewForeground returns a tracker whose entries expire after 90 s.
func NewForeground() *Foreground {
	return &Foreground{now: time.Now, ttl: 90 * time.Second, byID: map[string]foregroundEntry{}}
}

// Set records the device's foreground session; "" clears it.
func (f *Foreground) Set(deviceID, session string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if session == "" {
		delete(f.byID, deviceID)
		return
	}
	f.byID[deviceID] = foregroundEntry{session: session, expires: f.now().Add(f.ttl)}
}

// Showing reports whether the device has the session in the foreground.
func (f *Foreground) Showing(deviceID, session string) bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	e, ok := f.byID[deviceID]
	return ok && session != "" && e.session == session && f.now().Before(e.expires)
}

// RateLimiter is a simple fixed-window limiter.
type RateLimiter struct {
	mu     sync.Mutex
	limit  int
	window time.Duration
	start  time.Time
	count  int
	now    func() time.Time
}

// NewRateLimiter allows limit events per window.
func NewRateLimiter(limit int, window time.Duration) *RateLimiter {
	return &RateLimiter{limit: limit, window: window, now: time.Now}
}

// Allow reports whether another event fits in the current window.
func (l *RateLimiter) Allow() bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	if now.Sub(l.start) >= l.window {
		l.start, l.count = now, 0
	}
	if l.count >= l.limit {
		return false
	}
	l.count++
	return true
}

func (s *Server) main(w http.ResponseWriter, r *http.Request) {
	if s.Main == nil {
		writeError(w, http.StatusNotFound, "no_main", "this bridge does not resolve a Main thread")
		return
	}
	m, err := s.Main.Resolve(r.Context())
	var ambiguous *mainthread.AmbiguousError
	switch {
	case err == nil:
		writeJSON(w, http.StatusOK, m)
	case errors.Is(err, mainthread.ErrNotFound):
		writeError(w, http.StatusNotFound, "no_main", "no Matrix DM has a Hermes session yet")
	case errors.As(err, &ambiguous):
		s.log().Warn("main thread ambiguous", "keys", ambiguous.Keys)
		writeError(w, http.StatusConflict, "main_ambiguous", ambiguous.Error())
	default:
		s.log().Error("main thread", "err", err)
		writeError(w, http.StatusServiceUnavailable, "main_unavailable", "")
	}
}

// authMethod tells the app which sign-in the bridge wants. Behind an edge proxy that does forward
// auth this is not reachable before signing in; the pairing code carries the same description.
func (s *Server) authMethod(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, s.UserAuth.Method())
}
