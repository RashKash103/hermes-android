package push

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/santhosh-tekuri/jsonschema/v6"
	"golang.org/x/oauth2"

	"github.com/RashKash103/hermes-android/bridge/internal/store"
)

const contractDir = "../../../contract"

func compileSchema(t *testing.T) *jsonschema.Schema {
	t.Helper()
	c := jsonschema.NewCompiler()
	sch, err := c.Compile(filepath.Join(contractDir, "push-payload.schema.json"))
	if err != nil {
		t.Fatal(err)
	}
	return sch
}

func loadJSON(t *testing.T, path string) any {
	t.Helper()
	f, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	v, err := jsonschema.UnmarshalJSON(f)
	if err != nil {
		t.Fatal(err)
	}
	return v
}

// The shared fixtures must agree with both the JSON schema and Payload.Validate.
func TestContractFixtures(t *testing.T) {
	sch := compileSchema(t)
	for _, dir := range []string{"valid", "invalid"} {
		files, _ := filepath.Glob(filepath.Join(contractDir, "examples/push", dir, "*.json"))
		if len(files) == 0 {
			t.Fatalf("no fixtures in %s", dir)
		}
		for _, f := range files {
			t.Run(dir+"/"+filepath.Base(f), func(t *testing.T) {
				schemaErr := sch.Validate(loadJSON(t, f))
				raw, _ := os.ReadFile(f)
				dec := json.NewDecoder(strings.NewReader(string(raw)))
				dec.DisallowUnknownFields()
				var p Payload
				goErr := dec.Decode(&p)
				if goErr == nil {
					goErr = p.Validate()
				}
				if dir == "valid" && (schemaErr != nil || goErr != nil) {
					t.Fatalf("valid fixture rejected: schema=%v go=%v", schemaErr, goErr)
				}
				if dir == "invalid" && (schemaErr == nil || goErr == nil) {
					t.Fatalf("invalid fixture accepted: schema=%v go=%v", schemaErr, goErr)
				}
			})
		}
	}
}

// Every payload the bridge can build must validate against the schema.
func TestPayloadsMatchSchema(t *testing.T) {
	sch := compileSchema(t)
	payloads := []Payload{
		{V: 1, Kind: KindQuestion, ID: "q1", RequestID: "r", SessionID: "s"},
		{V: 1, Kind: KindApproval, ID: "a1", RequestID: "r"},
		{V: 1, Kind: KindDone, ID: "d1", SessionID: "s"},
		{V: 1, Kind: KindError, ID: "e1", SessionID: "s"},
		{V: 1, Kind: KindDelivery, ID: "m1", SessionID: "s"},
		{V: 1, Kind: KindResolved, ID: "r1", RequestID: "r"},
		{V: 1, Kind: KindProgress, ID: "p1", Ref: "0123456789abcdef", SessionID: "s"},
		{V: 1, Kind: KindStatus, ID: "status-1-down", State: StateDown},
		{V: 1, Kind: KindStatus, ID: "status-2-up", State: StateUp},
	}
	for _, p := range payloads {
		raw, _ := json.Marshal(p)
		v, _ := jsonschema.UnmarshalJSON(strings.NewReader(string(raw)))
		if err := sch.Validate(v); err != nil {
			t.Errorf("%s: %v", raw, err)
		}
		if err := p.Validate(); err != nil {
			t.Errorf("%s: %v", raw, err)
		}
	}
}

func TestDataIsFlatStrings(t *testing.T) {
	d := Payload{V: 1, Kind: KindApproval, ID: "a", RequestID: "r"}.Data()
	want := map[string]string{"v": "1", "kind": "approval", "id": "a", "request_id": "r"}
	if len(d) != len(want) {
		t.Fatalf("got %v", d)
	}
	for k, v := range want {
		if d[k] != v {
			t.Errorf("%s = %q, want %q", k, d[k], v)
		}
	}
}

func TestUnifiedPushSend(t *testing.T) {
	var got struct {
		body    string
		urgency string
		ctype   string
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		b, _ := io.ReadAll(r.Body)
		got.body, got.urgency, got.ctype = string(b), r.Header.Get("Urgency"), r.Header.Get("Content-Type")
		if strings.HasSuffix(r.URL.Path, "/gone") {
			w.WriteHeader(http.StatusGone)
			return
		}
		if strings.HasSuffix(r.URL.Path, "/fail") {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		w.WriteHeader(http.StatusCreated)
	}))
	defer srv.Close()
	up := &UnifiedPush{AllowHTTP: true}
	ctx := context.Background()

	if err := up.Send(ctx, srv.URL+"/upABC", Payload{V: 1, Kind: KindApproval, ID: "a", RequestID: "r"}); err != nil {
		t.Fatal(err)
	}
	if got.body != `{"v":1,"kind":"approval","id":"a","request_id":"r"}` || got.urgency != "high" || got.ctype != "application/json" {
		t.Fatalf("got %+v", got)
	}
	_ = up.Send(ctx, srv.URL+"/upABC", Payload{V: 1, Kind: KindDone, ID: "d", SessionID: "s"})
	if got.urgency != "normal" {
		t.Fatalf("done urgency = %q", got.urgency)
	}
	if err := up.Send(ctx, srv.URL+"/gone", Payload{V: 1, Kind: KindDone, ID: "d", SessionID: "s"}); !errors.Is(err, ErrTargetGone) {
		t.Fatalf("410: got %v", err)
	}
	if err := up.Send(ctx, srv.URL+"/fail", Payload{V: 1, Kind: KindDone, ID: "d", SessionID: "s"}); err == nil || errors.Is(err, ErrTargetGone) {
		t.Fatalf("500: got %v", err)
	}
}

func TestUnifiedPushEndpointAllowList(t *testing.T) {
	up := &UnifiedPush{AllowedHosts: []string{"ntfy.home.example"}}
	if err := up.CheckEndpoint("https://ntfy.home.example/upX?up=1"); err != nil {
		t.Fatal(err)
	}
	for _, bad := range []string{"https://169.254.169.254/latest", "file:///etc/passwd", "not a url", "/relative", "http://ntfy.home.example/upX"} {
		if err := up.CheckEndpoint(bad); err == nil {
			t.Errorf("accepted %q", bad)
		}
	}
	if err := up.Send(context.Background(), "https://evil.example/x", Payload{V: 1, Kind: KindDone, ID: "d", SessionID: "s"}); err == nil {
		t.Fatal("sent to a host outside the allow list")
	}
}

// An allowed host can't bounce the POST elsewhere (security audit, finding 9).
func TestUnifiedPushFollowsNoRedirect(t *testing.T) {
	inner := false
	target := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { inner = true }))
	defer target.Close()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, target.URL, http.StatusTemporaryRedirect)
	}))
	defer srv.Close()
	up := &UnifiedPush{AllowHTTP: true}
	err := up.Send(context.Background(), srv.URL+"/up", Payload{V: 1, Kind: KindDone, ID: "d", SessionID: "s"})
	if inner {
		t.Fatal("followed the redirect")
	}
	if err == nil {
		t.Fatal("a redirect counted as delivered")
	}
}

func TestFCMSend(t *testing.T) {
	type captured struct {
		path, auth string
		msg        fcmMessage
	}
	var got captured
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		got.path, got.auth = r.URL.Path, r.Header.Get("Authorization")
		_ = json.NewDecoder(r.Body).Decode(&got.msg)
		switch got.msg.Message.Token {
		case "unregistered":
			w.WriteHeader(http.StatusNotFound)
			_, _ = io.WriteString(w, `{"error":{"code":404,"status":"NOT_FOUND","details":[{"@type":"type.googleapis.com/google.firebase.fcm.v1.FcmError","errorCode":"UNREGISTERED"}]}}`)
		case "quota":
			w.WriteHeader(http.StatusTooManyRequests)
			_, _ = io.WriteString(w, `{"error":{"code":429,"status":"RESOURCE_EXHAUSTED"}}`)
		default:
			_, _ = io.WriteString(w, `{"name":"projects/p/messages/1"}`)
		}
	}))
	defer srv.Close()
	f := &FCM{
		ProjectID: "hermes-proj",
		Tokens:    oauth2.StaticTokenSource(&oauth2.Token{AccessToken: "at", TokenType: "Bearer", Expiry: time.Now().Add(time.Hour)}),
		Endpoint:  srv.URL,
	}
	ctx := context.Background()
	if err := f.Send(ctx, "tok1", Payload{V: 1, Kind: KindQuestion, ID: "q", RequestID: "r", SessionID: "s"}); err != nil {
		t.Fatal(err)
	}
	if got.path != "/v1/projects/hermes-proj/messages:send" || got.auth != "Bearer at" {
		t.Fatalf("path %q auth %q", got.path, got.auth)
	}
	m := got.msg.Message
	if m.Token != "tok1" || m.Android.Priority != "HIGH" || m.Data["kind"] != "question" || m.Data["v"] != "1" || m.Data["session_id"] != "s" {
		t.Fatalf("message %+v", m)
	}
	_ = f.Send(ctx, "tok1", Payload{V: 1, Kind: KindDelivery, ID: "m", SessionID: "s"})
	if got.msg.Message.Android.Priority != "NORMAL" {
		t.Fatalf("delivery priority %q", got.msg.Message.Android.Priority)
	}
	if err := f.Send(ctx, "unregistered", Payload{V: 1, Kind: KindDone, ID: "d", SessionID: "s"}); !errors.Is(err, ErrTargetGone) {
		t.Fatalf("unregistered: %v", err)
	}
	if err := f.Send(ctx, "quota", Payload{V: 1, Kind: KindDone, ID: "d", SessionID: "s"}); err == nil || errors.Is(err, ErrTargetGone) || !strings.Contains(err.Error(), "RESOURCE_EXHAUSTED") {
		t.Fatalf("quota: %v", err)
	}
}

func TestNewFCMFromServiceAccountRequiresProject(t *testing.T) {
	if _, err := NewFCMFromServiceAccount(context.Background(), []byte(`{"type":"service_account"}`)); err == nil {
		t.Fatal("accepted key without project_id")
	}
}

type recordingSender struct {
	mu   sync.Mutex
	sent []string
	err  map[string]error
}

func (r *recordingSender) Send(_ context.Context, target string, p Payload) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.sent = append(r.sent, target+":"+p.ID)
	return r.err[target]
}

func TestDispatcher(t *testing.T) {
	ctx := context.Background()
	s, err := store.Open(ctx, ":memory:")
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	mk := func(name, transport, target string) *store.Device {
		code, _ := s.NewPairingCode(ctx, time.Minute)
		d, err := s.RedeemPairingCode(ctx, code, name, "k", "k", "")
		if err != nil {
			t.Fatal(err)
		}
		if transport != "" {
			_ = s.SetPush(ctx, d.ID, transport, target)
		}
		return d
	}
	phone := mk("phone", "fcm", "tok-phone")
	tablet := mk("tablet", "unifiedpush", "https://ntfy/up-tablet")
	mk("no-push", "", "")
	revoked := mk("revoked", "fcm", "tok-revoked")
	_ = s.RevokeDevice(ctx, revoked.ID)
	gone := mk("gone", "fcm", "tok-gone")

	fcm := &recordingSender{err: map[string]error{"tok-gone": ErrTargetGone}}
	up := &recordingSender{}
	d := &Dispatcher{Store: s, Senders: map[string]Sender{"fcm": fcm, "unifiedpush": up}}

	err = d.Notify(ctx, Payload{V: 1, Kind: KindDone, ID: "d1", SessionID: "s"})
	if !errors.Is(err, ErrTargetGone) {
		t.Fatalf("expected joined ErrTargetGone, got %v", err)
	}
	if strings.Join(fcm.sent, ",") != "tok-phone:d1,tok-gone:d1" {
		t.Fatalf("fcm sent %v", fcm.sent)
	}
	if strings.Join(up.sent, ",") != "https://ntfy/up-tablet:d1" {
		t.Fatalf("up sent %v", up.sent)
	}
	g, _ := s.Device(ctx, gone.ID)
	if g.PushTransport != "none" {
		t.Fatal("gone target not cleared")
	}

	// Skip suppresses per device.
	d.Skip = func(id string, _ Payload) bool { return id == phone.ID }
	fcm.sent, up.sent = nil, nil
	if err := d.Notify(ctx, Payload{V: 1, Kind: KindDone, ID: "d2", SessionID: "s"}); err != nil {
		t.Fatal(err)
	}
	if len(fcm.sent) != 0 || len(up.sent) != 1 {
		t.Fatalf("skip failed: fcm %v up %v", fcm.sent, up.sent)
	}
	_ = tablet

	if err := d.Notify(ctx, Payload{V: 1, Kind: KindApproval, ID: "x"}); err == nil {
		t.Fatal("invalid payload accepted")
	}
}

func TestDispatcherUnconfiguredTransport(t *testing.T) {
	ctx := context.Background()
	s, _ := store.Open(ctx, ":memory:")
	defer s.Close()
	code, _ := s.NewPairingCode(ctx, time.Minute)
	dev, _ := s.RedeemPairingCode(ctx, code, "p", "k", "k", "")
	_ = s.SetPush(ctx, dev.ID, "fcm", "tok")
	d := &Dispatcher{Store: s, Senders: map[string]Sender{}}
	if err := d.Notify(ctx, Payload{V: 1, Kind: KindDone, ID: "d", SessionID: "s"}); err == nil || !strings.Contains(err.Error(), "not configured") {
		t.Fatalf("got %v", err)
	}
}
