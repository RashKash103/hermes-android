package gateway

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"strings"

	"github.com/coder/websocket"
)

// RequiredRuntimeCapabilities are the runtime.describe capabilities the app and
// bridge rely on. A gateway without one of them is refused at startup.
var RequiredRuntimeCapabilities = []string{
	"durable-admission-v1",
	"event-replay-v1",
	"session-transcript-v1",
	"session-list-picker-v1",
	"session-list-cursor-v1",
	"client-identity-v1",
}

// RequiredCreateSources must be accepted by session.create.
var RequiredCreateSources = []string{"gui"}

// Call sends one request on a raw gateway connection and waits for its response,
// skipping any notifications that arrive first. Only for short exchanges such as
// the preflight check; long-lived connections need a real dispatcher.
func Call(ctx context.Context, ws *websocket.Conn, id int, method string, params any) (json.RawMessage, error) {
	raw, err := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": id, "method": method, "params": params})
	if err != nil {
		return nil, err
	}
	if err := ws.Write(ctx, websocket.MessageText, raw); err != nil {
		return nil, err
	}
	want := fmt.Sprint(id)
	for {
		_, msg, err := ws.Read(ctx)
		if err != nil {
			return nil, err
		}
		var f Frame
		if json.Unmarshal(msg, &f) != nil || f.Method != "" || string(f.ID) != want {
			continue
		}
		if f.Error != nil {
			return nil, f.Error
		}
		return f.Result, nil
	}
}

// Preflight dials the gateway and checks that it offers everything the bridge
// and app depend on. It returns IncompatibleError for a gateway that never will.
func Preflight(ctx context.Context, d *Dialer) (*Identity, error) {
	conn, err := d.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "preflight done")
	res, err := Call(ctx, conn.WS, 1, "runtime.describe", map[string]any{})
	if err != nil {
		var rpcErr *RPCError
		if errors.As(err, &rpcErr) {
			return nil, &IncompatibleError{Reason: "runtime.describe refused: " + rpcErr.Message}
		}
		return nil, err
	}
	var desc struct {
		Capabilities  []string `json:"capabilities"`
		SessionCreate struct {
			Sources []string `json:"sources"`
		} `json:"session_create"`
	}
	if err := json.Unmarshal(res, &desc); err != nil {
		return nil, &IncompatibleError{Reason: "runtime.describe result is malformed"}
	}
	var missing []string
	for _, c := range RequiredRuntimeCapabilities {
		if !slices.Contains(desc.Capabilities, c) {
			missing = append(missing, c)
		}
	}
	for _, s := range RequiredCreateSources {
		if !slices.Contains(desc.SessionCreate.Sources, s) {
			missing = append(missing, "session.create source "+s)
		}
	}
	if len(missing) > 0 {
		return nil, &IncompatibleError{Reason: "missing " + strings.Join(missing, ", ")}
	}
	return conn.Identity, nil
}
