// Package phoneasks hands a phone what a routine asks of it, and the phone's answer back
// (docs/device.md, "Phone tools"). A routine runs with no app showing its thread, so the
// hermes-android plugin's phone tool waits on the ask (phone.py) and tells the bridge its id; the
// bridge pushes that id, and the phone reads the ask and answers it here, signed. The answer goes
// only to the tool that asked, as data: it can't answer or switch off an approval. Only the
// bridge calls these plugin methods: the proxy never allows them on the app's socket.
package phoneasks

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

const (
	askMethod    = "plugin.hermes-android.phone_ask"
	answerMethod = "plugin.hermes-android.phone_answer"
	// MaxValue bounds an answer's value: a calendar's events at most, never a photo.
	MaxValue = 512 << 10
)

// ErrNotFound means no ask by that id is waiting: answered, timed out, or never made.
var ErrNotFound = errors.New("no such ask")

var askID = regexp.MustCompile(`^[0-9a-f]{16}$`)

// ValidID reports whether id is an ask's id, as the plugin mints them.
func ValidID(id string) bool { return askID.MatchString(id) }

// Ask is one waiting ask: which ability, what for, and from which thread.
type Ask struct {
	ID         string          `json:"id"`
	Name       string          `json:"name"`
	Payload    json.RawMessage `json:"payload"`
	SessionID  string          `json:"session_id"`
	ExpiresInS int             `json:"expires_in_s"`
}

// Answer is the phone's: ok with the ability's value, or not with a short reason.
type Answer struct {
	OK    bool            `json:"ok"`
	Value json.RawMessage `json:"value,omitempty"`
	Error string          `json:"error,omitempty"`
}

// Valid reports whether a is one answer or one refusal, in bounds.
func (a Answer) Valid() bool {
	if a.OK {
		return len(a.Value) > 0 && len(a.Value) <= MaxValue && a.Value[0] == '{' && a.Error == ""
	}
	return len(a.Value) == 0 && a.Error != "" && len(a.Error) <= 500
}

// Store calls the plugin through the gateway.
type Store struct {
	Dialer *gateway.Dialer
}

func (s *Store) call(ctx context.Context, method string, params map[string]any) (json.RawMessage, error) {
	conn, err := s.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "done")
	return gateway.Call(ctx, conn.WS, 1, method, params)
}

// Get reads one waiting ask.
func (s *Store) Get(ctx context.Context, id string) (*Ask, error) {
	if !ValidID(id) {
		return nil, ErrNotFound
	}
	res, err := s.call(ctx, askMethod, map[string]any{"id": id})
	if err != nil {
		return nil, err
	}
	var out struct {
		Ask   *Ask   `json:"ask"`
		Error string `json:"error"`
	}
	if err := json.Unmarshal(res, &out); err != nil {
		return nil, fmt.Errorf("%s: unexpected result: %w", askMethod, err)
	}
	if out.Ask == nil || out.Ask.ID != id {
		return nil, ErrNotFound
	}
	return out.Ask, nil
}

// Answer settles one waiting ask.
func (s *Store) Answer(ctx context.Context, id string, a Answer) error {
	if !ValidID(id) {
		return ErrNotFound
	}
	params := map[string]any{"id": id, "ok": a.OK}
	if a.OK {
		params["value"] = a.Value
	} else {
		params["error"] = a.Error
	}
	res, err := s.call(ctx, answerMethod, params)
	if err != nil {
		return err
	}
	var out struct {
		Answered bool `json:"answered"`
	}
	if json.Unmarshal(res, &out) != nil || !out.Answered {
		return ErrNotFound
	}
	return nil
}
