package api_test

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"
)

// pendingMemory stages writes by running turns with /remember, as Hermes would with the gate on.
func (e *env) remember(t *testing.T, d *device, what ...string) {
	t.Helper()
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
	for i, w := range what {
		if r := c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "note this /remember " + w, "submission_id": "s" + string(rune('a'+i))}); r["error"] != nil {
			t.Fatal(r)
		}
		c.waitEvent(ctx, "message.complete")
	}
}

type pendingWrite struct {
	ID     string `json:"id"`
	Target string `json:"target"`
	Ops    []struct {
		Action  string `json:"action"`
		Content string `json:"content"`
	} `json:"ops"`
}

func (d *device) pending(t *testing.T) []pendingWrite {
	t.Helper()
	res, body := d.do("GET", "/v1/memory/pending", nil)
	if res.StatusCode != http.StatusOK {
		t.Fatalf("list: %d %s", res.StatusCode, body)
	}
	var out struct {
		Writes []pendingWrite `json:"writes"`
	}
	if err := json.Unmarshal(body, &out); err != nil {
		t.Fatal(err)
	}
	return out.Writes
}

func TestPendingMemoryWrites(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	if got := d.pending(t); len(got) != 0 {
		t.Fatalf("pending before any: %v", got)
	}
	e.remember(t, d, "Flies out of LIS", "Allergic to cats", "conflict here")
	got := d.pending(t)
	if len(got) != 3 || got[0].Ops[0].Content != "Flies out of LIS" || got[0].Target != "user" || got[0].Ops[0].Action != "add" {
		t.Fatalf("pending: %+v", got)
	}
	approve := "/v1/memory/pending/" + got[0].ID + "/approve"

	// Approving needs the approval key.
	if res, body := d.do("POST", approve, map[string]any{}); res.StatusCode != http.StatusForbidden {
		t.Fatalf("approve with the device key: %d %s", res.StatusCode, body)
	}
	if res, body := d.doApproval("POST", approve, map[string]any{}); res.StatusCode != http.StatusOK {
		t.Fatalf("approve: %d %s", res.StatusCode, body)
	}
	if mem := e.fake.Remembered(); len(mem) != 1 || mem[0] != "Flies out of LIS" {
		t.Fatalf("memory after approve: %v", mem)
	}
	// Again: it's gone.
	if res, _ := d.doApproval("POST", approve, map[string]any{}); res.StatusCode != http.StatusNotFound {
		t.Fatalf("approve twice: %d", res.StatusCode)
	}

	// Rejecting takes any key and writes nothing.
	if res, body := d.do("POST", "/v1/memory/pending/"+got[1].ID+"/reject", map[string]any{}); res.StatusCode != http.StatusOK {
		t.Fatalf("reject: %d %s", res.StatusCode, body)
	}
	// Hermes refusing one whose entry changed is a stale conflict, with its reason alone.
	res, body := d.doApproval("POST", "/v1/memory/pending/"+got[2].ID+"/approve", map[string]any{})
	if res.StatusCode != http.StatusConflict || !strings.Contains(string(body), `"error":"stale"`) ||
		!strings.Contains(string(body), "Entry changed since") || strings.Contains(string(body), "Approved 0") {
		t.Fatalf("failed approve: %d %s", res.StatusCode, body)
	}
	if left := d.pending(t); len(left) != 1 || left[0].ID != got[2].ID {
		t.Fatalf("left: %+v", left)
	}
	if mem := e.fake.Remembered(); len(mem) != 1 {
		t.Fatalf("memory: %v", mem)
	}

	// "all" and anything that isn't an id never reach Hermes.
	for _, id := range []string{"all", "..%2Fx", "ABC"} {
		if res, _ := d.doApproval("POST", "/v1/memory/pending/"+id+"/approve", map[string]any{}); res.StatusCode != http.StatusNotFound {
			t.Fatalf("approve %q: %d", id, res.StatusCode)
		}
	}

	log, err := e.store.AuditLog(context.Background(), 10)
	if err != nil {
		t.Fatal(err)
	}
	var actions []string
	for _, a := range log {
		actions = append(actions, a.Action)
	}
	// Newest first: the refused approve, the reject, the approve. A write already gone logs nothing.
	if got := strings.Join(actions, " "); got != "memory.approve memory.reject memory.approve" {
		t.Fatalf("audit: %s", got)
	}
	if !strings.Contains(log[len(log)-1].Detail, "Flies out of LIS") {
		t.Fatalf("audit detail: %q", log[len(log)-1].Detail)
	}
}
