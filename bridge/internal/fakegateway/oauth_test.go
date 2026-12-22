package fakegateway

import (
	"encoding/json"
	"net/url"
	"strings"
	"testing"
	"time"
)

func TestOAuthSignInChecksTheStateAndSignsIn(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	call := func(method string, params any) (map[string]any, *rpcError) {
		t.Helper()
		blob, _ := json.Marshal(params)
		res, e := s.dispatch(nil, method, blob)
		blob, _ = json.Marshal(res)
		var out map[string]any
		_ = json.Unmarshal(blob, &out)
		return out, e
	}
	if _, e := call("mcp.servers.oauth.start", map[string]string{"name": "calendar", "client_redirect_uri": "https://evil.example/cb"}); e == nil {
		t.Fatal("a redirect off the client's loopback was taken")
	}
	start, e := call("mcp.servers.oauth.start", map[string]string{"name": "calendar", "client_redirect_uri": "http://127.0.0.1:27890/callback"})
	if e != nil {
		t.Fatal(e)
	}
	id := start["session_id"].(string)
	back, _ := url.Parse(start["auth_url"].(string))
	if !strings.HasPrefix(back.String(), "http://127.0.0.1:27890/callback?") {
		t.Fatalf("the fake provider sends the browser to %s", back)
	}
	bad, _ := call("mcp.servers.oauth.callback", map[string]string{"name": "calendar", "session_id": id, "code": "c", "state": "forged"})
	if bad["ok"] != false || s.OAuthSignedIn("calendar") {
		t.Fatalf("a forged state was taken: %v", bad)
	}
	q := back.Query()
	if ok, _ := call("mcp.servers.oauth.callback", map[string]string{"name": "calendar", "session_id": id, "code": q.Get("code"), "state": q.Get("state")}); ok["ok"] != true {
		t.Fatalf("callback: %v", ok)
	}
	if poll, _ := call("mcp.servers.oauth.poll", map[string]string{"name": "calendar", "session_id": id}); poll["status"] != "approved" || !s.OAuthSignedIn("calendar") {
		t.Fatalf("poll: %v", poll)
	}
	again, _ := call("mcp.servers.oauth.callback", map[string]string{"name": "calendar", "session_id": id, "code": q.Get("code"), "state": q.Get("state")})
	if again["ok"] != false {
		t.Errorf("a replayed callback was taken: %v", again)
	}
}

func TestDesktopThumbnailIsAJPEGThatMoves(t *testing.T) {
	a, b := desktopFrame(time.Unix(0, 0)), desktopFrame(time.Unix(1, 0))
	if len(a) < 100 || a[0] != 0xff || a[1] != 0xd8 {
		t.Fatalf("not a JPEG: % x", a[:4])
	}
	if string(a) == string(b) {
		t.Error("the screen doesn't change from one second to the next")
	}
	st := (&Server{}).displayCall("display.status")
	if st["running"] != true || st["lease"].(map[string]any)["holder"] != "agent" {
		t.Errorf("status: %v", st)
	}
}
