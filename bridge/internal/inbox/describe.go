package inbox

import (
	"context"
	"encoding/json"
	"errors"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

// ErrGone means Hermes no longer has the prompt open.
var ErrGone = errors.New("prompt no longer open")

// Detail is what a notification or the inbox shows for one prompt: Hermes' own payload for it
// (the command and choices of an approval, the question of a clarify, a sudo or secret request's
// params) and the thread's title.
type Detail struct {
	Prompt
	Title   string          `json:"title,omitempty"`
	Payload json.RawMessage `json:"payload"`
}

// Describer reads one prompt's payload from its thread, on a connection of its own: it attaches
// without the transcript, reads the open prompts and closes. It can't answer anything.
type Describer struct {
	Dialer Dialer
}

// Describe returns p's detail, or ErrGone.
func (d *Describer) Describe(ctx context.Context, p Prompt) (*Detail, error) {
	conn, err := d.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "read")
	raw, err := gateway.Call(ctx, conn.WS, 1, "session.resume", map[string]any{"session_id": p.SessionID, "omit_messages": true})
	if err != nil {
		var rpcErr *gateway.RPCError
		if errors.As(err, &rpcErr) {
			return nil, ErrGone
		}
		return nil, err
	}
	var snap struct {
		Prompts      []json.RawMessage `json:"prompts"`
		OpenRequests []struct {
			ID     string          `json:"id"`
			Method string          `json:"method"`
			Params json.RawMessage `json:"params"`
		} `json:"open_requests"`
		Info struct {
			Title string `json:"title"`
		} `json:"info"`
		Title string `json:"title"`
	}
	if err := json.Unmarshal(raw, &snap); err != nil {
		return nil, err
	}
	title := snap.Info.Title
	if title == "" {
		title = snap.Title
	}
	for _, rawPrompt := range snap.Prompts {
		var id struct {
			PromptID string `json:"prompt_id"`
		}
		if json.Unmarshal(rawPrompt, &id) == nil && id.PromptID == p.ID {
			return &Detail{Prompt: p, Title: title, Payload: rawPrompt}, nil
		}
	}
	for _, r := range snap.OpenRequests {
		if r.ID == p.ID {
			payload := r.Params
			if len(payload) == 0 {
				payload = json.RawMessage("{}")
			}
			return &Detail{Prompt: p, Title: title, Payload: payload}, nil
		}
	}
	return nil, ErrGone
}
