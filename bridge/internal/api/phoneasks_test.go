package api_test

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/push"
)

func TestARoutinesAskReachesThePhoneByPush(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	if r := c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": `look up /ask-later location {"why":"Are you home?"}`, "submission_id": "s1"}); r["error"] != nil {
		t.Fatal(r)
	}
	var p push.Payload
	for p.Kind != push.KindPhone {
		select {
		case p = <-e.pushes:
		case <-ctx.Done():
			t.Fatal("no phone push")
		}
	}
	if p.SessionID != "" || p.RequestID == "" {
		t.Fatalf("the push carries the ask's id only: %+v", p)
	}
	res, body := d.do("GET", "/v1/phone/asks/"+p.RequestID, nil)
	if res.StatusCode != http.StatusOK {
		t.Fatalf("ask: %d %s", res.StatusCode, body)
	}
	var ask struct {
		Name    string         `json:"name"`
		Payload map[string]any `json:"payload"`
		Session string         `json:"session_id"`
	}
	_ = json.Unmarshal(body, &ask)
	if ask.Name != "location" || ask.Payload["why"] != "Are you home?" || ask.Session != sid {
		t.Fatalf("ask: %s", body)
	}
	for _, bad := range []string{`{"ok":true}`, `{"ok":false}`, `{"ok":true,"value":{},"error":"x"}`, `{"ok":true,"value":"x"}`, `{"ok":true,"value":{},"extra":1}`} {
		if res, body := d.do("POST", "/v1/phone/asks/"+p.RequestID+"/answer", json.RawMessage(bad)); res.StatusCode != http.StatusBadRequest {
			t.Errorf("%s: %d %s", bad, res.StatusCode, body)
		}
	}
	answer := `{"ok":true,"value":{"latitude":1,"longitude":2,"place":"Home"}}`
	if res, body := d.do("POST", "/v1/phone/asks/"+p.RequestID+"/answer", json.RawMessage(answer)); res.StatusCode != http.StatusNoContent {
		t.Fatalf("answer: %d %s", res.StatusCode, body)
	}
	done := c.waitEvent(ctx, "message.complete")
	if text, _ := json.Marshal(done); !strings.Contains(string(text), "You're at 1.0000, 2.0000, at Home.") {
		t.Fatalf("Hermes got: %s", text)
	}
	// Answered: gone, for a second phone too.
	if res, _ := d.do("POST", "/v1/phone/asks/"+p.RequestID+"/answer", json.RawMessage(answer)); res.StatusCode != http.StatusNotFound {
		t.Fatalf("a second answer: %d", res.StatusCode)
	}
	if res, _ := d.do("GET", "/v1/phone/asks/"+p.RequestID, nil); res.StatusCode != http.StatusNotFound {
		t.Fatalf("an answered ask: %d", res.StatusCode)
	}
	if res, _ := d.do("GET", "/v1/phone/asks/..%2Fetc", nil); res.StatusCode != http.StatusNotFound {
		t.Fatalf("a bad id: %d", res.StatusCode)
	}
}
