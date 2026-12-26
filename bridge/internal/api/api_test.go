package api_test

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/api"
	"github.com/RashKash103/hermes-android/bridge/internal/approvals"
	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/fakegateway"
	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/hermesadmin"
	"github.com/RashKash103/hermes-android/bridge/internal/inbox"
	"github.com/RashKash103/hermes-android/bridge/internal/installer"
	"github.com/RashKash103/hermes-android/bridge/internal/mainthread"
	"github.com/RashKash103/hermes-android/bridge/internal/memwrites"
	"github.com/RashKash103/hermes-android/bridge/internal/phoneasks"
	"github.com/RashKash103/hermes-android/bridge/internal/proxy"
	"github.com/RashKash103/hermes-android/bridge/internal/push"
	"github.com/RashKash103/hermes-android/bridge/internal/store"
	"github.com/RashKash103/hermes-android/bridge/internal/threads"
	"github.com/RashKash103/hermes-android/bridge/internal/userauth"
)

type env struct {
	t      *testing.T
	store  *store.Store
	fake   *fakegateway.Server
	server *httptest.Server
	api    *api.Server
	pushes chan push.Payload // what the inbox would push, to any phone
}

type recorder chan push.Payload

func (r recorder) Notify(_ context.Context, p push.Payload) error {
	select {
	case r <- p:
	default:
	}
	return nil
}

func newEnv(t *testing.T) *env {
	t.Helper()
	ctx := context.Background()
	dir, err := os.MkdirTemp("", "api")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.RemoveAll(dir) })
	fake, err := fakegateway.Start(fakegateway.Options{Dir: dir, DeltaDelay: time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = fake.Close() })
	st, err := store.Open(ctx, ":memory:")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	dialer := &gateway.Dialer{Control: &gateway.Control{SocketPath: fake.SocketPath()}}
	pushes := make(chan push.Payload, 64)
	watcher := &inbox.Watcher{Dialer: dialer, Log: slog.New(slog.NewTextHandler(io.Discard, nil)), Retry: 20 * time.Millisecond, Push: recorder(pushes)}
	wctx, stop := context.WithCancel(ctx)
	t.Cleanup(stop)
	go watcher.Run(wctx)
	sockets := &proxy.Handler{Dialer: dialer, RecheckEvery: 50 * time.Millisecond,
		Paired: func(ctx context.Context, id string) bool {
			_, err := st.Device(ctx, id)
			return !errors.Is(err, store.ErrNotFound)
		}}
	a := &api.Server{
		Inbox:       watcher,
		Describer:   &inbox.Describer{Dialer: dialer},
		Approvals:   &approvals.Responder{Dialer: dialer},
		Threads:     &threads.Client{Dialer: dialer},
		Memory:      &memwrites.Store{Home: dir, Dialer: dialer},
		PhoneAsks:   &phoneasks.Store{Dialer: dialer},
		Hermes:      &hermesadmin.Client{Dialer: dialer},
		Installer:   &installer.Hermes{Dialer: dialer},
		Store:       st,
		Verifier:    &auth.Verifier{Store: st},
		WebSocket:   sockets,
		Sockets:     sockets,
		UnifiedPush: &push.UnifiedPush{AllowedHosts: []string{"ntfy.example"}},
		Gateway: func(ctx context.Context) error {
			_, err := dialer.Control.Identify(ctx)
			return err
		},
	}
	srv := httptest.NewServer(a.Handler())
	t.Cleanup(srv.Close)
	return &env{t: t, store: st, fake: fake, server: srv, api: a, pushes: pushes}
}

type device struct {
	bearer  string
	id      string
	devKey  *ecdsa.PrivateKey
	apprKey *ecdsa.PrivateKey
	env     *env
}

func newKey(t *testing.T) (*ecdsa.PrivateKey, string) {
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	enc, _ := auth.EncodePublicKey(&k.PublicKey)
	return k, enc
}

func (e *env) pair(name string) *device { return e.pairAs(name, "") }

// pairAs pairs with bearer as the sign-in credential.
func (e *env) pairAs(name, bearer string) *device {
	e.t.Helper()
	code, err := e.store.NewPairingCode(context.Background(), time.Minute)
	if err != nil {
		e.t.Fatal(err)
	}
	dk, dkEnc := newKey(e.t)
	ak, akEnc := newKey(e.t)
	body, _ := json.Marshal(map[string]string{"code": code, "name": name, "device_key": dkEnc, "approval_key": akEnc})
	req, _ := http.NewRequest("POST", e.server.URL+"/v1/pair", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	if bearer != "" {
		req.Header.Set("Authorization", "Bearer "+bearer)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusCreated {
		b, _ := io.ReadAll(resp.Body)
		e.t.Fatalf("pair: %d %s", resp.StatusCode, b)
	}
	var out struct {
		DeviceID string `json:"device_id"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&out)
	return &device{id: out.DeviceID, devKey: dk, apprKey: ak, env: e, bearer: bearer}
}

func (d *device) do(method, path string, body any) (*http.Response, []byte) {
	d.env.t.Helper()
	var raw []byte
	if body != nil {
		raw, _ = json.Marshal(body)
	}
	hdr, _ := auth.Signer{DeviceID: d.id, Private: d.devKey}.Sign(method, path, raw)
	req, _ := http.NewRequest(method, d.env.server.URL+path, bytes.NewReader(raw))
	req.Header = hdr
	if d.bearer != "" {
		req.Header.Set("Authorization", "Bearer "+d.bearer)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		d.env.t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp, b
}

// doApproval sends a request signed with the approval key, as the app does after a biometric check.
func (d *device) doApproval(method, path string, body any) (*http.Response, []byte) {
	d.env.t.Helper()
	raw, _ := json.Marshal(body)
	hdr, _ := auth.Signer{DeviceID: d.id, Key: auth.KeyApproval, Private: d.apprKey}.Sign(method, path, raw)
	req, _ := http.NewRequest(method, d.env.server.URL+path, bytes.NewReader(raw))
	req.Header = hdr
	if d.bearer != "" {
		req.Header.Set("Authorization", "Bearer "+d.bearer)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		d.env.t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp, b
}

func (d *device) dialWS(ctx context.Context) (*websocket.Conn, *http.Response, error) {
	hdr, _ := auth.Signer{DeviceID: d.id, Private: d.devKey}.Sign("GET", "/v1/ws", nil)
	return websocket.Dial(ctx, "ws"+strings.TrimPrefix(d.env.server.URL, "http")+"/v1/ws", &websocket.DialOptions{
		HTTPHeader: hdr, Subprotocols: []string{"hermes-gateway-v1"},
	})
}

// rpc is a tiny JSON-RPC client over the proxied socket, for tests.
type rpc struct {
	t      *testing.T
	ws     *websocket.Conn
	nextID int
	events []map[string]any
	// requests are the gateway's own requests (sudo, secret) seen while waiting for something
	// else: one can arrive before the response to the call that caused it.
	requests []map[string]any
}

func (c *rpc) read(ctx context.Context) map[string]any {
	c.t.Helper()
	_, raw, err := c.ws.Read(ctx)
	if err != nil {
		c.t.Fatalf("read: %v", err)
	}
	var m map[string]any
	if err := json.Unmarshal(raw, &m); err != nil {
		c.t.Fatal(err)
	}
	return m
}

// call sends a request and returns its response, collecting events seen meanwhile.
func (c *rpc) call(ctx context.Context, method string, params any) map[string]any {
	c.t.Helper()
	c.nextID++
	id := c.nextID
	raw, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": id, "method": method, "params": params})
	if err := c.ws.Write(ctx, websocket.MessageText, raw); err != nil {
		c.t.Fatal(err)
	}
	for {
		m := c.read(ctx)
		if m["method"] == "event" {
			c.events = append(c.events, m["params"].(map[string]any))
			continue
		}
		if _, isRequest := m["method"].(string); isRequest {
			c.requests = append(c.requests, m)
			continue
		}
		if v, ok := m["id"].(float64); ok && int(v) == id {
			return m
		}
	}
}

// waitRequest returns the id of the gateway's next request with the given method.
func (c *rpc) waitRequest(ctx context.Context, method string) string {
	c.t.Helper()
	for i, m := range c.requests {
		if m["method"] == method {
			c.requests = append(c.requests[:i:i], c.requests[i+1:]...)
			return m["id"].(string)
		}
	}
	for {
		m := c.read(ctx)
		switch m["method"] {
		case method:
			return m["id"].(string)
		case "event":
			c.events = append(c.events, m["params"].(map[string]any))
		}
	}
}

// waitEvent reads until an event of the given type arrives.
func (c *rpc) waitEvent(ctx context.Context, typ string) map[string]any {
	c.t.Helper()
	for i, e := range c.events {
		if e["type"] == typ {
			c.events = append(c.events[:i:i], c.events[i+1:]...)
			return e
		}
	}
	for {
		m := c.read(ctx)
		if m["method"] != "event" {
			continue
		}
		e := m["params"].(map[string]any)
		if e["type"] == typ {
			return e
		}
		c.events = append(c.events, e)
	}
}

func TestPairValidation(t *testing.T) {
	e := newEnv(t)
	e.api.PairLimiter = api.NewKeyedLimiter(100, 100, time.Minute)
	_, k1 := newKey(t)
	_, k2 := newKey(t)
	code, _ := e.store.NewPairingCode(context.Background(), time.Minute)
	cases := []struct {
		name   string
		body   string
		status int
	}{
		{"unknown field", fmt.Sprintf(`{"code":%q,"name":"p","device_key":%q,"approval_key":%q,"admin":true}`, code, k1, k2), 400},
		{"bad key", fmt.Sprintf(`{"code":%q,"name":"p","device_key":"AAAA","approval_key":%q}`, code, k2), 400},
		{"same keys", fmt.Sprintf(`{"code":%q,"name":"p","device_key":%q,"approval_key":%q}`, code, k1, k1), 400},
		{"no name", fmt.Sprintf(`{"code":%q,"name":" ","device_key":%q,"approval_key":%q}`, code, k1, k2), 400},
		{"wrong code", fmt.Sprintf(`{"code":"AAAAA-AAAAA","name":"p","device_key":%q,"approval_key":%q}`, k1, k2), 403},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			resp, err := http.Post(e.server.URL+"/v1/pair", "application/json", strings.NewReader(c.body))
			if err != nil {
				t.Fatal(err)
			}
			resp.Body.Close()
			if resp.StatusCode != c.status {
				t.Fatalf("status %d, want %d", resp.StatusCode, c.status)
			}
		})
	}
	// The valid code survived the failed attempts and still works once.
	d := e.pair("phone")
	if d.id == "" {
		t.Fatal("no device id")
	}
}

func TestPairRateLimited(t *testing.T) {
	e := newEnv(t)
	got429 := false
	for range 7 {
		resp, _ := http.Post(e.server.URL+"/v1/pair", "application/json", strings.NewReader(`{}`))
		resp.Body.Close()
		got429 = got429 || resp.StatusCode == http.StatusTooManyRequests
	}
	if !got429 {
		t.Fatal("no rate limiting")
	}
}

func TestSetPush(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	other := e.pair("tablet")
	path := "/v1/devices/" + d.id + "/push"
	cases := []struct {
		name   string
		path   string
		body   any
		status int
	}{
		{"unifiedpush ok", path, map[string]string{"transport": "unifiedpush", "endpoint": "https://ntfy.example/upX?up=1"}, 204},
		{"unifiedpush other host", path, map[string]string{"transport": "unifiedpush", "endpoint": "https://evil.example/x"}, 400},
		{"fcm without credentials", path, map[string]string{"transport": "fcm", "token": "t"}, 400},
		{"unknown transport", path, map[string]string{"transport": "pigeon"}, 400},
		{"none with target", path, map[string]string{"transport": "none", "token": "x"}, 400},
		{"other device", "/v1/devices/" + other.id + "/push", map[string]string{"transport": "none"}, 403},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			resp, body := d.do("PUT", c.path, c.body)
			if resp.StatusCode != c.status {
				t.Fatalf("status %d (%s), want %d", resp.StatusCode, body, c.status)
			}
		})
	}
	dev, _ := e.store.Device(context.Background(), d.id)
	if dev.PushTransport != "unifiedpush" || dev.PushTarget != "https://ntfy.example/upX?up=1" {
		t.Fatalf("stored %s %s", dev.PushTransport, dev.PushTarget)
	}
	// With the app's WebPush keys, pushes are encrypted for it.
	uaPub := "BACo22rqnNIAFrY6CUph334K-EuSyR0AGEOVDIzsKfmRmJZzW_TzsaMyLq6RrMLfbXE2QgOKNQRqZERn3VpUARU"
	for _, bad := range []map[string]string{
		{"transport": "unifiedpush", "endpoint": "https://ntfy.example/upX", "p256dh": uaPub},
		{"transport": "unifiedpush", "endpoint": "https://ntfy.example/upX", "p256dh": "BAd", "auth": "QkJCQkJCQkJCQkJCQkJCQg"},
	} {
		if resp, body := d.do("PUT", path, bad); resp.StatusCode != 400 {
			t.Fatalf("%v: %d %s", bad, resp.StatusCode, body)
		}
	}
	if resp, body := d.do("PUT", path, map[string]string{
		"transport": "unifiedpush", "endpoint": "https://ntfy.example/upX", "p256dh": uaPub, "auth": "QkJCQkJCQkJCQkJCQkJCQg",
	}); resp.StatusCode != 204 {
		t.Fatalf("keys: %d %s", resp.StatusCode, body)
	}
	dev, _ = e.store.Device(context.Background(), d.id)
	if target, err := push.ParseUnifiedPushTarget(dev.PushTarget); err != nil || target.Endpoint != "https://ntfy.example/upX" || target.P256DH != uaPub {
		t.Fatalf("stored %q", dev.PushTarget)
	}
	resp, _ := d.do("PUT", path, map[string]string{"transport": "none"})
	if resp.StatusCode != 204 {
		t.Fatal(resp.StatusCode)
	}
	dev, _ = e.store.Device(context.Background(), d.id)
	if dev.PushTransport != "none" {
		t.Fatal("none did not clear transport")
	}
}

func TestForeground(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	if resp, _ := d.do("PUT", "/v1/devices/self/foreground", map[string]string{"session_id": "s1"}); resp.StatusCode != 204 {
		t.Fatal(resp.StatusCode)
	}
	if !e.api.Foreground.Showing(d.id, "s1") || e.api.Foreground.Showing(d.id, "s2") {
		t.Fatal("foreground not recorded")
	}
	if resp, _ := d.do("PUT", "/v1/devices/self/foreground", map[string]any{"session_id": nil}); resp.StatusCode != 204 {
		t.Fatal(resp.StatusCode)
	}
	if e.api.Foreground.Showing(d.id, "s1") {
		t.Fatal("foreground not cleared")
	}
}

func TestHealthz(t *testing.T) {
	e := newEnv(t)
	resp, err := http.Get(e.server.URL + "/healthz")
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 || !strings.Contains(string(b), `"gateway":"connected"`) {
		t.Fatalf("%d %s", resp.StatusCode, b)
	}
	_ = e.fake.Close()
	// Answered from the last check for a few seconds.
	resp, _ = http.Get(e.server.URL + "/healthz")
	resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Fatalf("cached: %d", resp.StatusCode)
	}
	e.api.HealthCache = -1
	resp, _ = http.Get(e.server.URL + "/healthz")
	resp.Body.Close()
	if resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("with gateway down: %d", resp.StatusCode)
	}
}

func TestUntilTheGatewayIsReachedOnlyHealthzAnswers(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	var ready atomic.Bool
	e.api.Ready = func() error {
		if ready.Load() {
			return nil
		}
		return errors.New("authenticated runtime bootstrap unavailable")
	}
	e.api.HealthCache = -1

	resp, err := http.Get(e.server.URL + "/healthz")
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != http.StatusServiceUnavailable || !strings.Contains(string(b), `"gateway":"unavailable"`) {
		t.Fatalf("healthz before ready: %d %s", resp.StatusCode, b)
	}
	resp, b = d.do("GET", "/v1/state", nil)
	if resp.StatusCode != http.StatusServiceUnavailable || !strings.Contains(string(b), "gateway_unavailable") {
		t.Fatalf("state before ready: %d %s", resp.StatusCode, b)
	}

	ready.Store(true)
	resp, b = d.do("GET", "/v1/state", nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("state once ready: %d %s", resp.StatusCode, b)
	}
}

func TestWebSocketRequiresSignature(t *testing.T) {
	e := newEnv(t)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_, resp, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(e.server.URL, "http")+"/v1/ws", &websocket.DialOptions{
		Subprotocols: []string{"hermes-gateway-v1"},
	})
	if err == nil || resp == nil || resp.StatusCode != 401 {
		t.Fatalf("unsigned dial: %v %v", err, resp)
	}
}

func TestWebSocketGatewayDown(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	_ = e.fake.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_, resp, err := d.dialWS(ctx)
	if err == nil || resp == nil || resp.StatusCode != http.StatusBadGateway {
		t.Fatalf("got %v %v", err, resp)
	}
}

// The M1 journey: a prompt sent through the bridge streams back with tool activity.
func TestProxiedTurnStreamsWithTools(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	ready := c.read(ctx)
	if ready["params"].(map[string]any)["type"] != "gateway.ready" {
		t.Fatalf("first frame %v", ready)
	}
	hello := c.call(ctx, "client.hello", map[string]any{"capabilities": map[string]any{"server_requests": true,
		"client": map[string]any{"name": "hermes-android", "kind": "mobile"}}})
	if hello["error"] != nil {
		t.Fatalf("hello: %v", hello)
	}
	created := c.call(ctx, "session.create", map[string]any{"source": "gui"})
	sid := created["result"].(map[string]any)["session_id"].(string)
	submit := c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "list files /tool", "submission_id": "app-1"})
	if submit["result"].(map[string]any)["status"] != "queued" {
		t.Fatalf("submit: %v", submit)
	}
	start := c.waitEvent(ctx, "tool.start")
	if start["payload"].(map[string]any)["tool_name"] != "terminal" {
		t.Fatalf("tool.start %v", start)
	}
	c.waitEvent(ctx, "tool.complete")
	done := c.waitEvent(ctx, "message.complete")
	if p := done["payload"].(map[string]any); p["status"] != "complete" || !strings.Contains(p["text"].(string), "You said: list files") {
		t.Fatalf("complete %v", done)
	}

	// History comes back as Hermes' display projection: the tool row without its output, the
	// reasoning on its assistant row, the empty tool-call row kept only for that reasoning.
	submit = c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "again /think /tool", "submission_id": "app-2"})
	if submit["error"] != nil {
		t.Fatalf("submit: %v", submit)
	}
	c.waitEvent(ctx, "message.complete")
	resumed := c.call(ctx, "session.resume", map[string]any{"session_id": sid, "display_projection": true})
	rows := resumed["result"].(map[string]any)["display_messages"].([]any)
	var kinds []string
	for _, r := range rows {
		row := r.(map[string]any)
		kind := row["role"].(string)
		if row["reasoning"] != nil {
			kind += "+reasoning"
		}
		if kind == "tool" && (row["name"] != "terminal" || row["context"] != "ls -la" || row["content"] != nil) {
			t.Fatalf("tool row %v", row)
		}
		kinds = append(kinds, kind)
	}
	want := "user tool assistant user assistant+reasoning tool assistant"
	if got := strings.Join(kinds, " "); got != want {
		t.Fatalf("display rows %q, want %q", got, want)
	}
}

func TestApprovalRespondBlockedOnSocket(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	created := c.call(ctx, "session.create", map[string]any{"source": "gui"})
	sid := created["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "clean /approve", "submission_id": "a"})
	req := c.waitEvent(ctx, "approval.request")
	p := req["payload"].(map[string]any)
	resp := c.call(ctx, "approval.respond", map[string]any{"session_id": sid, "execution_generation": p["execution_generation"],
		"prompt_id": p["prompt_id"], "choice": "once"})
	errObj, _ := resp["error"].(map[string]any)
	if errObj == nil || errObj["message"] != "approval_requires_signature" {
		t.Fatalf("approval.respond was not refused: %v", resp)
	}
	for _, f := range e.fake.Received() {
		if strings.Contains(string(f), "approval.respond") {
			t.Fatal("approval.respond reached the gateway")
		}
	}
	// Clarify answers are not blocked.
	c.call(ctx, "session.interrupt", map[string]any{"session_id": sid, "execution_generation": p["execution_generation"]})
	c.waitEvent(ctx, "message.complete")
}

func TestGatewayRestartClosesAppSocket(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	if _, _, err := ws.Read(ctx); err != nil {
		t.Fatal(err)
	}
	e.fake.Restart()
	_, _, err = ws.Read(ctx)
	if websocket.CloseStatus(err) != websocket.StatusTryAgainLater {
		t.Fatalf("got %v, want close 1013", err)
	}
	// A fresh dial works with a fresh ticket.
	ws2, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	ws2.CloseNow()
}

func TestRateLimiterWindow(t *testing.T) {
	l := api.NewRateLimiter(2, time.Minute)
	got := []bool{l.Allow(), l.Allow(), l.Allow()}
	if !got[0] || !got[1] || got[2] {
		t.Fatalf("limiter allowed %v", got)
	}
}

type fakeMain struct {
	m   *mainthread.Main
	err error
}

func (f fakeMain) Resolve(context.Context) (*mainthread.Main, error) { return f.m, f.err }

func TestMainThread(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	if resp, _ := d.do("GET", "/v1/main", nil); resp.StatusCode != http.StatusNotFound {
		t.Fatalf("without resolver: %d", resp.StatusCode)
	}
	e.api.Main = fakeMain{m: &mainthread.Main{SessionKey: "agent:main:matrix:dm:!a:b", SessionID: "s2", PreviousSessionIDs: []string{"s1"}}}
	resp, b := d.do("GET", "/v1/main", nil)
	if resp.StatusCode != 200 || !strings.Contains(string(b), `"session_id":"s2"`) || !strings.Contains(string(b), `"previous_session_ids":["s1"]`) {
		t.Fatalf("%d %s", resp.StatusCode, b)
	}
	e.api.Main = fakeMain{err: &mainthread.AmbiguousError{Keys: []string{"a", "b"}}}
	if resp, _ := d.do("GET", "/v1/main", nil); resp.StatusCode != http.StatusConflict {
		t.Fatalf("ambiguous: %d", resp.StatusCode)
	}
	e.api.Main = fakeMain{err: mainthread.ErrUnavailable}
	if resp, _ := d.do("GET", "/v1/main", nil); resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("unavailable: %d", resp.StatusCode)
	}
	// Unsigned requests are refused.
	r, err := http.Get(e.server.URL + "/v1/main")
	if err != nil {
		t.Fatal(err)
	}
	r.Body.Close()
	if r.StatusCode != http.StatusUnauthorized {
		t.Fatalf("unsigned: %d", r.StatusCode)
	}
}

// userChecker accepts "Bearer user-<name>" and names that user.
type userChecker struct{}

func (userChecker) Method() userauth.Method { return userauth.Method{Type: "token"} }
func (userChecker) Check(r *http.Request) (string, error) {
	h := r.Header.Get("Authorization")
	if !strings.HasPrefix(h, "Bearer user-") {
		return "", userauth.ErrMissing
	}
	return strings.TrimPrefix(h, "Bearer "), nil
}

func TestSignIn(t *testing.T) {
	e := newEnv(t)
	e.api.UserAuth = userChecker{}
	srv := httptest.NewServer(e.api.Handler())
	t.Cleanup(srv.Close)
	e.server = srv

	// Public: health and the method description.
	for _, path := range []string{"/healthz", "/v1/auth"} {
		r, err := http.Get(srv.URL + path)
		if err != nil {
			t.Fatal(err)
		}
		b, _ := io.ReadAll(r.Body)
		r.Body.Close()
		if r.StatusCode != 200 {
			t.Fatalf("%s: %d", path, r.StatusCode)
		}
		if path == "/v1/auth" && !strings.Contains(string(b), `"type":"token"`) {
			t.Fatalf("auth: %s", b)
		}
	}
	// Pairing without a sign-in is refused before the code is looked at.
	code, _ := e.store.NewPairingCode(context.Background(), time.Minute)
	r, _ := http.Post(srv.URL+"/v1/pair", "application/json", strings.NewReader(`{"code":"`+code+`"}`))
	r.Body.Close()
	if r.StatusCode != 401 || r.Header.Get("WWW-Authenticate") != "Bearer" {
		t.Fatalf("pair without sign-in: %d", r.StatusCode)
	}

	d := e.pairAs("phone", "user-rony")
	dev, err := e.store.Device(context.Background(), d.id)
	if err != nil || dev.AuthSubject != "user-rony" {
		t.Fatalf("subject not pinned: %+v %v", dev, err)
	}
	if resp, _ := d.do("PUT", "/v1/devices/self/foreground", map[string]any{"session_id": nil}); resp.StatusCode != 204 {
		t.Fatalf("signed and signed-in: %d", resp.StatusCode)
	}
	d.bearer = ""
	if resp, _ := d.do("PUT", "/v1/devices/self/foreground", map[string]any{"session_id": nil}); resp.StatusCode != 401 {
		t.Fatalf("signed but not signed in: %d", resp.StatusCode)
	}
	d.bearer = "user-eve"
	resp, b := d.do("PUT", "/v1/devices/self/foreground", map[string]any{"session_id": nil})
	if resp.StatusCode != 401 || !strings.Contains(string(b), "another user") {
		t.Fatalf("another user's sign-in: %d %s", resp.StatusCode, b)
	}
}

// The model picker's round trip: list, a guarded switch that needs a confirmation, the
// session.info that announces it, and a thinking level. The bridge refuses credential calls.
func TestModelPickThroughBridge(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	created := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)
	sid := created["session_id"].(string)
	if info := created["info"].(map[string]any); info["model"] != "fake-model" || info["provider"] != "fake" {
		t.Fatalf("info %v", info)
	}

	// The fake's two providers, and the endpoint written on Hermes' side (fakegateway/endpoints.go).
	opts := c.call(ctx, "model.options", map[string]any{"session_id": sid, "explicit_only": true})["result"].(map[string]any)
	if opts["model"] != "fake-model" || len(opts["providers"].([]any)) != 3 {
		t.Fatalf("options %v", opts)
	}

	mutate := func(op string, payload map[string]any) map[string]any {
		s := c.call(ctx, "session.resume", map[string]any{"session_id": sid})["result"].(map[string]any)
		return c.call(ctx, "session.mutate", map[string]any{
			"session_id": sid, "request_id": "r-" + op, "operation": op, "payload": payload,
			"expected_revision": s["revision"], "expected_generation": s["execution_generation"],
		})
	}
	first := mutate("model", map[string]any{"model": "fake-model-large", "provider": "fake"})["result"].(map[string]any)
	if first["status"] != "confirmation_required" || first["confirm"] == "" {
		t.Fatalf("guard %v", first)
	}
	applied := mutate("model", map[string]any{"model": "fake-model-large", "provider": "fake", "confirm": first["confirm"]})
	if r, _ := applied["result"].(map[string]any); r == nil || r["model"] != "fake-model-large" {
		t.Fatalf("switch %v", applied)
	}
	info := c.waitEvent(ctx, "session.info")["payload"].(map[string]any)
	if info["model"] != "fake-model-large" || info["revision"] == nil {
		t.Fatalf("session.info %v", info)
	}

	if r := mutate("reasoning", map[string]any{"effort": "high"}); r["error"] != nil {
		t.Fatalf("effort %v", r)
	}
	if info := c.waitEvent(ctx, "session.info")["payload"].(map[string]any); info["reasoning_effort"] != "high" {
		t.Fatalf("effort info %v", info)
	}

	for _, m := range []string{"model.save_key", "model.disconnect"} {
		if r := c.call(ctx, m, map[string]any{"slug": "fake", "api_key": "k"}); r["error"] == nil {
			t.Fatalf("%s forwarded: %v", m, r)
		}
	}
}

// Slash commands from the phone, through the proxy to the fake: reviewed commands and catalog
// skills run; /approve, /yolo and a quick alias of /approve never reach the gateway.
func TestSlashCommandsThroughTheProxy(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	run := func(command string) map[string]any {
		return c.call(ctx, "slash.exec", map[string]any{"session_id": sid, "command": command})
	}
	reason := func(m map[string]any) string {
		if e, ok := m["error"].(map[string]any); ok {
			return fmt.Sprint(e["message"])
		}
		return ""
	}

	if r := run("/status"); reason(r) != "" || !strings.Contains(fmt.Sprint(r["result"]), "fake-model") {
		t.Fatalf("/status: %v", r)
	}
	// A skill needs the catalog first.
	if r := run("/release-notes"); reason(r) != "command_not_allowed" {
		t.Fatalf("skill before the catalog: %v", r)
	}
	if r := c.call(ctx, "commands.catalog", map[string]any{"session_id": sid}); reason(r) != "" {
		t.Fatalf("catalog: %v", r)
	}
	r := run("/release-notes since 1.3")
	if reason(r) != "" || r["result"].(map[string]any)["type"] != "skill" {
		t.Fatalf("skill: %v", r)
	}
	for _, cmd := range []string{"/approve", "/ok", "/yolo", "/hello"} {
		if r := run(cmd); reason(r) != "command_not_allowed" {
			t.Errorf("%s: %v", cmd, r)
		}
	}
}

// A delegated child can be read, steered and stopped through the proxy.
func TestSubagentDrillDownThroughTheProxy(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	// /slow paces the child's steps two seconds apart.
	if r := c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "check it /delegate /slow", "submission_id": "sub_1"}); r["error"] != nil {
		t.Fatal(r)
	}
	child := c.waitEvent(ctx, "subagent.start")["payload"].(map[string]any)["subagent_id"].(string)
	ids := map[string]any{"session_id": sid, "subagent_id": child}

	steer := c.call(ctx, "subagent.steer", map[string]any{"session_id": sid, "subagent_id": child, "text": "be brief"})
	if r, _ := steer["result"].(map[string]any); r["status"] != "queued" {
		t.Fatalf("steer: %v", steer)
	}
	read := c.call(ctx, "session.transcript", ids)
	page, _ := read["result"].(map[string]any)
	if page["available"] != true || page["running"] != true || len(page["rows"].([]any)) == 0 {
		t.Fatalf("transcript: %v", read)
	}
	stop := c.call(ctx, "subagent.interrupt", ids)
	if r, _ := stop["result"].(map[string]any); r["found"] != true {
		t.Fatalf("interrupt: %v", stop)
	}
	done := c.waitEvent(ctx, "subagent.complete")["payload"].(map[string]any)
	if done["status"] != "interrupted" {
		t.Fatalf("complete: %v", done)
	}
	// The roster reads what is live: nothing, now it stopped. The tail stays closed; the app reads
	// the child through session.transcript.
	if r, _ := c.call(ctx, "subagent.list", map[string]any{"session_id": sid})["result"].(map[string]any); r == nil || len(r["subagents"].([]any)) != 0 {
		t.Fatalf("subagent.list: %v", r)
	}
	if r := c.call(ctx, "subagent.tail", map[string]any{"session_id": sid, "subagent_id": "x"}); r["error"] == nil {
		t.Fatalf("subagent.tail passed: %v", r)
	}
}

// Files go to the next turn as bytes; the path forms that read the gateway's own files are refused.
func TestAttachmentsThroughTheProxy(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	img := c.call(ctx, "image.attach_bytes", map[string]any{"session_id": sid, "content_base64": "iVBORw0KGgo=", "filename": "ticket.png"})
	if r, _ := img["result"].(map[string]any); r["attached"] != true {
		t.Fatalf("image: %v", img)
	}
	file := c.call(ctx, "file.attach", map[string]any{"session_id": sid, "data_url": "data:text/calendar;base64,QkVHSU4=", "name": "trip.ics"})
	ref, _ := file["result"].(map[string]any)["ref_text"].(string)
	if ref == "" {
		t.Fatalf("file: %v", file)
	}
	if r := c.call(ctx, "file.attach", map[string]any{"session_id": sid, "path": "/etc/hosts"}); r["error"] == nil {
		t.Fatalf("file.attach with a path passed: %v", r)
	}
	if r := c.call(ctx, "image.attach", map[string]any{"session_id": sid, "path": "/etc/hosts"}); r["error"] == nil {
		t.Fatalf("image.attach passed: %v", r)
	}
	if r := c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "add this " + ref, "submission_id": "sub_1"}); r["error"] != nil {
		t.Fatal(r)
	}
	done := c.waitEvent(ctx, "message.complete")["payload"].(map[string]any)
	if text, _ := done["text"].(string); !strings.Contains(text, "with 1 attached: upload_1.png") || !strings.Contains(text, "@file:uploads/trip.ics") {
		t.Fatalf("reply: %v", done["text"])
	}
	// The picture the message carried, read back as the app draws it.
	at, _ := img["result"].(map[string]any)["path"].(string)
	back := c.call(ctx, "plugin.hermes-android.input_image", map[string]any{"path": at})
	if r, _ := back["result"].(map[string]any); r["data_base64"] != "iVBORw0KGgo=" {
		t.Fatalf("input_image: %v", back)
	}
	if r := c.call(ctx, "plugin.hermes-android.input_image", map[string]any{"path": "/etc/hosts"}); r["error"] == nil {
		t.Fatalf("input_image outside the store passed: %v", r)
	}
}

// A background process the thread started: listed, then stopped; process.stop (every process on
// the host) stays refused.
func TestBackgroundProcessesThroughTheProxy(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "start a server /serve", "submission_id": "sub_1"})
	c.waitEvent(ctx, "agent.terminal.output")

	list := c.call(ctx, "process.list", map[string]any{"session_id": sid})
	procs, _ := list["result"].(map[string]any)["processes"].([]any)
	if len(procs) != 1 {
		t.Fatalf("process.list: %v", list)
	}
	p := procs[0].(map[string]any)
	if p["status"] != "running" || p["command"] == "" {
		t.Fatalf("process: %v", p)
	}
	kill := c.call(ctx, "process.kill", map[string]any{"session_id": sid, "process_id": p["session_id"]})
	if r, _ := kill["result"].(map[string]any); r["status"] != "killed" {
		t.Fatalf("process.kill: %v", kill)
	}
	if r := c.call(ctx, "process.stop", map[string]any{}); r["error"] == nil {
		t.Fatalf("process.stop passed: %v", r)
	}
}

// Edit (a submit that cuts the thread before a user row) and branch (session.mutate) through the
// proxy: the cut needs consent, a slash command is refused even as an edit, and the branch has
// the history through the row it was made at.
func TestEditAndBranchThroughTheProxy(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	created := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)
	sid := created["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "first", "submission_id": "sub_1"})
	c.waitEvent(ctx, "message.complete")
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "second", "submission_id": "sub_2"})
	c.waitEvent(ctx, "message.complete")

	rows := func(id string) []map[string]any {
		r := c.call(ctx, "session.resume", map[string]any{"session_id": id})["result"].(map[string]any)
		out := []map[string]any{}
		for _, m := range r["messages"].([]any) {
			out = append(out, m.(map[string]any))
		}
		return out
	}
	before := rows(sid)
	if len(before) != 4 {
		t.Fatalf("rows: %v", before)
	}
	second := before[2]["row_id"]
	edit := map[string]any{"session_id": sid, "text": "second, better", "submission_id": "sub_3", "truncate_before_row_id": second}
	if r := c.call(ctx, "prompt.submit", edit); r["error"] == nil {
		t.Fatalf("unconfirmed cut passed: %v", r)
	}
	edit["confirm_truncate"], edit["text"] = true, "/yolo"
	if r := c.call(ctx, "prompt.submit", edit); r["error"] == nil {
		t.Fatalf("command as an edit passed: %v", r)
	}
	edit["text"] = "second, better"
	if r := c.call(ctx, "prompt.submit", edit); r["error"] != nil {
		t.Fatalf("edit: %v", r)
	}
	c.waitEvent(ctx, "message.complete")
	after := rows(sid)
	if len(after) != 4 || after[2]["content"] != "second, better" {
		t.Fatalf("after edit: %v", after)
	}

	r := c.call(ctx, "session.resume", map[string]any{"session_id": sid})["result"].(map[string]any)
	branch := c.call(ctx, "session.mutate", map[string]any{"session_id": sid, "request_id": "req_b1",
		"expected_revision": r["revision"], "expected_generation": r["execution_generation"], "operation": "branch",
		"payload": map[string]any{"through_message_id": after[1]["row_id"]}})
	res, _ := branch["result"].(map[string]any)
	child, _ := res["branched_session_id"].(string)
	if child == "" {
		t.Fatalf("branch: %v", branch)
	}
	if got := rows(child); len(got) != 2 || got[0]["content"] != "first" {
		t.Fatalf("branch rows: %v", got)
	}
}

// Checkpoints: the socket lists and diffs them; restoring takes the approval key over REST, is
// logged, and a whole-tree restore rewinds the turn that made the checkpoint.
func TestCheckpointsListOnTheSocketRestoreWithTheApprovalKey(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "first", "submission_id": "sub_1"})
	c.waitEvent(ctx, "message.complete")
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "edit the plan /checkpoint", "submission_id": "sub_2"})
	c.waitEvent(ctx, "message.complete")

	list := c.call(ctx, "rollback.list", map[string]any{"session_id": sid})["result"].(map[string]any)
	rows := list["checkpoints"].([]any)
	if len(rows) != 1 {
		t.Fatalf("checkpoints: %v", list)
	}
	hash := rows[0].(map[string]any)["hash"].(string)
	if diff := c.call(ctx, "rollback.diff", map[string]any{"session_id": sid, "hash": hash}); diff["error"] != nil {
		t.Fatalf("diff: %v", diff)
	}
	if r := c.call(ctx, "rollback.restore", map[string]any{"session_id": sid, "hash": hash}); r["error"] == nil {
		t.Fatalf("restore went through the socket: %v", r)
	}

	path := "/v1/sessions/" + sid + "/rollback"
	if resp, body := d.do("POST", path, map[string]any{"hash": hash}); resp.StatusCode != http.StatusForbidden {
		t.Fatalf("device key restored: %d %s", resp.StatusCode, body)
	}
	for _, bad := range []map[string]any{{"hash": "zz"}, {"hash": hash, "file_path": "../etc/passwd"}, {"hash": hash, "file_path": "/etc/passwd"}} {
		if resp, body := d.doApproval("POST", path, bad); resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("%v: %d %s", bad, resp.StatusCode, body)
		}
	}
	if resp, body := d.doApproval("POST", path, map[string]any{"hash": "abcdef12"}); resp.StatusCode != http.StatusConflict {
		t.Fatalf("unknown checkpoint: %d %s", resp.StatusCode, body)
	}
	if resp, body := d.doApproval("POST", path, map[string]any{"hash": hash, "file_path": "notes/plan-1.md"}); resp.StatusCode != http.StatusOK {
		t.Fatalf("file restore: %d %s", resp.StatusCode, body)
	}
	resp, body := d.doApproval("POST", path, map[string]any{"hash": hash})
	if resp.StatusCode != http.StatusOK || !strings.Contains(string(body), `"history_removed":1`) {
		t.Fatalf("restore: %d %s", resp.StatusCode, body)
	}
	if got := e.fake.Restores(); len(got) != 2 {
		t.Fatalf("restores: %v", got)
	}
	msgs := c.call(ctx, "session.resume", map[string]any{"session_id": sid})["result"].(map[string]any)["messages"].([]any)
	if len(msgs) != 2 {
		t.Fatalf("the checkpoint's turn stayed: %v", msgs)
	}
	// Every attempt signed with the approval key is logged, refusals too; the device key's isn't one.
	log, _ := e.store.AuditLog(ctx, 20)
	n := 0
	for _, entry := range log {
		if entry.Action == "rollback.restore" {
			n++
		}
	}
	if n != 6 {
		t.Fatalf("audit rows: %d %v", n, log)
	}
}

// A revoked phone's open socket closes at once (security audit, finding 3); one revoked
// elsewhere (the CLI, another process) closes at the next re-check.
func TestRevokingClosesOpenSockets(t *testing.T) {
	e := newEnv(t)
	phone, tablet := e.pair("phone"), e.pair("tablet")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	closed := func(ws *websocket.Conn) websocket.StatusCode {
		for {
			if _, _, err := ws.Read(ctx); err != nil {
				return websocket.CloseStatus(err)
			}
		}
	}

	ws, _, err := tablet.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	if resp, body := phone.doApproval("DELETE", "/v1/devices/"+tablet.id, nil); resp.StatusCode != 204 {
		t.Fatalf("revoke: %d %s", resp.StatusCode, body)
	}
	if code := closed(ws); code != websocket.StatusPolicyViolation {
		t.Fatalf("closed with %v", code)
	}

	ws, _, err = phone.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	if err := e.store.RevokeDevice(ctx, phone.id); err != nil { // as the CLI does
		t.Fatal(err)
	}
	if code := closed(ws); code != websocket.StatusPolicyViolation {
		t.Fatalf("closed with %v", code)
	}
}

// One caller using up its pairing attempts leaves others theirs (security audit, finding 10).
func TestKeyedLimiterSeparatesCallers(t *testing.T) {
	l := api.NewKeyedLimiter(2, 3, time.Minute)
	for i, want := range []bool{true, true, false} {
		if got := l.Allow("a"); got != want {
			t.Fatalf("a #%d: %v", i, got)
		}
	}
	if !l.Allow("b") {
		t.Fatal("b shares a's bucket")
	}
	if l.Allow("c") {
		t.Fatal("no ceiling for everyone")
	}
}
