package fakegateway

import (
	"encoding/json"
	"testing"
	"time"
)

// The plugin's temporary threads: set_temporary marks one, thread_flags says so, and
// end_temporary deletes only a marked thread.
func TestTemporaryThreads(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	call := func(method string, params any) map[string]any {
		t.Helper()
		raw, _ := json.Marshal(params)
		res, e := s.dispatch(nil, method, raw)
		if e != nil {
			t.Fatal(e)
		}
		blob, _ := json.Marshal(res)
		var out map[string]any
		_ = json.Unmarshal(blob, &out)
		return out
	}
	tmp := s.CreateSession("gui", "One-off", "what's 2+2")
	kept := s.CreateSession("gui", "Kept", "plan it")

	call("plugin.hermes-android.set_temporary", map[string]any{"session_id": tmp})
	flags := call("plugin.hermes-android.thread_flags", map[string]any{"session_ids": []string{tmp, kept}})["flags"].(map[string]any)
	if flags[tmp].(map[string]any)["temporary"] != true || flags[kept].(map[string]any)["temporary"] != nil {
		t.Fatalf("flags = %v", flags)
	}
	if out := call("plugin.hermes-android.end_temporary", map[string]any{"session_id": kept}); out["reason"] != "not_temporary" {
		t.Fatalf("ending a kept thread = %v", out)
	}
	if out := call("plugin.hermes-android.end_temporary", map[string]any{"session_id": tmp}); out["deleted"] != tmp {
		t.Fatalf("end = %v", out)
	}
	flags = call("plugin.hermes-android.thread_flags", map[string]any{"session_ids": []string{tmp, kept}})["flags"].(map[string]any)
	if _, ok := flags[tmp]; ok {
		t.Fatalf("the temporary thread is still there: %v", flags)
	}
	if _, ok := flags[kept]; !ok {
		t.Fatalf("the kept thread went: %v", flags)
	}
	// Gone already: it's forgotten, as temporary.py forgets it, which the app takes as done.
	if out := call("plugin.hermes-android.end_temporary", map[string]any{"session_id": tmp}); out["reason"] != "not_temporary" {
		t.Fatalf("end again = %v", out)
	}
	// A new thread is marked before its first message, so before there's a session for it.
	call("plugin.hermes-android.set_temporary", map[string]any{"session_id": "sess_new"})
	if out := call("plugin.hermes-android.end_temporary", map[string]any{"session_id": "sess_new"}); out["deleted"] != "sess_new" {
		t.Fatalf("end before any message = %v", out)
	}
}
