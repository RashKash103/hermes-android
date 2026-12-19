package inbox_test

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"os"
	"sync"
	"testing"
	"time"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/fakegateway"
	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/inbox"
	"github.com/RashKash103/hermes-android/bridge/internal/push"
)

type recorder struct {
	mu   sync.Mutex
	sent []push.Payload
}

func (r *recorder) Notify(_ context.Context, p push.Payload) error {
	if err := p.Validate(); err != nil {
		return err
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	r.sent = append(r.sent, p)
	return nil
}

func (r *recorder) wait(t *testing.T, kind push.Kind) push.Payload {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		r.mu.Lock()
		for _, p := range r.sent {
			if p.Kind == kind {
				r.mu.Unlock()
				return p
			}
		}
		r.mu.Unlock()
		time.Sleep(10 * time.Millisecond)
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	t.Fatalf("no %s push; sent %+v", kind, r.sent)
	return push.Payload{}
}

func (r *recorder) count() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return len(r.sent)
}

func start(t *testing.T, opts fakegateway.Options) (*fakegateway.Server, *gateway.Dialer) {
	t.Helper()
	dir, err := os.MkdirTemp("", "inbox")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.RemoveAll(dir) })
	opts.Dir, opts.DeltaDelay = dir, time.Millisecond
	fake, err := fakegateway.Start(opts)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = fake.Close() })
	return fake, &gateway.Dialer{Control: &gateway.Control{SocketPath: fake.SocketPath()}}
}

func watch(t *testing.T, d *gateway.Dialer, r *recorder) *inbox.Watcher {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	w := &inbox.Watcher{Dialer: d, Push: r, Log: slog.New(slog.NewTextHandler(io.Discard, nil)), Retry: 20 * time.Millisecond, NoPluginRetry: 20 * time.Millisecond}
	go w.Run(ctx)
	return w
}

// client is a phone-like gateway connection: it starts turns and answers prompts.
type client struct {
	t  *testing.T
	ws *websocket.Conn
	id int
}

func dial(t *testing.T, ctx context.Context, d *gateway.Dialer) *client {
	t.Helper()
	conn, err := d.Dial(ctx)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.WS.CloseNow() })
	return &client{t: t, ws: conn.WS}
}

func (c *client) call(ctx context.Context, method string, params any) map[string]any {
	c.t.Helper()
	c.id++
	raw, err := gateway.Call(ctx, c.ws, c.id, method, params)
	if err != nil {
		c.t.Fatalf("%s: %v", method, err)
	}
	var out map[string]any
	_ = json.Unmarshal(raw, &out)
	return out
}

func waitFor(t *testing.T, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for !cond() {
		if time.Now().After(deadline) {
			t.Fatal("timed out")
		}
		time.Sleep(10 * time.Millisecond)
	}
}

// A prompt anywhere opens a push, its answer clears it, and the finished turn sends "done":
// IDs only, the same notification id for the prompt and its clearing.
func TestPromptsBecomePushes(t *testing.T) {
	_, d := start(t, fakegateway.Options{})
	r := &recorder{}
	w := watch(t, d, r)
	waitFor(t, func() bool { return w.State() == inbox.Watching })

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c := dial(t, ctx, d)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "clean /approve", "submission_id": "a"})

	asked := r.wait(t, push.KindApproval)
	if asked.SessionID != sid || asked.RequestID == "" || asked.ID != "prompt:"+asked.RequestID {
		t.Fatalf("approval push %+v", asked)
	}
	open := w.Open()
	if len(open) != 1 || open[0].ID != asked.RequestID || open[0].Kind != "approval" || open[0].SessionID != sid {
		t.Fatalf("open %+v", open)
	}
	if p, ok := w.Get(asked.RequestID); !ok || p.Generation == 0 {
		t.Fatalf("get %+v %v", p, ok)
	}

	// The Describer reads what the notification shows from the thread itself.
	detail, err := (&inbox.Describer{Dialer: d}).Describe(ctx, open[0])
	if err != nil {
		t.Fatal(err)
	}
	var payload map[string]any
	_ = json.Unmarshal(detail.Payload, &payload)
	if payload["command"] != "rm -rf build" || payload["prompt_id"] != asked.RequestID {
		t.Fatalf("detail %s", detail.Payload)
	}

	c.call(ctx, "approval.respond", map[string]any{"session_id": sid, "execution_generation": open[0].Generation, "prompt_id": asked.RequestID, "choice": "deny"})
	resolved := r.wait(t, push.KindResolved)
	if resolved.ID != asked.ID || resolved.RequestID != asked.RequestID {
		t.Fatalf("resolved %+v", resolved)
	}
	done := r.wait(t, push.KindDone)
	if done.SessionID != sid {
		t.Fatalf("done %+v", done)
	}
	if len(w.Open()) != 0 {
		t.Fatalf("still open %+v", w.Open())
	}
	if _, err := (&inbox.Describer{Dialer: d}).Describe(ctx, open[0]); !errors.Is(err, inbox.ErrGone) {
		t.Fatalf("describe answered prompt: %v", err)
	}
}

// A bridge that starts while a prompt is already open learns of it from the plugin's list, and a
// failed turn sends "error".
func TestStartsFromTheOpenPromptsAndReportsFailures(t *testing.T) {
	_, d := start(t, fakegateway.Options{})
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c := dial(t, ctx, d)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "which? /clarify", "submission_id": "a"})
	waitFor(t, func() bool {
		snap := c.call(ctx, "session.resume", map[string]any{"session_id": sid, "omit_messages": true})
		prompts, _ := snap["prompts"].([]any)
		return len(prompts) == 1
	})

	r := &recorder{}
	w := watch(t, d, r)
	q := r.wait(t, push.KindQuestion)
	if q.SessionID != sid || len(w.Open()) != 1 || w.Open()[0].Kind != "clarify" {
		t.Fatalf("question %+v open %+v", q, w.Open())
	}

	sid2 := c.call(ctx, "session.create", map[string]any{"source": "gui"})["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid2, "text": "/fail", "submission_id": "b"})
	if e := r.wait(t, push.KindError); e.SessionID != sid2 {
		t.Fatalf("error push %+v", e)
	}
}

// Without the plugin, the watcher says so and sends nothing.
func TestWithoutThePlugin(t *testing.T) {
	_, d := start(t, fakegateway.Options{NoPlugin: true})
	r := &recorder{}
	w := watch(t, d, r)
	waitFor(t, func() bool { return w.State() == inbox.NoPlugin })

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c := dial(t, ctx, d)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "hello", "submission_id": "a"})
	time.Sleep(200 * time.Millisecond)
	if r.count() != 0 || len(w.Open()) != 0 {
		t.Fatalf("sent %d, open %d", r.count(), len(w.Open()))
	}
}

// A gateway restart drops the connection; the watcher comes back and settles what closed meanwhile.
func TestReconnectsAfterARestart(t *testing.T) {
	fake, d := start(t, fakegateway.Options{})
	r := &recorder{}
	w := watch(t, d, r)
	waitFor(t, func() bool { return w.State() == inbox.Watching })
	fake.Restart()
	waitFor(t, func() bool { return w.State() != inbox.Watching })
	waitFor(t, func() bool { return w.State() == inbox.Watching })

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c := dial(t, ctx, d)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "clean /approve", "submission_id": "a"})
	r.wait(t, push.KindApproval)
}
