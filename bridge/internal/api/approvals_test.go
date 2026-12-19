package api_test

import (
	"context"
	"strings"
	"testing"
	"time"
)

// The whole approval path: the card's answer, signed with the approval key, reaches Hermes on
// the bridge's own connection, the turn goes on, and the audit log keeps what was approved.
func TestApprovalAnsweredWithTheApprovalKey(t *testing.T) {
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
	p := c.waitEvent(ctx, "approval.request")["payload"].(map[string]any)
	path := "/v1/requests/" + p["prompt_id"].(string) + "/respond"
	body := map[string]any{"session_id": sid, "execution_generation": p["execution_generation"], "choice": "once", "command": "rm -rf build"}

	// The device key, which needs no biometrics, can't answer.
	if resp, b := d.do("POST", path, body); resp.StatusCode != 403 || !strings.Contains(string(b), "approval_key_required") {
		t.Fatalf("device key: %d %s", resp.StatusCode, b)
	}
	for _, bad := range []map[string]any{
		{"session_id": sid, "execution_generation": p["execution_generation"], "choice": "yolo", "command": "x"},
		{"session_id": sid, "choice": "once", "command": "x"},
		{"session_id": sid, "execution_generation": p["execution_generation"], "choice": "once", "command": "x", "extra": 1},
	} {
		if resp, b := d.doApproval("POST", path, bad); resp.StatusCode != 400 {
			t.Fatalf("%v: %d %s", bad, resp.StatusCode, b)
		}
	}
	if resp, b := d.doApproval("POST", path, body); resp.StatusCode != 204 {
		t.Fatalf("approve: %d %s", resp.StatusCode, b)
	}
	c.waitEvent(ctx, "approval.settled")
	c.waitEvent(ctx, "message.complete")
	if resp, b := d.doApproval("POST", path, body); resp.StatusCode != 409 || !strings.Contains(string(b), "already_resolved") {
		t.Fatalf("second answer: %d %s", resp.StatusCode, b)
	}
	log, _ := e.store.AuditLog(ctx, 10)
	var answered bool
	for _, l := range log {
		answered = answered || (l.Action == "approval.once" && strings.Contains(l.Detail, "answered\nrm -rf build") && l.DeviceID == d.id)
	}
	if !answered {
		t.Fatalf("audit: %+v", log)
	}
}
