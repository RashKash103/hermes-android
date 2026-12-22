package fakegateway

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

// The thread actions the app sends as session.mutate: the sidebar's hidden and unread flags, as
// the plugin's thread_flags reads them back, then compress and reset.
func TestThreadFlagsCompressAndReset(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	call := func(method string, params any) (map[string]any, *rpcError) {
		t.Helper()
		raw, _ := json.Marshal(params)
		res, e := s.dispatch(nil, method, raw)
		blob, _ := json.Marshal(res)
		var out map[string]any
		_ = json.Unmarshal(blob, &out)
		return out, e
	}
	mutate := func(id, op string, payload map[string]any) (map[string]any, *rpcError) {
		t.Helper()
		s.mu.Lock()
		rev, gen := s.sessions[id].revision, s.sessions[id].generation
		s.mu.Unlock()
		return call("session.mutate", map[string]any{"session_id": id, "expected_revision": rev, "expected_generation": gen,
			"operation": op, "payload": payload})
	}
	listed := func(includeHidden bool) []string {
		t.Helper()
		out, e := call("session.list", map[string]any{"scope": "stored", "picker": true, "include_hidden": includeHidden})
		if e != nil {
			t.Fatal(e)
		}
		var ids []string
		for _, r := range out["sessions"].([]any) {
			ids = append(ids, r.(map[string]any)["session_id"].(string))
		}
		return ids
	}
	flags := func(ids ...string) map[string]any {
		t.Helper()
		out, e := call("plugin.hermes-android.thread_flags", map[string]any{"session_ids": ids})
		if e != nil {
			t.Fatal(e)
		}
		return out["flags"].(map[string]any)
	}

	a := s.CreateSession("gui", "Garden", "one", "two", "three", "four", "five", "six")
	b := s.CreateSession("gui", "Trip", "plan it")

	// Hidden: out of the plain listing, still in include_hidden's, and said so by thread_flags.
	if _, e := mutate(b, "sidebar", map[string]any{"hidden": true}); e != nil {
		t.Fatal(e)
	}
	if ids := listed(false); strings.Contains(strings.Join(ids, " "), b) {
		t.Errorf("hidden %s is listed: %v", b, ids)
	}
	if ids := listed(true); !strings.Contains(strings.Join(ids, " "), b) {
		t.Errorf("include_hidden leaves out %s: %v", b, ids)
	}
	// Unread is Hermes' watermark: never tracked reads as read; marked unread until marked read.
	f := flags(a, b, "gone")
	if f[a].(map[string]any)["unread"] != false || f[b].(map[string]any)["hidden"] != true || f["gone"] != nil {
		t.Errorf("thread_flags: %v", f)
	}
	if _, e := mutate(a, "sidebar", map[string]any{"unread": true}); e != nil {
		t.Fatal(e)
	}
	if f := flags(a); f[a].(map[string]any)["unread"] != true {
		t.Errorf("marked unread, thread_flags says %v", f)
	}
	if _, e := mutate(a, "sidebar", map[string]any{"unread": false}); e != nil {
		t.Fatal(e)
	}
	if f := flags(a); f[a].(map[string]any)["unread"] != false {
		t.Errorf("marked read, thread_flags says %v", f)
	}

	// Compress: the report Hermes gives, sizes before and after; a short thread is a no-op.
	out, e := mutate(a, "compress", map[string]any{})
	if e != nil {
		t.Fatal(e)
	}
	sum := out["summary"].(map[string]any)
	if sum["noop"] != false || !strings.HasPrefix(sum["headline"].(string), "Compressed: ") || !strings.Contains(sum["token_line"].(string), "→") {
		t.Errorf("compress summary: %v", sum)
	}
	if out, _ := mutate(b, "compress", map[string]any{}); out["summary"].(map[string]any)["noop"] != true {
		t.Errorf("a short thread's compress: %v", out)
	}
	if _, e := mutate(a, "compress", map[string]any{"focus": "x"}); e == nil {
		t.Error("compress took a payload")
	}

	// Reset: the thread stays, its conversation is gone.
	if _, e := mutate(a, "reset", map[string]any{}); e != nil {
		t.Fatal(e)
	}
	s.mu.Lock()
	n := len(s.sessions[a].messages)
	s.mu.Unlock()
	if n != 0 {
		t.Errorf("reset kept %d messages", n)
	}
}
