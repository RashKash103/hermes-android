package store

import (
	"context"
	"encoding/json"
	"errors"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

type clock struct {
	mu sync.Mutex
	t  time.Time
}

func (c *clock) now() time.Time { c.mu.Lock(); defer c.mu.Unlock(); return c.t }
func (c *clock) advance(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.t = c.t.Add(d)
}

func newStore(t *testing.T) (*Store, *clock) {
	t.Helper()
	s, err := Open(context.Background(), ":memory:")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = s.Close() })
	c := &clock{t: time.Date(2026, 12, 18, 12, 0, 0, 0, time.UTC)}
	s.SetClock(c.now)
	return s, c
}

func TestOpenFileAndReopenKeepsData(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "bridge.db")
	s, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	code, err := s.NewPairingCode(ctx, time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	d, err := s.RedeemPairingCode(ctx, code, "Pixel", "dk", "ak", "oidc:u1")
	if err != nil {
		t.Fatal(err)
	}
	_ = s.Close()

	s2, err := Open(ctx, path)
	if err != nil {
		t.Fatalf("reopen: %v", err)
	}
	defer s2.Close()
	got, err := s2.Device(ctx, d.ID)
	if err != nil {
		t.Fatal(err)
	}
	if got.Name != "Pixel" || got.DeviceKey != "dk" || got.ApprovalKey != "ak" || got.PushTransport != "none" || got.AuthSubject != "oidc:u1" {
		t.Fatalf("unexpected device %+v", got)
	}
}

func TestPairingCodeIsSingleUse(t *testing.T) {
	ctx := context.Background()
	s, _ := newStore(t)
	code, err := s.NewPairingCode(ctx, 5*time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	if len(code) != 11 || code[5] != '-' {
		t.Fatalf("unexpected code format %q", code)
	}
	if _, err := s.RedeemPairingCode(ctx, code, "a", "k1", "k2", ""); err != nil {
		t.Fatal(err)
	}
	if _, err := s.RedeemPairingCode(ctx, code, "b", "k1", "k2", ""); !errors.Is(err, ErrConflict) {
		t.Fatalf("second redeem: got %v, want ErrConflict", err)
	}
}

func TestPairingCodeIsCaseAndSpaceInsensitive(t *testing.T) {
	ctx := context.Background()
	s, _ := newStore(t)
	code, _ := s.NewPairingCode(ctx, time.Minute)
	if _, err := s.RedeemPairingCode(ctx, "  "+toLower(code)+" ", "a", "k1", "k2", ""); err != nil {
		t.Fatalf("redeem with lower case: %v", err)
	}
}

func toLower(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'A' && c <= 'Z' {
			b[i] = c + 32
		}
	}
	return string(b)
}

func TestPairingCodeExpires(t *testing.T) {
	ctx := context.Background()
	s, c := newStore(t)
	code, _ := s.NewPairingCode(ctx, 5*time.Minute)
	c.advance(5*time.Minute + time.Second)
	if _, err := s.RedeemPairingCode(ctx, code, "a", "k1", "k2", ""); !errors.Is(err, ErrConflict) {
		t.Fatalf("got %v, want ErrConflict", err)
	}
}

func TestPairingCodeLive(t *testing.T) {
	s, clock := newStore(t)
	ctx := context.Background()
	code, err := s.NewPairingCode(ctx, 5*time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range []string{code, strings.ToLower(code), " " + code + " "} {
		if live, err := s.PairingCodeLive(ctx, c); err != nil || !live {
			t.Fatalf("%q: live=%v err=%v", c, live, err)
		}
	}
	if live, _ := s.PairingCodeLive(ctx, "AAAAA-AAAAA"); live {
		t.Error("an unknown code is live")
	}
	// Checking doesn't use it up.
	if _, err := s.RedeemPairingCode(ctx, code, "phone", "dk", "ak", ""); err != nil {
		t.Fatal(err)
	}
	if live, _ := s.PairingCodeLive(ctx, code); live {
		t.Error("a used code is live")
	}
	later, _ := s.NewPairingCode(ctx, time.Minute)
	clock.advance(2 * time.Minute)
	if live, _ := s.PairingCodeLive(ctx, later); live {
		t.Error("an expired code is live")
	}
}

func TestUnknownPairingCode(t *testing.T) {
	s, _ := newStore(t)
	if _, err := s.RedeemPairingCode(context.Background(), "NOPE-NOPE1", "a", "k1", "k2", ""); !errors.Is(err, ErrConflict) {
		t.Fatalf("got %v, want ErrConflict", err)
	}
}

func pair(t *testing.T, s *Store) *Device {
	t.Helper()
	ctx := context.Background()
	code, err := s.NewPairingCode(ctx, time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	d, err := s.RedeemPairingCode(ctx, code, "phone", "dk", "ak", "")
	if err != nil {
		t.Fatal(err)
	}
	return d
}

func TestRevokedDeviceIsHidden(t *testing.T) {
	ctx := context.Background()
	s, _ := newStore(t)
	d := pair(t, s)
	if err := s.SetPush(ctx, d.ID, "fcm", "tok"); err != nil {
		t.Fatal(err)
	}
	if err := s.RevokeDevice(ctx, d.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Device(ctx, d.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("got %v, want ErrNotFound", err)
	}
	if err := s.RevokeDevice(ctx, d.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("double revoke: got %v", err)
	}
	if err := s.SetPush(ctx, d.ID, "fcm", "tok2"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("set push on revoked: got %v", err)
	}
	all, _ := s.Devices(ctx)
	if len(all) != 1 || all[0].RevokedAt == nil || all[0].PushTransport != "none" {
		t.Fatalf("revoked device should be listed with push cleared: %+v", all)
	}
	active, _ := s.ActiveDevices(ctx)
	if len(active) != 0 {
		t.Fatalf("active devices = %d, want 0", len(active))
	}
}

func TestSetPushReplacesTransport(t *testing.T) {
	ctx := context.Background()
	s, _ := newStore(t)
	d := pair(t, s)
	_ = s.SetPush(ctx, d.ID, "fcm", "tok")
	_ = s.SetPush(ctx, d.ID, "unifiedpush", "https://ntfy.example/up123")
	got, _ := s.Device(ctx, d.ID)
	if got.PushTransport != "unifiedpush" || got.PushTarget != "https://ntfy.example/up123" {
		t.Fatalf("got %s %s", got.PushTransport, got.PushTarget)
	}
	// Clearing a stale target does nothing.
	_ = s.ClearPushTarget(ctx, d.ID, "tok")
	got, _ = s.Device(ctx, d.ID)
	if got.PushTransport != "unifiedpush" {
		t.Fatal("stale clear removed the current target")
	}
	_ = s.ClearPushTarget(ctx, d.ID, "https://ntfy.example/up123")
	got, _ = s.Device(ctx, d.ID)
	if got.PushTransport != "none" || got.PushTarget != "" {
		t.Fatal("current target not cleared")
	}
}

func TestNonceReplayRejectedUntilExpiry(t *testing.T) {
	ctx := context.Background()
	s, c := newStore(t)
	if err := s.UseNonce(ctx, "dev", "n1", time.Minute); err != nil {
		t.Fatal(err)
	}
	if err := s.UseNonce(ctx, "dev", "n1", time.Minute); !errors.Is(err, ErrConflict) {
		t.Fatalf("replay: got %v", err)
	}
	if err := s.UseNonce(ctx, "other", "n1", time.Minute); err != nil {
		t.Fatalf("same nonce, other device: %v", err)
	}
	c.advance(2 * time.Minute)
	if err := s.UseNonce(ctx, "dev", "n1", time.Minute); err != nil {
		t.Fatalf("after expiry: %v", err)
	}
}

func TestPendingRequestLifecycle(t *testing.T) {
	ctx := context.Background()
	s, c := newStore(t)
	exp := c.now().Add(10 * time.Minute)
	r := &PendingRequest{
		ID: "req1", Kind: "approval", SessionID: "s1", Method: "approval.request",
		Params: json.RawMessage(`{"command":"rm -rf /tmp/x"}`), CreatedAt: c.now(), ExpiresAt: &exp,
	}
	added, err := s.PutPendingRequest(ctx, r)
	if err != nil || !added {
		t.Fatalf("put: %v %v", added, err)
	}
	added, _ = s.PutPendingRequest(ctx, r)
	if added {
		t.Fatal("duplicate put reported as new")
	}
	c.advance(time.Second)
	_, _ = s.PutPendingRequest(ctx, &PendingRequest{ID: "req2", Kind: "question", SessionID: "s2", Method: "clarify.request", CreatedAt: c.now()})

	open, err := s.OpenRequests(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(open) != 2 || open[0].ID != "req1" || open[1].ID != "req2" {
		t.Fatalf("open = %+v", open)
	}
	if string(open[0].Params) != `{"command":"rm -rf /tmp/x"}` {
		t.Fatalf("params not preserved verbatim: %s", open[0].Params)
	}
	if string(open[1].Params) != "null" {
		t.Fatalf("nil params should be null, got %s", open[1].Params)
	}

	if err := s.ResolveRequest(ctx, "req1", "approved"); err != nil {
		t.Fatal(err)
	}
	if err := s.ResolveRequest(ctx, "req1", "denied"); !errors.Is(err, ErrConflict) {
		t.Fatalf("second resolve: %v", err)
	}
	if err := s.ResolveRequest(ctx, "nope", "x"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("unknown resolve: %v", err)
	}
	got, _ := s.PendingRequest(ctx, "req1")
	if got.ResolvedAt == nil || got.Resolution != "approved" {
		t.Fatalf("resolution not stored: %+v", got)
	}
	open, _ = s.OpenRequests(ctx)
	if len(open) != 1 || open[0].ID != "req2" {
		t.Fatalf("open after resolve = %+v", open)
	}
}

func TestExpiredRequestsLeaveInbox(t *testing.T) {
	ctx := context.Background()
	s, c := newStore(t)
	exp := c.now().Add(time.Minute)
	_, _ = s.PutPendingRequest(ctx, &PendingRequest{ID: "r", Kind: "question", SessionID: "s", Method: "m", CreatedAt: c.now(), ExpiresAt: &exp})
	c.advance(2 * time.Minute)
	open, _ := s.OpenRequests(ctx)
	if len(open) != 0 {
		t.Fatalf("expired request still open: %+v", open)
	}
}

func TestCursor(t *testing.T) {
	ctx := context.Background()
	s, _ := newStore(t)
	if _, err := s.Cursor(ctx, "s"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("got %v", err)
	}
	_ = s.SetCursor(ctx, "s", "10")
	_ = s.SetCursor(ctx, "s", "11")
	if c, _ := s.Cursor(ctx, "s"); c != "11" {
		t.Fatalf("cursor = %q", c)
	}
}

func TestMarkNotifiedDedupesAndPrunes(t *testing.T) {
	ctx := context.Background()
	s, c := newStore(t)
	if ok, _ := s.MarkNotified(ctx, "k"); !ok {
		t.Fatal("first mark should be new")
	}
	if ok, _ := s.MarkNotified(ctx, "k"); ok {
		t.Fatal("second mark should be a duplicate")
	}
	c.advance(8 * 24 * time.Hour)
	if ok, _ := s.MarkNotified(ctx, "k"); !ok {
		t.Fatal("key should be pruned after 7 days")
	}
}

func TestAuditLogNewestFirst(t *testing.T) {
	ctx := context.Background()
	s, c := newStore(t)
	_ = s.Audit(ctx, "d", "r1", "approve", "")
	c.advance(time.Second)
	_ = s.Audit(ctx, "d", "r2", "deny", "via notification")
	log, err := s.AuditLog(ctx, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(log) != 2 || log[0].RequestID != "r2" || log[0].Detail != "via notification" || log[1].Action != "approve" {
		t.Fatalf("log = %+v", log)
	}
}

func TestConcurrentNonceUse(t *testing.T) {
	ctx := context.Background()
	s, _ := newStore(t)
	var wg sync.WaitGroup
	var mu sync.Mutex
	wins := 0
	for range 20 {
		wg.Go(func() {
			if err := s.UseNonce(ctx, "dev", "same", time.Minute); err == nil {
				mu.Lock()
				wins++
				mu.Unlock()
			}
		})
	}
	wg.Wait()
	if wins != 1 {
		t.Fatalf("nonce accepted %d times, want 1", wins)
	}
}

func TestUserStateRevisions(t *testing.T) {
	ctx := context.Background()
	s, _ := newStore(t)
	rev, body, err := s.UserState(ctx, "alice")
	if err != nil || rev != 0 || body != "{}" {
		t.Fatalf("empty state = %d %q %v", rev, body, err)
	}
	if rev, err = s.PutUserState(ctx, "alice", 0, `{"a":1}`); err != nil || rev != 1 {
		t.Fatalf("first put = %d %v", rev, err)
	}
	// A second phone that also thought there was nothing loses, rather than overwriting.
	if _, err = s.PutUserState(ctx, "alice", 0, `{"a":2}`); !errors.Is(err, ErrConflict) {
		t.Fatalf("stale create = %v", err)
	}
	if _, err = s.PutUserState(ctx, "alice", 5, `{"a":2}`); !errors.Is(err, ErrConflict) {
		t.Fatalf("stale update = %v", err)
	}
	if rev, err = s.PutUserState(ctx, "alice", 1, `{"a":3}`); err != nil || rev != 2 {
		t.Fatalf("update = %d %v", rev, err)
	}
	if rev, body, _ = s.UserState(ctx, "alice"); rev != 2 || body != `{"a":3}` {
		t.Fatalf("state = %d %q", rev, body)
	}
	// Each signed-in user has their own.
	if rev, body, _ = s.UserState(ctx, "bob"); rev != 0 || body != "{}" {
		t.Fatalf("bob = %d %q", rev, body)
	}
}

func TestUserDevicesAreTheSubjectsActiveOnes(t *testing.T) {
	ctx := context.Background()
	s, _ := newStore(t)
	pair := func(name, subject string) *Device {
		code, err := s.NewPairingCode(ctx, time.Minute)
		if err != nil {
			t.Fatal(err)
		}
		d, err := s.RedeemPairingCode(ctx, code, name, "dk-"+name, "ak-"+name, subject)
		if err != nil {
			t.Fatal(err)
		}
		return d
	}
	a1, _, a2 := pair("a1", "alice"), pair("b1", "bob"), pair("a2", "alice")
	if err := s.RevokeDevice(ctx, a1.ID); err != nil {
		t.Fatal(err)
	}
	got, err := s.UserDevices(ctx, "alice")
	if err != nil || len(got) != 1 || got[0].ID != a2.ID {
		t.Fatalf("alice's devices = %v %v", got, err)
	}
}
