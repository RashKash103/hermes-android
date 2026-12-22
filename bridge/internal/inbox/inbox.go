// Package inbox follows the prompts open on the gateway, across every thread, and turns them
// into ID-only pushes.
//
// The hermes-android Hermes plugin (hermes-plugin/hermes-android) is the source: it broadcasts
// plugin.hermes-android.prompt.opened / prompt.settled / turn.ended to every client of the
// gateway, and lists the prompts open now with plugin.hermes-android.prompts. The watcher holds
// one gateway connection for that, separate from the phones' proxied ones, and reads nothing but
// IDs from it. Without the plugin the inbox stays empty and no push is sent; the bridge says so
// in its log and keeps checking.
package inbox

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/push"
)

const (
	eventPrefix   = "plugin.hermes-android."
	promptsMethod = "plugin.hermes-android.prompts"
	// maxOpen bounds the table, as the plugin bounds its own.
	maxOpen = 512
)

// Prompt is one prompt waiting for a person.
type Prompt struct {
	ID         string    `json:"id"`
	SessionID  string    `json:"session_id"`
	Kind       string    `json:"kind"` // approval, clarify, sudo, secret, vault.*
	Generation int64     `json:"execution_generation"`
	OpenedAt   time.Time `json:"opened_at"`
}

// Notifier sends one push. *push.Dispatcher is one.
type Notifier interface {
	Notify(ctx context.Context, p push.Payload) error
}

// Dialer opens a gateway connection. *gateway.Dialer is one.
type Dialer interface {
	Dial(ctx context.Context) (*gateway.Conn, error)
}

// State is how the watcher is doing, for the health endpoint and logs.
type State string

const (
	Connecting State = "connecting"
	Watching   State = "watching"
	NoPlugin   State = "no_plugin"
)

// Watcher keeps the table of open prompts and sends pushes as it changes.
type Watcher struct {
	Dialer Dialer
	Push   Notifier // nil: keep the table, send nothing
	Log    *slog.Logger
	// Retry is the pause before reconnecting; NoPluginRetry the pause before asking again for a
	// plugin that was missing. Defaults 5 s and 5 min.
	Retry, NoPluginRetry time.Duration
	// ProgressEvery is the least time between two pushes for one progress tracker while its status
	// stays the same (default 20 s); the latest change still goes once it's up.
	ProgressEvery time.Duration

	mu       sync.Mutex
	open     map[string]Prompt
	state    State
	sends    chan push.Payload
	progress map[string]*progressPush
}

// progressPush is when a tracker was last pushed, with what status, and a change held back.
type progressPush struct {
	at      time.Time
	status  string
	pending *push.Payload
}

// Run watches until ctx ends.
func (w *Watcher) Run(ctx context.Context) {
	w.init()
	go w.sender(ctx)
	for ctx.Err() == nil {
		err := w.watch(ctx)
		pause := w.Retry
		if pause == 0 {
			pause = 5 * time.Second
		}
		if errors.Is(err, errNoPlugin) {
			if w.setState(NoPlugin) != NoPlugin {
				w.Log.Warn("the hermes-android plugin is not installed in Hermes: no inbox or push; see docs/deploy.md")
			}
			pause = w.NoPluginRetry
			if pause == 0 {
				pause = 5 * time.Minute
			}
		} else if ctx.Err() == nil {
			w.setState(Connecting)
			w.Log.Info("inbox watcher reconnecting", "err", err)
		}
		select {
		case <-ctx.Done():
		case <-time.After(pause):
		}
	}
}

// Open lists the open prompts, oldest first.
func (w *Watcher) Open() []Prompt {
	w.mu.Lock()
	defer w.mu.Unlock()
	out := make([]Prompt, 0, len(w.open))
	for _, p := range w.open {
		out = append(out, p)
	}
	sort.Slice(out, func(i, j int) bool {
		if !out[i].OpenedAt.Equal(out[j].OpenedAt) {
			return out[i].OpenedAt.Before(out[j].OpenedAt)
		}
		return out[i].ID < out[j].ID
	})
	return out
}

// ApprovalOpen reports whether an approval is open in a session.
func (w *Watcher) ApprovalOpen(sessionID string) bool {
	w.mu.Lock()
	defer w.mu.Unlock()
	for _, p := range w.open {
		if p.SessionID == sessionID && p.Kind == "approval" {
			return true
		}
	}
	return false
}

// Get returns one open prompt.
func (w *Watcher) Get(id string) (Prompt, bool) {
	w.mu.Lock()
	defer w.mu.Unlock()
	p, ok := w.open[id]
	return p, ok
}

// State reports how the watcher is doing.
func (w *Watcher) State() State {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.state == "" {
		return Connecting
	}
	return w.state
}

var errNoPlugin = errors.New("hermes-android plugin missing")

func (w *Watcher) init() {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.open == nil {
		w.open = map[string]Prompt{}
	}
	if w.sends == nil {
		w.sends = make(chan push.Payload, 256)
	}
}

func (w *Watcher) setState(s State) State {
	w.mu.Lock()
	defer w.mu.Unlock()
	old := w.state
	w.state = s
	return old
}

// watch runs one connection: ask for the open prompts, then follow the plugin's events. The
// request goes out first and events are handled while its answer is awaited, so nothing that
// happens in between is lost.
func (w *Watcher) watch(ctx context.Context) error {
	conn, err := w.Dialer.Dial(ctx)
	if err != nil {
		return err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "bye")
	req, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": 1, "method": promptsMethod, "params": map[string]any{}})
	if err := conn.WS.Write(ctx, websocket.MessageText, req); err != nil {
		return err
	}
	// Events that arrive before the list are applied to it afterwards.
	var early []gateway.EventParams
	listed := false
	for {
		_, msg, err := conn.WS.Read(ctx)
		if err != nil {
			return err
		}
		var f gateway.Frame
		if json.Unmarshal(msg, &f) != nil {
			continue
		}
		if !listed && f.Method == "" && string(f.ID) == "1" {
			if f.Error != nil {
				if f.Error.Code == -32601 || strings.Contains(f.Error.Message, "not found") || strings.Contains(f.Error.Message, "unknown") {
					return errNoPlugin
				}
				return f.Error
			}
			var res struct {
				Prompts []wirePrompt `json:"prompts"`
			}
			if err := json.Unmarshal(f.Result, &res); err != nil {
				return err
			}
			w.reconcile(res.Prompts)
			listed = true
			w.setState(Watching)
			w.Log.Info("inbox watcher following Hermes", "open", len(res.Prompts))
			for _, e := range early {
				w.event(e)
			}
			early = nil
			continue
		}
		if f.Method != "event" {
			continue
		}
		var e gateway.EventParams
		if json.Unmarshal(f.Params, &e) != nil || !strings.HasPrefix(e.Type, eventPrefix) {
			continue
		}
		if !listed {
			early = append(early, e)
			continue
		}
		w.event(e)
	}
}

// wirePrompt is the plugin's form: opened_at in Unix seconds.
type wirePrompt struct {
	SessionID  string  `json:"session_id"`
	PromptID   string  `json:"prompt_id"`
	Kind       string  `json:"kind"`
	Generation int64   `json:"execution_generation"`
	OpenedAt   float64 `json:"opened_at"`
}

func (p wirePrompt) prompt() (Prompt, bool) {
	if !ident(p.SessionID) || !ident(p.PromptID) || !ident(p.Kind) {
		return Prompt{}, false
	}
	at := time.Now()
	if p.OpenedAt > 0 {
		at = time.UnixMilli(int64(p.OpenedAt * 1000))
	}
	return Prompt{ID: p.PromptID, SessionID: p.SessionID, Kind: p.Kind, Generation: p.Generation, OpenedAt: at.UTC()}, true
}

func ident(s string) bool { return s != "" && len(s) <= 256 }

// reconcile replaces the table with Hermes' list: new prompts are pushed, gone ones cleared.
func (w *Watcher) reconcile(list []wirePrompt) {
	next := map[string]Prompt{}
	for _, wp := range list {
		if p, ok := wp.prompt(); ok && len(next) < maxOpen {
			next[p.ID] = p
		}
	}
	w.mu.Lock()
	var opened []Prompt
	var settled []Prompt
	for id, p := range next {
		if _, known := w.open[id]; !known {
			opened = append(opened, p)
		}
	}
	for id, p := range w.open {
		if _, still := next[id]; !still {
			settled = append(settled, p)
		}
	}
	w.open = next
	w.mu.Unlock()
	for _, p := range opened {
		w.send(promptPayload(p))
	}
	for _, p := range settled {
		w.send(resolvedPayload(p.ID))
	}
}

func (w *Watcher) event(e gateway.EventParams) {
	switch strings.TrimPrefix(e.Type, eventPrefix) {
	case "prompt.opened":
		var wp wirePrompt
		p, ok := Prompt{}, json.Unmarshal(e.Payload, &wp) == nil
		if ok {
			p, ok = wp.prompt()
		}
		if !ok {
			return
		}
		w.mu.Lock()
		_, known := w.open[p.ID]
		if !known && len(w.open) >= maxOpen {
			w.mu.Unlock()
			return
		}
		w.open[p.ID] = p
		w.mu.Unlock()
		if !known {
			w.Log.Info("prompt opened", "session", p.SessionID, "prompt", p.ID, "kind", p.Kind)
			w.send(promptPayload(p))
		}
	case "prompt.settled":
		var v struct {
			PromptID string `json:"prompt_id"`
		}
		if json.Unmarshal(e.Payload, &v) != nil || !ident(v.PromptID) {
			return
		}
		w.mu.Lock()
		_, known := w.open[v.PromptID]
		delete(w.open, v.PromptID)
		w.mu.Unlock()
		if known {
			w.Log.Info("prompt settled", "prompt", v.PromptID)
			w.send(resolvedPayload(v.PromptID))
		}
	case "progress.updated":
		var v struct {
			Ref       string `json:"ref"`
			SessionID string `json:"session_id"`
			Status    string `json:"status"`
		}
		if json.Unmarshal(e.Payload, &v) != nil || !progressRef.MatchString(v.Ref) {
			return
		}
		p := push.Payload{V: push.Version, Kind: push.KindProgress, ID: "progress:" + v.Ref, Ref: v.Ref}
		if ident(v.SessionID) {
			p.SessionID = v.SessionID
		}
		w.progressChanged(p, v.Status)
	case "phone.ask":
		// A routine asks a phone for something; the phone reads what through the bridge.
		var v struct {
			ID string `json:"id"`
		}
		if json.Unmarshal(e.Payload, &v) != nil || !progressRef.MatchString(v.ID) {
			return
		}
		w.Log.Info("phone asked", "ask", v.ID)
		w.send(push.Payload{V: push.Version, Kind: push.KindPhone, ID: "phone:" + v.ID, RequestID: v.ID})
	case "turn.ended":
		var v struct {
			SessionID string `json:"session_id"`
			TurnID    string `json:"turn_id"`
			Outcome   string `json:"outcome"`
		}
		if json.Unmarshal(e.Payload, &v) != nil || !ident(v.SessionID) {
			return
		}
		kind := push.KindDone
		switch v.Outcome {
		case "error":
			kind = push.KindError
		case "silent":
			// A scheduled run with nothing to say: Hermes delivers it nowhere, and neither do we.
			w.Log.Info("turn ended silently", "session", v.SessionID)
			return
		}
		id := "turn:" + v.SessionID
		if ident(v.TurnID) {
			id = "turn:" + v.TurnID
		}
		w.Log.Info("turn ended", "session", v.SessionID, "outcome", kind)
		w.send(push.Payload{V: push.Version, Kind: kind, ID: clip(id), SessionID: v.SessionID})
	}
}

func promptPayload(p Prompt) push.Payload {
	kind := push.KindQuestion
	if p.Kind == "approval" {
		kind = push.KindApproval
	}
	return push.Payload{V: push.Version, Kind: kind, ID: clip("prompt:" + p.ID), RequestID: p.ID, SessionID: p.SessionID}
}

// resolvedPayload carries the same notification id as the prompt's, so it replaces it.
func resolvedPayload(id string) push.Payload {
	return push.Payload{V: push.Version, Kind: push.KindResolved, ID: clip("prompt:" + id), RequestID: id}
}

var progressRef = regexp.MustCompile(`^[0-9a-f]{16}$`)

// progressChanged pushes a tracker's change: at once when its status changed or it's been a
// while, else once ProgressEvery is up, carrying the latest. Phones show only trackers pinned there.
func (w *Watcher) progressChanged(p push.Payload, status string) {
	every := w.ProgressEvery
	if every == 0 {
		every = 20 * time.Second
	}
	now := time.Now()
	w.mu.Lock()
	if w.progress == nil {
		w.progress = map[string]*progressPush{}
	}
	last := w.progress[p.Ref]
	if last != nil && last.status == status && now.Sub(last.at) < every {
		held := last.pending != nil
		last.pending = &p
		wait := every - now.Sub(last.at)
		w.mu.Unlock()
		if !held {
			time.AfterFunc(wait, func() { w.flushProgress(p.Ref) })
		}
		return
	}
	if len(w.progress) >= maxOpen {
		clear(w.progress)
	}
	w.progress[p.Ref] = &progressPush{at: now, status: status}
	w.mu.Unlock()
	w.send(p)
}

func (w *Watcher) flushProgress(ref string) {
	w.mu.Lock()
	last := w.progress[ref]
	if last == nil || last.pending == nil {
		w.mu.Unlock()
		return
	}
	p := *last.pending
	last.pending = nil
	last.at = time.Now()
	w.mu.Unlock()
	w.send(p)
}

func clip(id string) string {
	if len(id) > 128 {
		return id[:128]
	}
	return id
}

// send queues a push; a full queue drops it rather than stall the watcher.
func (w *Watcher) send(p push.Payload) {
	if w.Push == nil {
		return
	}
	select {
	case w.sends <- p:
	default:
		w.Log.Warn("push queue full, dropping", "kind", p.Kind)
	}
}

func (w *Watcher) sender(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case p := <-w.sends:
			sctx, cancel := context.WithTimeout(ctx, 30*time.Second)
			if err := w.Push.Notify(sctx, p); err != nil {
				w.Log.Warn("push failed", "kind", p.Kind, "err", err)
			}
			cancel()
		}
	}
}
