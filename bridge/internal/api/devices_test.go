package api_test

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func decode[T any](t *testing.T, b []byte) T {
	t.Helper()
	var v T
	if err := json.Unmarshal(b, &v); err != nil {
		t.Fatalf("%v: %s", err, b)
	}
	return v
}

type devicesBody struct {
	Devices []struct {
		ID         string `json:"id"`
		Name       string `json:"name"`
		Push       string `json:"push"`
		ThisDevice bool   `json:"this_device"`
	} `json:"devices"`
}

// Phones of the same user share their state; a write from a stale revision is refused with
// the current state, and another user's state stays apart.
func TestUserStateAcrossPhones(t *testing.T) {
	e := newEnv(t)
	e.api.UserAuth = userChecker{}
	e.server = httptest.NewServer(e.api.Handler())
	t.Cleanup(e.server.Close)
	old, next, eve := e.pairAs("old", "user-rony"), e.pairAs("new", "user-rony"), e.pairAs("eve", "user-eve")

	resp, b := old.do("GET", "/v1/state", nil)
	if resp.StatusCode != 200 || strings.ReplaceAll(string(b), "\n", "") != `{"revision":0,"state":{}}` {
		t.Fatalf("empty: %d %s", resp.StatusCode, b)
	}
	resp, b = old.do("PUT", "/v1/state", map[string]any{"revision": 0, "state": map[string]any{"settings": map[string]any{"auto_file": false}}})
	if resp.StatusCode != 200 || !strings.Contains(string(b), `"revision":1`) {
		t.Fatalf("put: %d %s", resp.StatusCode, b)
	}
	resp, b = next.do("GET", "/v1/state", nil)
	if resp.StatusCode != 200 || !strings.Contains(string(b), `"auto_file":false`) || !strings.Contains(string(b), `"revision":1`) {
		t.Fatalf("other phone: %d %s", resp.StatusCode, b)
	}
	resp, b = next.do("PUT", "/v1/state", map[string]any{"revision": 0, "state": map[string]any{}})
	if resp.StatusCode != 409 || !strings.Contains(string(b), `"auto_file":false`) {
		t.Fatalf("stale write: %d %s", resp.StatusCode, b)
	}
	if _, b = eve.do("GET", "/v1/state", nil); !strings.Contains(string(b), `"revision":0`) {
		t.Fatalf("eve sees: %s", b)
	}
	for _, bad := range []any{
		map[string]any{"state": map[string]any{}},
		map[string]any{"revision": 1},
		map[string]any{"revision": 1, "state": []int{1}},
		map[string]any{"revision": -1, "state": map[string]any{}},
		map[string]any{"revision": 1, "state": map[string]any{}, "extra": 1},
	} {
		if resp, b := old.do("PUT", "/v1/state", bad); resp.StatusCode != 400 {
			t.Fatalf("%v: %d %s", bad, resp.StatusCode, b)
		}
	}
	big := map[string]any{"revision": 1, "state": map[string]any{"x": strings.Repeat("a", 33<<10)}}
	if resp, _ := old.do("PUT", "/v1/state", big); resp.StatusCode != 413 && resp.StatusCode != 400 {
		t.Fatalf("too large: %d", resp.StatusCode)
	}
}

func TestDevicesListAndRevoke(t *testing.T) {
	e := newEnv(t)
	e.api.UserAuth = userChecker{}
	e.server = httptest.NewServer(e.api.Handler())
	t.Cleanup(e.server.Close)
	old, next, eve := e.pairAs("old", "user-rony"), e.pairAs("new", "user-rony"), e.pairAs("eve", "user-eve")

	resp, b := next.do("GET", "/v1/devices", nil)
	list := decode[devicesBody](t, b)
	if resp.StatusCode != 200 || len(list.Devices) != 2 || list.Devices[0].ID != old.id || list.Devices[0].ThisDevice || !list.Devices[1].ThisDevice {
		t.Fatalf("list: %d %s", resp.StatusCode, b)
	}
	if strings.Contains(string(b), "key") {
		t.Fatalf("keys leaked: %s", b)
	}
	// Someone else's phone is not there to revoke.
	if resp, _ := next.do("DELETE", "/v1/devices/"+eve.id, nil); resp.StatusCode != 404 {
		t.Fatalf("revoke another user's: %d", resp.StatusCode)
	}
	// Removing another phone needs the approval key (security audit, finding 2).
	if resp, _ := next.do("DELETE", "/v1/devices/"+old.id, nil); resp.StatusCode != 403 {
		t.Fatalf("revoke with the device key: %d", resp.StatusCode)
	}
	if resp, _ := next.doApproval("DELETE", "/v1/devices/"+old.id, nil); resp.StatusCode != 204 {
		t.Fatalf("revoke: %d", resp.StatusCode)
	}
	// Its keys stop working at once.
	if resp, _ := old.do("GET", "/v1/state", nil); resp.StatusCode != 401 {
		t.Fatalf("revoked phone still works: %d", resp.StatusCode)
	}
	if _, b := next.do("GET", "/v1/devices", nil); len(decode[devicesBody](t, b).Devices) != 1 {
		t.Fatalf("after revoke: %s", b)
	}
	if _, b := eve.do("GET", "/v1/devices", nil); len(decode[devicesBody](t, b).Devices) != 1 {
		t.Fatalf("eve's: %s", b)
	}
	// A phone unpairs itself with its device key.
	if resp, _ := eve.do("DELETE", "/v1/devices/"+eve.id, nil); resp.StatusCode != 204 {
		t.Fatalf("unpair self: %d", resp.StatusCode)
	}
}

func TestPhoneInvitesTheNextOne(t *testing.T) {
	e := newEnv(t)
	d := e.pair("old")
	// A new phone gets its own approval key, so inviting one needs this one's (finding 2).
	if resp, _ := d.do("POST", "/v1/pairing-codes", nil); resp.StatusCode != 403 {
		t.Fatalf("invite with the device key: %d", resp.StatusCode)
	}
	if resp, _ := d.doApproval("POST", "/v1/pairing-codes", nil); resp.StatusCode != 404 {
		t.Fatalf("no public URL: %d", resp.StatusCode)
	}
	e.api.Invite = func(code string) string { return "hermesbridge://pair?v=1&code=" + code }
	e.server = httptest.NewServer(e.api.Handler())
	t.Cleanup(e.server.Close)
	resp, b := d.doApproval("POST", "/v1/pairing-codes", nil)
	out := decode[struct {
		Code   string `json:"code"`
		Invite string `json:"invite"`
	}](t, b)
	if resp.StatusCode != 201 || out.Code == "" || !strings.HasSuffix(out.Invite, out.Code) {
		t.Fatalf("invite: %d %s", resp.StatusCode, b)
	}
	// Only the inviting user can redeem it.
	// Before any sign-in, the phone can learn the invite is live.
	if !checkCode(t, e, out.Code) {
		t.Fatal("a fresh invite isn't live")
	}
	if _, err := e.store.RedeemPairingCode(t.Context(), out.Code, "new", "k1", "k2", "oidc:someone-else"); err == nil {
		t.Fatal("another user redeemed the invite")
	}
	if _, err := e.store.RedeemPairingCode(t.Context(), out.Code, "new", "k1", "k2", ""); err != nil {
		t.Fatalf("code does not pair: %v", err)
	}
	log, _ := e.store.AuditLog(t.Context(), 10)
	if len(log) == 0 || log[0].Action != "device.invite" {
		t.Fatalf("audit: %+v", log)
	}
}

// checkCode asks POST /v1/pairing-codes/check, with no sign-in or signature, whether code is live.
func checkCode(t *testing.T, e *env, code string) bool {
	t.Helper()
	resp, err := http.Post(e.server.URL+"/v1/pairing-codes/check", "application/json", strings.NewReader(`{"code":"`+code+`"}`))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var out struct {
		Valid bool `json:"valid"`
	}
	if resp.StatusCode != http.StatusOK || json.NewDecoder(resp.Body).Decode(&out) != nil {
		t.Fatalf("check: %d", resp.StatusCode)
	}
	return out.Valid
}

func TestPairingCodeCheckSaysExpiredBeforeSignIn(t *testing.T) {
	e := newEnv(t)
	if checkCode(t, e, "AAAAA-AAAAA") {
		t.Error("an unknown code is live")
	}
	resp, err := http.Post(e.server.URL+"/v1/pairing-codes/check", "application/json", strings.NewReader(`{}`))
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusBadRequest {
		t.Errorf("no code: %d", resp.StatusCode)
	}
}
