// Package memwrites lists the memory writes Hermes staged for review and applies the user's
// verdict on them.
//
// With memory.write_approval on, Hermes stages each memory write as
// <HERMES_HOME>/pending/memory/<id>.json instead of applying it (approval/write_approval.py
// stage_write; tools/memory_tool.py _gate_or_stage). Background reviews stage the deletes they
// may not make unattended there too. Hermes then asks for /memory approve|reject <id>
// (hermes_cli/write_approval_commands.py).
//
// The bridge reads the records itself (they are plain JSON) and sends the verdict as that same
// command on a connection of its own: the app socket allows only the read forms of /memory
// (internal/proxy/commands.go), since approving puts the text into every later conversation.
// Approving needs the approval key (biometrics), like a command approval.
package memwrites

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

// Op is one change a staged write makes.
type Op struct {
	// Action is add, replace, patch or remove.
	Action string `json:"action"`
	// Content is the new text (add, replace, patch).
	Content string `json:"content,omitempty"`
	// OldText is the search text that picked the entry (replace, patch, remove).
	OldText string `json:"old_text,omitempty"`
	// Entry is the whole entry OldText matched when it was staged: approval applies to it.
	Entry string `json:"entry,omitempty"`
}

// Write is one staged memory write.
type Write struct {
	ID string `json:"id"`
	// Target is memory (Hermes' notes) or user (what it knows about the user).
	Target  string `json:"target"`
	Summary string `json:"summary"`
	// Origin is foreground (a conversation) or background_review.
	Origin string `json:"origin"`
	// CreatedAt is Unix seconds.
	CreatedAt float64 `json:"created_at"`
	Ops       []Op    `json:"ops"`
}

// ErrNotFound means no staged write has that id: approved, rejected or never there.
var ErrNotFound = errors.New("no such pending write")

// FailedError is Hermes not applying an approved write. Output is Hermes' reason for this write
// alone where its report gives one, else the whole report. Stale means the write no longer
// matches memory (an entry it edits changed since it was staged, or it predates entry pinning):
// approving it again can't work, and only rejecting it clears it.
type FailedError struct {
	Output string
	Stale  bool
}

func (e *FailedError) Error() string { return "hermes did not apply it: " + e.Output }

// ids are Hermes' (uuid4 hex, 8 chars). Anything else, "all" included, is refused before it
// reaches the command line.
var idPattern = regexp.MustCompile(`^[0-9a-f]{4,32}$`)

// ValidID reports whether id can name a staged write.
func ValidID(id string) bool { return idPattern.MatchString(id) }

// maxRecord bounds one record read from disk.
const maxRecord = 1 << 20

// maxWrites bounds how many records a list returns.
const maxWrites = 200

// Store reads and resolves staged memory writes.
type Store struct {
	// Home is HERMES_HOME, shared with the gateway.
	Home   string
	Dialer *gateway.Dialer
}

func (s *Store) dir() string { return filepath.Join(s.Home, "pending", "memory") }

// List returns the staged writes, oldest first. No directory means none.
func (s *Store) List() ([]Write, error) {
	entries, err := os.ReadDir(s.dir())
	if errors.Is(err, os.ErrNotExist) {
		return []Write{}, nil
	}
	if err != nil {
		return nil, err
	}
	out := []Write{}
	for _, e := range entries {
		id, ok := strings.CutSuffix(e.Name(), ".json")
		if !ok || !e.Type().IsRegular() || !ValidID(id) {
			continue
		}
		w, err := s.read(id)
		if err != nil {
			continue // unreadable, or resolved while listing: Hermes skips these too
		}
		out = append(out, w)
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].CreatedAt < out[j].CreatedAt })
	if len(out) > maxWrites {
		out = out[:maxWrites]
	}
	return out, nil
}

// Get returns one staged write, or ErrNotFound.
func (s *Store) Get(id string) (Write, error) {
	if !ValidID(id) {
		return Write{}, ErrNotFound
	}
	w, err := s.read(id)
	if errors.Is(err, os.ErrNotExist) {
		return Write{}, ErrNotFound
	}
	return w, err
}

type record struct {
	ID        string  `json:"id"`
	Summary   string  `json:"summary"`
	Origin    string  `json:"origin"`
	CreatedAt float64 `json:"created_at"`
	Payload   struct {
		recordOp
		Target     string     `json:"target"`
		Operations []recordOp `json:"operations"`
	} `json:"payload"`
}

type recordOp struct {
	Action  string `json:"action"`
	Content string `json:"content"`
	OldText string `json:"old_text"`
	Entry   string `json:"matched_entry"`
}

func (s *Store) read(id string) (Write, error) {
	f, err := os.Open(filepath.Join(s.dir(), id+".json")) // #nosec G304 -- id matched idPattern
	if err != nil {
		return Write{}, err
	}
	defer f.Close()
	var r record
	if err := json.NewDecoder(&limited{f, maxRecord}).Decode(&r); err != nil {
		return Write{}, err
	}
	if r.ID != id {
		return Write{}, fmt.Errorf("record %s names %q", id, r.ID)
	}
	w := Write{ID: r.ID, Target: r.Payload.Target, Summary: r.Summary, Origin: r.Origin, CreatedAt: r.CreatedAt}
	if w.Target == "" {
		w.Target = "memory"
	}
	ops := []recordOp{r.Payload.recordOp}
	if r.Payload.Action == "batch" {
		ops = r.Payload.Operations
	}
	for _, o := range ops {
		w.Ops = append(w.Ops, Op(o))
	}
	return w, nil
}

// limited is io.LimitReader that fails past the limit instead of truncating.
type limited struct {
	f interface{ Read([]byte) (int, error) }
	n int64
}

func (l *limited) Read(p []byte) (int, error) {
	if l.n <= 0 {
		return 0, errors.New("record too large")
	}
	if int64(len(p)) > l.n {
		p = p[:l.n]
	}
	n, err := l.f.Read(p)
	l.n -= int64(n)
	return n, err
}

// Approve has Hermes apply the write. It returns Hermes' report, which names any entry the
// write overwrote or removed.
func (s *Store) Approve(ctx context.Context, id string) (string, error) {
	out, err := s.dispatch(ctx, "approve", id)
	if err != nil {
		return "", err
	}
	switch {
	case strings.HasPrefix(out, "No pending memory write"):
		return "", ErrNotFound
	case strings.HasPrefix(out, "Approved 1 ") && !strings.Contains(out, "\nFailed:"):
		return out, nil
	}
	return "", approveFailure(id, out)
}

// staleReasons are how Hermes (v1.0.7 tools/memory_tool.py) says a write no longer matches memory.
var staleReasons = []string{"changed since it was staged", "predates entry pinning", "is no longer in memory"}

// approveFailure reads Hermes' report of a refused approval: "Approved 0 memory write(s).",
// then "Failed:" and a line "  <id>: <reason>" per write.
func approveFailure(id, out string) *FailedError {
	reason := out
	if _, failed, ok := strings.Cut(out, "\nFailed:\n"); ok {
		for line := range strings.SplitSeq(failed, "\n") {
			if r, ok := strings.CutPrefix(strings.TrimSpace(line), id+": "); ok {
				reason = r
				break
			}
		}
	}
	stale := false
	for _, s := range staleReasons {
		stale = stale || strings.Contains(reason, s)
	}
	return &FailedError{Output: reason, Stale: stale}
}

// Reject has Hermes drop the write.
func (s *Store) Reject(ctx context.Context, id string) error {
	out, err := s.dispatch(ctx, "reject", id)
	if err != nil {
		return err
	}
	switch {
	case strings.HasPrefix(out, "Rejected pending memory write"):
		return nil
	case strings.HasPrefix(out, "No pending memory write"):
		return ErrNotFound
	}
	return &FailedError{Output: out}
}

// VerdictMethod is the hermes-android plugin's call that approves or rejects one staged write
// with Hermes' own /memory handler (internal/hermesplugin/hermes-android memory_verdict). Since
// Hermes v1.0.7 command.dispatch runs /memory only inside a live session and refuses a sessionless
// one as not_found; the plugin needs none. Only the bridge calls it: the proxy never allows it.
const VerdictMethod = "plugin.hermes-android.memory_verdict"

// dispatch has Hermes apply verb ("approve" or "reject") to write id, and returns its report.
func (s *Store) dispatch(ctx context.Context, verb, id string) (string, error) {
	if !ValidID(id) {
		return "", ErrNotFound
	}
	conn, err := s.Dialer.Dial(ctx)
	if err != nil {
		return "", err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "done")
	res, err := gateway.Call(ctx, conn.WS, 1, VerdictMethod, map[string]any{"verdict": verb, "id": id})
	if err != nil {
		return "", err
	}
	var out struct {
		Output *string `json:"output"`
		Error  string  `json:"error"`
	}
	if err := json.Unmarshal(res, &out); err != nil || out.Output == nil {
		if out.Error != "" {
			return "", &FailedError{Output: out.Error}
		}
		return "", fmt.Errorf("%s: unexpected result %s", VerdictMethod, res)
	}
	return strings.TrimSpace(*out.Output), nil
}
