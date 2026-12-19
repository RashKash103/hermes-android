// Package threads reads from and writes to one Hermes thread for a phone that isn't connected:
// what a notification shows when a run ends, a reply typed into it, and Stop on a run in
// progress. Each call is a short connection of the bridge's own, as approvals are.
package threads

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"regexp"
	"strings"
	"unicode/utf8"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/proxy"
)

// Dialer opens a connection to the gateway. *gateway.Dialer is one.
type Dialer interface {
	Dial(ctx context.Context) (*gateway.Conn, error)
}

// ErrNotFound means Hermes has no such thread.
var ErrNotFound = errors.New("no such thread")

// RefusedError is a message the bridge or Hermes would not send, with the reason.
type RefusedError struct{ Code, Message string }

func (e *RefusedError) Error() string { return e.Code + ": " + e.Message }

// Summary is what a notification shows for a thread.
type Summary struct {
	SessionID string `json:"session_id"`
	Title     string `json:"title,omitempty"`
	// Preview is the start of Hermes's last reply.
	Preview string `json:"preview,omitempty"`
}

// MaxPreview bounds a summary's preview, in runes.
const MaxPreview = 600

// Client talks to the gateway for one thread at a time.
type Client struct {
	Dialer Dialer
}

type snapshot struct {
	Generation int64 `json:"execution_generation"`
	Title      string
	Approval   bool
}

// attach resumes the thread without its transcript, which subscribes this connection; closing
// the connection detaches it.
func attach(ctx context.Context, ws *websocket.Conn, sessionID string) (*snapshot, error) {
	raw, err := gateway.Call(ctx, ws, 1, "session.resume", map[string]any{"session_id": sessionID, "omit_messages": true})
	if err != nil {
		return nil, refused(err)
	}
	var s struct {
		Generation int64 `json:"execution_generation"`
		Title      string
		Info       struct {
			Title string `json:"title"`
		} `json:"info"`
		Prompts []struct {
			Kind string `json:"kind"`
		} `json:"prompts"`
	}
	if err := json.Unmarshal(raw, &s); err != nil {
		return nil, err
	}
	out := &snapshot{Generation: s.Generation, Title: s.Info.Title}
	if out.Title == "" {
		out.Title = s.Title
	}
	for _, p := range s.Prompts {
		out.Approval = out.Approval || p.Kind == "approval"
	}
	return out, nil
}

// Summary returns the thread's title and the start of Hermes's last reply.
func (c *Client) Summary(ctx context.Context, sessionID string) (*Summary, error) {
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "read")
	snap, err := attach(ctx, conn.WS, sessionID)
	if err != nil {
		return nil, err
	}
	raw, err := gateway.Call(ctx, conn.WS, 2, "session.transcript", map[string]any{"session_id": sessionID, "order": "latest", "limit": 8})
	if err != nil {
		return nil, refused(err)
	}
	var page struct {
		Rows []struct {
			Role    string          `json:"role"`
			Text    *string         `json:"text"`
			Content json.RawMessage `json:"content"`
		} `json:"rows"`
	}
	if err := json.Unmarshal(raw, &page); err != nil {
		return nil, err
	}
	out := &Summary{SessionID: sessionID, Title: snap.Title}
	// Rows are oldest first: the last assistant row with text is the reply.
	for i := len(page.Rows) - 1; i >= 0; i-- {
		r := page.Rows[i]
		if r.Role != "assistant" {
			continue
		}
		text := ""
		if r.Text != nil {
			text = *r.Text
		} else {
			_ = json.Unmarshal(r.Content, &text)
		}
		if text = strings.TrimSpace(text); text != "" {
			out.Preview = clip(text, MaxPreview)
			break
		}
	}
	return out, nil
}

// Recent is one row of the phone's widget: a thread and the start of Hermes's last reply.
type Recent struct {
	SessionID  string  `json:"session_id"`
	Title      string  `json:"title,omitempty"`
	Preview    string  `json:"preview,omitempty"`
	LastActive float64 `json:"last_active_at,omitempty"`
	Running    bool    `json:"running,omitempty"`
}

// MaxRecent bounds Recent's limit; MaxRecentPreview a row's preview, in runes.
const (
	MaxRecent        = 10
	MaxRecentPreview = 200
)

// Recent lists the newest stored threads, as Hermes' own picker orders them (session.list
// scope=stored), for a home-screen widget that can't keep the app's socket open.
func (c *Client) Recent(ctx context.Context, limit int) ([]Recent, error) {
	limit = max(1, min(limit, MaxRecent))
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "listed")
	raw, err := gateway.Call(ctx, conn.WS, 1, "session.list", map[string]any{"scope": "stored", "picker": true, "limit": limit})
	if err != nil {
		return nil, refused(err)
	}
	var page struct {
		Sessions []struct {
			SessionID  string   `json:"session_id"`
			ID         string   `json:"id"`
			Title      *string  `json:"title"`
			Preview    string   `json:"preview"`
			LastReply  string   `json:"last_reply"`
			LastActive *float64 `json:"last_active_at"`
			StartedAt  *float64 `json:"started_at"`
			Running    bool     `json:"running"`
		} `json:"sessions"`
	}
	if err := json.Unmarshal(raw, &page); err != nil {
		return nil, err
	}
	out := []Recent{}
	for _, s := range page.Sessions {
		r := Recent{SessionID: s.SessionID, Running: s.Running}
		if r.SessionID == "" {
			r.SessionID = s.ID
		}
		if r.SessionID == "" {
			continue
		}
		if s.Title != nil {
			r.Title = clip(strings.TrimSpace(*s.Title), MaxRecentPreview)
		}
		preview := strings.TrimSpace(s.LastReply)
		if preview == "" {
			preview = strings.TrimSpace(s.Preview)
		}
		r.Preview = clip(strings.Join(strings.Fields(preview), " "), MaxRecentPreview)
		switch {
		case s.LastActive != nil:
			r.LastActive = *s.LastActive
		case s.StartedAt != nil:
			r.LastActive = *s.StartedAt
		}
		out = append(out, r)
		if len(out) == limit {
			break
		}
	}
	return out, nil
}

// MaxMessage bounds a message sent from a notification.
const MaxMessage = 16 << 10

// Send sends text to the thread as the user, through the same check the app socket's
// prompt.submit goes through (proxy.MessageRefusal).
// submissionPattern bounds a caller's submission id.
var submissionPattern = regexp.MustCompile(`^[A-Za-z0-9_-]{8,64}$`)

// ValidSubmission reports whether id can be a caller's submission id.
func ValidSubmission(id string) bool { return submissionPattern.MatchString(id) }

// Send submits text as the user's next message. A non-empty submission names the message: Hermes
// keys its turn on it, so sending it again (a retry after a lost reply) is the same message, not a
// second one.
func (c *Client) Send(ctx context.Context, sessionID, text, submission string) error {
	if submission != "" && !ValidSubmission(submission) {
		return &RefusedError{"invalid_request", "submission_id is 8 to 64 letters, digits, _ or -"}
	}
	if strings.TrimSpace(text) == "" || len(text) > MaxMessage || !utf8.ValidString(text) {
		return &RefusedError{"invalid_request", "text is required, at most 16 KiB"}
	}
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "sent")
	snap, err := attach(ctx, conn.WS, sessionID)
	if err != nil {
		return err
	}
	if code, msg := proxy.MessageRefusal(text, snap.Approval); code != "" {
		return &RefusedError{code, msg}
	}
	if submission == "" {
		id := make([]byte, 8)
		_, _ = rand.Read(id)
		submission = hex.EncodeToString(id)
	}
	_, err = gateway.Call(ctx, conn.WS, 2, "prompt.submit", map[string]any{
		"session_id": sessionID, "text": text, "submission_id": "bridge-" + submission,
	})
	return refused(err)
}

// Interrupt stops the thread's running turn, as the app's Stop does.
func (c *Client) Interrupt(ctx context.Context, sessionID string) error {
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "stopped")
	snap, err := attach(ctx, conn.WS, sessionID)
	if err != nil {
		return err
	}
	_, err = gateway.Call(ctx, conn.WS, 2, "session.interrupt", map[string]any{"session_id": sessionID, "execution_generation": snap.Generation})
	return refused(err)
}

func refused(err error) error {
	var rpcErr *gateway.RPCError
	if !errors.As(err, &rpcErr) {
		return err
	}
	var data struct {
		Reason string `json:"reason"`
	}
	_ = json.Unmarshal(rpcErr.Data, &data)
	if data.Reason == "not_found" {
		return ErrNotFound
	}
	if data.Reason == "" {
		data.Reason = rpcErr.Message
	}
	return &RefusedError{data.Reason, rpcErr.Message}
}

func clip(s string, n int) string {
	if utf8.RuneCountInString(s) <= n {
		return s
	}
	r := []rune(s)
	return strings.TrimSpace(string(r[:n])) + "…"
}
