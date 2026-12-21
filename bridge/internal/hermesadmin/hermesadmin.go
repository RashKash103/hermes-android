// Package hermesadmin makes the edits to what Hermes is and knows that the phone signs with its
// approval key: its soul, a learned memory entry, the skill curator's pause. Each goes through a
// hermes-android plugin call that only the bridge makes; the WebSocket proxy never passes them.
package hermesadmin

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

// The plugin's edit calls (internal/hermesplugin/hermes-android admin.py).
const (
	SoulWriteMethod    = "plugin.hermes-android.soul_write"
	MemoryChangeMethod = "plugin.hermes-android.memory_change"
	CuratorPauseMethod = "plugin.hermes-android.curator_pause"
)

// ErrStale is an edit to something that changed since the phone read it.
var ErrStale = errors.New("it changed since it was read")

// RefusedError is Hermes declining an edit, with its reason.
type RefusedError struct{ Reason string }

func (e *RefusedError) Error() string { return "hermes refused: " + e.Reason }

// Client calls the plugin over a fresh gateway socket per edit.
type Client struct {
	Dialer *gateway.Dialer
}

// SaveSoul replaces SOUL.md with text, if its sha256 is still base.
func (c *Client) SaveSoul(ctx context.Context, text, base string) error {
	return c.call(ctx, SoulWriteMethod, map[string]any{"text": text, "base": base})
}

// ChangeMemory rewrites the memory entry id to content, or forgets it when content is nil.
func (c *Client) ChangeMemory(ctx context.Context, id string, content *string) error {
	params := map[string]any{"id": id}
	if content != nil {
		params["content"] = *content
	}
	return c.call(ctx, MemoryChangeMethod, params)
}

// PauseCurator pauses or resumes the skill curator.
func (c *Client) PauseCurator(ctx context.Context, paused bool) error {
	return c.call(ctx, CuratorPauseMethod, map[string]any{"paused": paused})
}

func (c *Client) call(ctx context.Context, method string, params map[string]any) error {
	res, err := c.raw(ctx, method, params)
	if err != nil {
		return err
	}
	return result(method, res)
}

func (c *Client) raw(ctx context.Context, method string, params map[string]any) (json.RawMessage, error) {
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "done")
	return gateway.Call(ctx, conn.WS, 1, method, params)
}

// RefreshArtifactMethod is the plugin's rerun of a live dashboard's own script (refresh.py).
const RefreshArtifactMethod = "plugin.hermes-android.refresh_artifact"

// RefreshArtifact has the plugin run artifact id's script with its default filters, unless its kept
// copy is still fresh and force is false. problem is why there's no newer copy; both are empty for
// an artifact that has no script.
func (c *Client) RefreshArtifact(ctx context.Context, id string, force bool) (artifact json.RawMessage, problem string, err error) {
	raw, err := c.raw(ctx, RefreshArtifactMethod, map[string]any{"id": id, "force": force})
	if err != nil {
		return nil, "", err
	}
	var out struct {
		Artifact json.RawMessage `json:"artifact"`
		Problem  string          `json:"problem"`
		Error    string          `json:"error"`
	}
	if err := json.Unmarshal(raw, &out); err != nil {
		return nil, "", fmt.Errorf("%s: unexpected result", RefreshArtifactMethod)
	}
	if out.Error != "" && out.Error != "not_live" && out.Error != "not_found" {
		return nil, out.Error, nil
	}
	return out.Artifact, out.Problem, nil
}

// result reads the plugin's answer: {ok: true, ...} or {error, stale?}.
func result(method string, res json.RawMessage) error {
	var out struct {
		OK    bool   `json:"ok"`
		Error string `json:"error"`
		Stale bool   `json:"stale"`
	}
	if err := json.Unmarshal(res, &out); err != nil {
		return fmt.Errorf("%s: unexpected result %s", method, res)
	}
	switch {
	case out.Stale:
		return ErrStale
	case out.Error != "":
		return &RefusedError{Reason: out.Error}
	case !out.OK:
		return fmt.Errorf("%s: unexpected result %s", method, res)
	}
	return nil
}
