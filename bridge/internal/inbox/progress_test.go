package inbox

import (
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"testing"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/push"
)

type nopNotifier struct{}

func (nopNotifier) Notify(context.Context, push.Payload) error { return nil }

func progressEvent(ref, status string) gateway.EventParams {
	raw, _ := json.Marshal(map[string]any{"ref": ref, "session_id": "s1", "status": status})
	return gateway.EventParams{Type: "plugin.hermes-android.progress.updated", Payload: raw}
}

func drain(w *Watcher) []push.Payload {
	var out []push.Payload
	for {
		select {
		case p := <-w.sends:
			out = append(out, p)
		default:
			return out
		}
	}
}

// A tracker's changes push by ref only, at most one per interval while its status holds, and the
// last change held back still goes once the interval is up.
func TestProgressPushesAreRefsAndPaced(t *testing.T) {
	w := &Watcher{Push: nopNotifier{}, Log: slog.New(slog.NewTextHandler(io.Discard, nil)), ProgressEvery: 150 * time.Millisecond}
	w.init()
	ref := "0123456789abcdef"
	w.event(progressEvent(ref, "running"))
	w.event(progressEvent(ref, "running"))
	w.event(progressEvent(ref, "running"))
	got := drain(w)
	if len(got) != 1 || got[0].Kind != push.KindProgress || got[0].Ref != ref || got[0].SessionID != "s1" || got[0].ID != "progress:"+ref {
		t.Fatalf("first change: %+v", got)
	}
	if err := got[0].Validate(); err != nil {
		t.Fatal(err)
	}
	// A new status goes at once.
	w.event(progressEvent(ref, "waiting"))
	if got := drain(w); len(got) != 1 {
		t.Fatalf("status change: %+v", got)
	}
	w.event(progressEvent(ref, "waiting"))
	time.Sleep(300 * time.Millisecond)
	if got := drain(w); len(got) != 1 {
		t.Fatalf("held-back change: %+v", got)
	}
	// A ref that isn't one is dropped.
	w.event(progressEvent("Ship it", "running"))
	if got := drain(w); len(got) != 0 {
		t.Fatalf("bad ref pushed: %+v", got)
	}
}
