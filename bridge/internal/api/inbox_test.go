package api_test

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"
)

// The inbox lists prompts open in any thread, by ID, and one request carries Hermes' payload.
func TestInboxListsOpenPrompts(t *testing.T) {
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
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "clean /approve", "submission_id": "a"})
	promptID := c.waitEvent(ctx, "approval.request")["payload"].(map[string]any)["prompt_id"].(string)

	var list struct {
		Requests []map[string]any `json:"requests"`
		State    string           `json:"state"`
	}
	deadline := time.Now().Add(5 * time.Second)
	for len(list.Requests) == 0 && time.Now().Before(deadline) {
		resp, b := d.do("GET", "/v1/inbox", nil)
		if resp.StatusCode != 200 {
			t.Fatalf("inbox: %d %s", resp.StatusCode, b)
		}
		_ = json.Unmarshal(b, &list)
		time.Sleep(20 * time.Millisecond)
	}
	if len(list.Requests) != 1 || list.State != "watching" {
		t.Fatalf("inbox %+v", list)
	}
	r := list.Requests[0]
	if r["id"] != promptID || r["session_id"] != sid || r["kind"] != "approval" || r["opened_at"] == nil {
		t.Fatalf("request %+v", r)
	}
	// The list itself carries no prompt text.
	if raw, _ := json.Marshal(list); strings.Contains(string(raw), "rm -rf") {
		t.Fatalf("inbox carries text: %s", raw)
	}

	resp, b := d.do("GET", "/v1/requests/"+promptID, nil)
	if resp.StatusCode != 200 || !strings.Contains(string(b), `"command":"rm -rf build"`) {
		t.Fatalf("request: %d %s", resp.StatusCode, b)
	}
	if resp, _ := d.do("GET", "/v1/requests/nope", nil); resp.StatusCode != 404 {
		t.Fatalf("unknown request: %d", resp.StatusCode)
	}
	// Signed requests only.
	resp, err = http.Get(e.server.URL + "/v1/inbox")
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != 401 {
		t.Fatalf("unsigned: %d", resp.StatusCode)
	}
}
