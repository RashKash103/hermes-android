// Package mainthread finds the Hermes session behind the Matrix DM, which the app shows as its
// pinned "Main" thread.
//
// Hermes maps a chat to its current session by session key, for a DM
// "agent:main:matrix:dm:<room id>". The mapping lives in <HERMES_HOME>/state.db, table
// gateway_routing, with <HERMES_HOME>/sessions/sessions.json as a mirror (docs/spikes,
// sessions-and-matrix.md). No gateway method resolves a key, so the bridge reads these files
// read-only from the volume it shares with Hermes. /new in Matrix starts a new session whose
// parent_session_id is the old one; that lineage gives the earlier sessions.
package mainthread

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	_ "modernc.org/sqlite" // database/sql driver "sqlite"
)

// Main is the Matrix DM's current session.
type Main struct {
	SessionKey string `json:"session_key"`
	// SessionID is empty when the DM has no session yet.
	SessionID string `json:"session_id"`
	// PreviousSessionIDs are earlier sessions of the DM, newest first.
	PreviousSessionIDs []string `json:"previous_session_ids"`
}

var (
	// ErrNotFound means no Matrix DM has a session key yet.
	ErrNotFound = errors.New("no Matrix DM session found")
	// ErrUnavailable means neither state.db nor sessions.json could be read.
	ErrUnavailable = errors.New("hermes session routing is unreadable")
)

// AmbiguousError lists the DM keys when there are several and none was configured.
type AmbiguousError struct{ Keys []string }

func (e *AmbiguousError) Error() string {
	return fmt.Sprintf("%d Matrix DMs; set HERMES_BRIDGE_MAIN_KEY to one of: %s", len(e.Keys), strings.Join(e.Keys, ", "))
}

// Resolver reads the routing. It caches the answer briefly, since the app asks on every list refresh.
type Resolver struct {
	HermesHome string
	// Key pins the session key to use. Empty picks the only Matrix DM.
	Key string
	// TTL of the cached answer. Default 5s.
	TTL time.Duration
	Now func() time.Time

	mu      sync.Mutex
	cached  *Main
	expires time.Time
}

// entry is the part of a Hermes SessionEntry the bridge reads.
type entry struct {
	SessionID string  `json:"session_id"`
	Platform  string  `json:"platform"`
	ChatType  string  `json:"chat_type"`
	Prev      *string `json:"prev_session_id"`
	Origin    struct {
		Platform string  `json:"platform"`
		ChatType string  `json:"chat_type"`
		ThreadID *string `json:"thread_id"`
	} `json:"origin"`
}

func (e entry) isMatrixDM(key string) bool {
	platform, chatType := e.Platform, e.ChatType
	if platform == "" {
		platform = e.Origin.Platform
	}
	if chatType == "" {
		chatType = e.Origin.ChatType
	}
	if platform != "matrix" || chatType != "dm" {
		return false
	}
	if e.Origin.ThreadID != nil && *e.Origin.ThreadID != "" {
		return false // a Matrix thread inside the DM, not the DM itself
	}
	// agent:<profile>:matrix:dm:<room id>; the room id has colons of its own.
	return strings.Contains(key, ":matrix:dm:")
}

// Resolve returns the current Main thread.
func (r *Resolver) Resolve(ctx context.Context) (*Main, error) {
	now := time.Now
	if r.Now != nil {
		now = r.Now
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.cached != nil && now().Before(r.expires) {
		return r.cached, nil
	}
	m, err := r.resolve(ctx)
	if err != nil {
		return nil, err
	}
	ttl := r.TTL
	if ttl == 0 {
		ttl = 5 * time.Second
	}
	r.cached, r.expires = m, now().Add(ttl)
	return m, nil
}

func (r *Resolver) resolve(ctx context.Context) (*Main, error) {
	db, dbErr := r.openState(ctx)
	if db != nil {
		defer db.Close()
	} else if dbErr == nil {
		dbErr = errors.New("not found")
	}
	var entries map[string]entry
	if db != nil {
		entries, dbErr = routingFromDB(ctx, db)
	}
	if dbErr != nil || len(entries) == 0 {
		fromJSON, err := routingFromJSON(filepath.Join(r.HermesHome, "sessions", "sessions.json"))
		switch {
		case err == nil:
			entries = fromJSON
		case dbErr != nil:
			return nil, fmt.Errorf("%w: state.db: %w; sessions.json: %w", ErrUnavailable, dbErr, err)
		}
	}

	key, err := r.pick(entries)
	if err != nil {
		return nil, err
	}
	e := entries[key]
	m := &Main{SessionKey: key, SessionID: e.SessionID, PreviousSessionIDs: []string{}}
	if e.SessionID != "" && db != nil {
		if prev, err := lineage(ctx, db, e.SessionID); err == nil {
			m.PreviousSessionIDs = prev
		}
	}
	if len(m.PreviousSessionIDs) == 0 && e.Prev != nil && *e.Prev != "" {
		m.PreviousSessionIDs = []string{*e.Prev}
	}
	return m, nil
}

func (r *Resolver) pick(entries map[string]entry) (string, error) {
	if r.Key != "" {
		if _, ok := entries[r.Key]; ok {
			return r.Key, nil
		}
		return "", ErrNotFound
	}
	var keys []string
	for k, e := range entries {
		if e.isMatrixDM(k) {
			keys = append(keys, k)
		}
	}
	sort.Strings(keys)
	switch len(keys) {
	case 0:
		return "", ErrNotFound
	case 1:
		return keys[0], nil
	default:
		return "", &AmbiguousError{Keys: keys}
	}
}

// openState opens state.db read-only. It returns nil, nil when there is no state.db.
func (r *Resolver) openState(ctx context.Context) (*sql.DB, error) {
	path := filepath.Join(r.HermesHome, "state.db")
	if _, err := os.Stat(path); err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return nil, nil
		}
		return nil, err
	}
	dsn := "file:" + (&url.URL{Path: path}).EscapedPath() + "?mode=ro&_pragma=busy_timeout(2000)&_pragma=query_only(1)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	if err := db.PingContext(ctx); err != nil {
		db.Close()
		return nil, err
	}
	return db, nil
}

// routingFromDB reads gateway_routing, keeping the newest row per key across scopes.
func routingFromDB(ctx context.Context, db *sql.DB) (map[string]entry, error) {
	rows, err := db.QueryContext(ctx, `SELECT session_key, entry_json FROM gateway_routing ORDER BY updated_at ASC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]entry{}
	for rows.Next() {
		var key, raw string
		if err := rows.Scan(&key, &raw); err != nil {
			return nil, err
		}
		var e entry
		if json.Unmarshal([]byte(raw), &e) == nil {
			out[key] = e // later rows are newer
		}
	}
	return out, rows.Err()
}

func routingFromJSON(path string) (map[string]entry, error) {
	b, err := os.ReadFile(path) //nolint:gosec // path is under the configured HERMES_HOME
	if err != nil {
		return nil, err
	}
	var raw map[string]json.RawMessage
	if err := json.Unmarshal(b, &raw); err != nil {
		return nil, err
	}
	out := map[string]entry{}
	for k, v := range raw {
		if strings.HasPrefix(k, "_") {
			continue // sentinels such as _README
		}
		var e entry
		if json.Unmarshal(v, &e) == nil {
			out[k] = e
		}
	}
	return out, nil
}

// lineage follows parent_session_id from id, returning the ancestors newest first.
func lineage(ctx context.Context, db *sql.DB, id string) ([]string, error) {
	out := []string{}
	seen := map[string]bool{id: true}
	for range 50 {
		var parent sql.NullString
		err := db.QueryRowContext(ctx, `SELECT parent_session_id FROM sessions WHERE id = ?`, id).Scan(&parent)
		if errors.Is(err, sql.ErrNoRows) || (err == nil && (!parent.Valid || parent.String == "")) {
			break
		}
		if err != nil {
			return out, err
		}
		if seen[parent.String] {
			break
		}
		seen[parent.String] = true
		out = append(out, parent.String)
		id = parent.String
	}
	return out, nil
}
