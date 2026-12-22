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
	"time"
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
	// ApprovalOpen, if set, reports an approval the inbox watcher sees open in a session, on top
	// of the one in the thread's snapshot.
	ApprovalOpen func(sessionID string) bool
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
	reply, err := lastReply(ctx, conn.WS, 2, sessionID)
	if err != nil {
		return nil, err
	}
	out := &Summary{SessionID: sessionID, Title: snap.Title, Preview: clip(reply, MaxPreview)}
	return out, nil
}

// lastReply is the text of Hermes's newest reply in the thread, "" when it has none.
func lastReply(ctx context.Context, ws *websocket.Conn, id int, sessionID string) (string, error) {
	raw, err := gateway.Call(ctx, ws, id, "session.transcript", map[string]any{"session_id": sessionID, "order": "latest", "limit": 8})
	if err != nil {
		return "", refused(err)
	}
	var page struct {
		Rows []struct {
			Role    string          `json:"role"`
			Text    *string         `json:"text"`
			Content json.RawMessage `json:"content"`
		} `json:"rows"`
	}
	if err := json.Unmarshal(raw, &page); err != nil {
		return "", err
	}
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
			return text, nil
		}
	}
	return "", nil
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
	_, err := c.SendAndWait(ctx, sessionID, text, submission, 0)
	return err
}

// MaxWait bounds how long a caller may wait on a reply in one request: under the minute that proxies
// in front of the bridge commonly allow.
const MaxWait = 50 * time.Second

// Reply is where a turn stands for a caller waiting on it: Status is Hermes's (complete,
// interrupted, error), or "working" when the wait ran out first.
type Reply struct {
	Status string `json:"status"`
	Text   string `json:"reply,omitempty"`
}

// SendAndWait is Send that then waits up to wait (at most MaxWait) for the turn's end, for a
// caller that wants the reply (Tasker's "Ask Hermes"). A zero wait returns at once with nil.
func (c *Client) SendAndWait(ctx context.Context, sessionID, text, submission string, wait time.Duration) (*Reply, error) {
	if submission != "" && !ValidSubmission(submission) {
		return nil, &RefusedError{"invalid_request", "submission_id is 8 to 64 letters, digits, _ or -"}
	}
	if strings.TrimSpace(text) == "" || len(text) > MaxMessage || !utf8.ValidString(text) {
		return nil, &RefusedError{"invalid_request", "text is required, at most 16 KiB"}
	}
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "sent")
	snap, err := attach(ctx, conn.WS, sessionID)
	if err != nil {
		return nil, err
	}
	open := snap.Approval || (c.ApprovalOpen != nil && c.ApprovalOpen(sessionID))
	if code, msg := proxy.MessageRefusal(text, open); code != "" {
		return nil, &RefusedError{code, msg}
	}
	if submission == "" {
		id := make([]byte, 8)
		_, _ = rand.Read(id)
		submission = hex.EncodeToString(id)
	}
	_, err = gateway.Call(ctx, conn.WS, 2, "prompt.submit", map[string]any{
		"session_id": sessionID, "text": text, "submission_id": "bridge-" + submission,
	})
	if err != nil || wait <= 0 {
		return nil, refused(err)
	}
	return awaitEnd(ctx, conn.WS, sessionID, min(wait, MaxWait)), nil
}

// Wait waits up to wait (at most MaxWait) for the thread's turn to end. With none running it
// returns Hermes's last reply at once: a turn that ended between a caller's two waits isn't missed.
func (c *Client) Wait(ctx context.Context, sessionID string, wait time.Duration) (*Reply, error) {
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "waited")
	// Attached first, so a turn that ends after the check below still reaches this connection.
	if _, err := attach(ctx, conn.WS, sessionID); err != nil {
		return nil, err
	}
	raw, err := gateway.Call(ctx, conn.WS, 2, "session.active_list", map[string]any{})
	if err != nil {
		return nil, refused(err)
	}
	var live struct {
		Sessions []struct {
			ID     string `json:"id"`
			Status string `json:"status"`
		} `json:"sessions"`
	}
	if err := json.Unmarshal(raw, &live); err != nil {
		return nil, err
	}
	for _, s := range live.Sessions {
		if s.ID == sessionID && (s.Status == "working" || s.Status == "starting" || s.Status == "waiting") {
			return awaitEnd(ctx, conn.WS, sessionID, min(wait, MaxWait)), nil
		}
	}
	text, err := lastReply(ctx, conn.WS, 3, sessionID)
	if err != nil {
		return nil, err
	}
	return &Reply{Status: "complete", Text: clip(text, MaxMessage)}, nil
}

// awaitEnd reads ws for the thread's message.complete, until wait passes ("working").
func awaitEnd(ctx context.Context, ws *websocket.Conn, sessionID string, wait time.Duration) *Reply {
	ctx, cancel := context.WithTimeout(ctx, wait)
	defer cancel()
	for {
		_, msg, err := ws.Read(ctx)
		if err != nil {
			return &Reply{Status: "working"}
		}
		var f struct {
			Method string `json:"method"`
			Params struct {
				Type      string `json:"type"`
				SessionID string `json:"session_id"`
				Payload   struct {
					Text   string `json:"text"`
					Status string `json:"status"`
				} `json:"payload"`
			} `json:"params"`
		}
		if json.Unmarshal(msg, &f) != nil || f.Method != "event" || f.Params.Type != "message.complete" ||
			(f.Params.SessionID != "" && f.Params.SessionID != sessionID) {
			continue
		}
		status := f.Params.Payload.Status
		if status == "" {
			status = "complete"
		}
		return &Reply{Status: status, Text: clip(strings.TrimSpace(f.Params.Payload.Text), MaxMessage)}
	}
}

var checkpointHash = regexp.MustCompile(`^[0-9a-fA-F]{4,64}$`)

// MaxRestorePath bounds the file path of a one-file restore, in bytes.
const MaxRestorePath = 1024

// validRestorePath is a path inside the workspace: relative, no "..", no NUL.
func validRestorePath(p string) bool {
	if p == "" || len(p) > MaxRestorePath || !utf8.ValidString(p) || strings.ContainsRune(p, 0) ||
		strings.HasPrefix(p, "/") || strings.HasPrefix(p, "~") {
		return false
	}
	for _, part := range strings.Split(strings.ReplaceAll(p, "\\", "/"), "/") {
		if part == ".." {
			return false
		}
	}
	return true
}

// Restore brings the thread's workspace back to a checkpoint (rollback.restore,
// tui_gateway/methods_tools.py): one file when filePath is set, else the whole tree, which also
// rewinds the thread's last turn when that turn made or followed the checkpoint. Hermes answers
// {success, error?, history_removed?, ...}; a restore that didn't happen is a RefusedError.
func (c *Client) Restore(ctx context.Context, sessionID, hash, filePath string) (json.RawMessage, error) {
	if !checkpointHash.MatchString(hash) {
		return nil, &RefusedError{"invalid_request", "hash is 4 to 64 hex digits"}
	}
	if filePath != "" && !validRestorePath(filePath) {
		return nil, &RefusedError{"invalid_request", "file_path must be a relative path inside the workspace"}
	}
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "restored")
	if _, err := attach(ctx, conn.WS, sessionID); err != nil {
		return nil, err
	}
	params := map[string]any{"session_id": sessionID, "hash": hash}
	if filePath != "" {
		params["file_path"] = filePath
	}
	raw, err := gateway.Call(ctx, conn.WS, 2, "rollback.restore", params)
	if err != nil {
		return nil, refused(err)
	}
	var result struct {
		Success bool   `json:"success"`
		Error   string `json:"error"`
	}
	if err := json.Unmarshal(raw, &result); err != nil {
		return nil, err
	}
	if !result.Success {
		msg := result.Error
		if msg == "" {
			msg = "Hermes didn't restore it"
		}
		return nil, &RefusedError{"not_restored", msg}
	}
	return raw, nil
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
