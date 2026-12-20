package fakegateway

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestProgressDemoMovesThroughItsSteps(t *testing.T) {
	dir := t.TempDir()
	s, err := Start(Options{Dir: dir, DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	sess := s.newSession("tui", "Fix")
	if !s.demoProgress(context.Background(), sess, "/progress", time.Microsecond) {
		t.Fatal("cancelled")
	}
	ref := progressRef("ship-the-fix")
	res, e := s.dispatch(nil, "plugin.hermes-android.progress", json.RawMessage(`{"session_id":"`+sess.id+`"}`))
	if e != nil {
		t.Fatal(e)
	}
	blob, _ := json.Marshal(res)
	var out struct {
		Trackers []struct {
			Ref    string                   `json:"ref"`
			Status string                   `json:"status"`
			Steps  []struct{ State string } `json:"steps"`
		} `json:"trackers"`
	}
	if err := json.Unmarshal(blob, &out); err != nil || len(out.Trackers) != 1 {
		t.Fatalf("got %s", blob)
	}
	got := out.Trackers[0]
	if got.Ref != ref || got.Status != "waiting" || got.Steps[1].State != "done" || got.Steps[2].State != "active" {
		t.Fatalf("tracker %s", blob)
	}
	// Where the plugin keeps it, for the bridge's GET /v1/progress.
	if _, err := os.Stat(filepath.Join(dir, "hermes-android", "progress", ref+".json")); err != nil {
		t.Fatal(err)
	}
	s.demoProgress(context.Background(), sess, "/progress done", time.Microsecond)
	res, _ = s.dispatch(nil, "plugin.hermes-android.progress", json.RawMessage(`{"ref":"`+ref+`"}`))
	blob, _ = json.Marshal(res)
	_ = json.Unmarshal(blob, &out)
	if out.Trackers[0].Status != "done" {
		t.Fatalf("after done %s", blob)
	}
}
