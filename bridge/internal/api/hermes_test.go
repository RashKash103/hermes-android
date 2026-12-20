package api_test

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"net/http"
	"strings"
	"testing"
)

func soulSHA(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

// Edits to Hermes' soul, memory and curator: only the approval key signs them, the bridge
// audits each with its outcome, and Hermes' refusals come back as conflicts.
func TestHermesEdits(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	soul := e.fake.Soul()
	save := map[string]any{"text": "Be brief.", "base": soulSHA(soul)}

	edits := []struct {
		method, path string
		body         any
	}{
		{"PUT", "/v1/hermes/soul", save},
		{"POST", "/v1/hermes/memory/edit", map[string]any{"id": "memory:memory:0:c3d4", "content": "Video games: PC and Switch."}},
		{"POST", "/v1/hermes/memory/forget", map[string]any{"id": "memory:profile:0:a1b2"}},
		{"POST", "/v1/hermes/curator", map[string]any{"paused": true}},
	}
	for _, ed := range edits {
		if res, body := d.do(ed.method, ed.path, ed.body); res.StatusCode != http.StatusForbidden {
			t.Fatalf("%s with the device key: %d %s", ed.path, res.StatusCode, body)
		}
	}
	if e.fake.Soul() != soul || e.fake.CuratorPaused() {
		t.Fatal("an edit signed with the device key changed something")
	}
	for _, ed := range edits {
		if res, body := d.doApproval(ed.method, ed.path, ed.body); res.StatusCode != http.StatusOK {
			t.Fatalf("%s: %d %s", ed.path, res.StatusCode, body)
		}
	}
	if got := e.fake.Soul(); got != "Be brief." {
		t.Fatalf("soul: %q", got)
	}
	if got, _ := e.fake.Learned("memory:memory:0:c3d4"); got != "Video games: PC and Switch." {
		t.Fatalf("edited memory: %q", got)
	}
	if _, ok := e.fake.Learned("memory:profile:0:a1b2"); ok {
		t.Fatal("forgotten memory still there")
	}
	if !e.fake.CuratorPaused() {
		t.Fatal("curator not paused")
	}

	// The old base names a soul that's gone: nothing is overwritten.
	if res, body := d.doApproval("PUT", "/v1/hermes/soul", map[string]any{"text": "Ramble.", "base": soulSHA(soul)}); res.StatusCode != http.StatusConflict || !strings.Contains(string(body), `"stale"`) {
		t.Fatalf("stale soul: %d %s", res.StatusCode, body)
	}
	if e.fake.Soul() != "Be brief." {
		t.Fatal("a stale save overwrote the soul")
	}
	// Forgetting it again: Hermes no longer has it, so the phone reloads.
	if res, body := d.doApproval("POST", "/v1/hermes/memory/forget", map[string]any{"id": "memory:profile:0:a1b2"}); res.StatusCode != http.StatusConflict {
		t.Fatalf("forget twice: %d %s", res.StatusCode, body)
	}

	// Not a memory entry, or not a well-formed request: refused before Hermes is asked.
	for _, bad := range []struct {
		method, path string
		body         any
	}{
		{"POST", "/v1/hermes/memory/edit", map[string]any{"id": "release-tracker", "content": "x"}},
		{"POST", "/v1/hermes/memory/forget", map[string]any{"id": "memory:memory:0:zz"}},
		{"POST", "/v1/hermes/memory/edit", map[string]any{"id": "memory:memory:0:c3d4", "content": "  "}},
		{"POST", "/v1/hermes/memory/edit", map[string]any{"id": "memory:memory:0:c3d4", "content": strings.Repeat("x", 9000)}},
		{"PUT", "/v1/hermes/soul", map[string]any{"text": strings.Repeat("é", 32<<10+1), "base": soulSHA("Be brief.")}},
		{"PUT", "/v1/hermes/soul", map[string]any{"text": "x"}},
		{"POST", "/v1/hermes/curator", map[string]any{}},
		{"POST", "/v1/hermes/curator", map[string]any{"paused": true, "run": true}},
	} {
		if res, body := d.doApproval(bad.method, bad.path, bad.body); res.StatusCode != http.StatusBadRequest {
			t.Fatalf("%s %v: %d %s", bad.path, bad.body, res.StatusCode, body)
		}
	}

	log, err := e.store.AuditLog(context.Background(), 10)
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for _, a := range log {
		got = append(got, a.Action+" "+strings.SplitN(a.Detail, "\n", 2)[0])
	}
	want := "hermes.memory.forget stale|hermes.soul stale|hermes.curator done|" +
		"hermes.memory.forget done|hermes.memory.edit done|hermes.soul done"
	if strings.Join(got, "|") != want {
		t.Fatalf("audit:\n%s\nwant\n%s", strings.Join(got, "|"), want)
	}
}
