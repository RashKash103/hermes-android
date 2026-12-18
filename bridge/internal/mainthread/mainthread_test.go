package mainthread

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"
)

const dmKey = "agent:main:matrix:dm:!abc:example.org"

func writeSessionsJSON(t *testing.T, home string, entries map[string]any) {
	t.Helper()
	dir := filepath.Join(home, "sessions")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	entries["_README"] = "This file mirrors gateway routing."
	b, _ := json.Marshal(entries)
	if err := os.WriteFile(filepath.Join(dir, "sessions.json"), b, 0o600); err != nil {
		t.Fatal(err)
	}
}

func dm(id string, prev any) map[string]any {
	return map[string]any{
		"session_key": dmKey, "session_id": id, "platform": "matrix", "chat_type": "dm", "prev_session_id": prev,
		"origin": map[string]any{"platform": "matrix", "chat_id": "!abc:example.org", "chat_type": "dm", "thread_id": nil},
	}
}

// writeStateDB creates the two Hermes tables the resolver reads, with the columns it uses.
func writeStateDB(t *testing.T, home string, routing map[string]map[string]any, parents map[string]string) {
	t.Helper()
	db, err := sql.Open("sqlite", filepath.Join(home, "state.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	for _, q := range []string{
		`CREATE TABLE gateway_routing (scope TEXT NOT NULL DEFAULT '', session_key TEXT NOT NULL, entry_json TEXT NOT NULL,
		  updated_at REAL NOT NULL, PRIMARY KEY (scope, session_key))`,
		`CREATE TABLE sessions (id TEXT PRIMARY KEY, source TEXT NOT NULL, parent_session_id TEXT, started_at REAL NOT NULL)`,
	} {
		if _, err := db.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	at := 1.0
	for key, e := range routing {
		b, _ := json.Marshal(e)
		if _, err := db.Exec(`INSERT INTO gateway_routing VALUES ('/opt/data/sessions', ?, ?, ?)`, key, string(b), at); err != nil {
			t.Fatal(err)
		}
		at++
	}
	for id, parent := range parents {
		var p any
		if parent != "" {
			p = parent
		}
		if _, err := db.Exec(`INSERT INTO sessions VALUES (?, 'matrix', ?, 0)`, id, p); err != nil {
			t.Fatal(err)
		}
	}
}

func TestFromSessionsJSON(t *testing.T) {
	home := t.TempDir()
	writeSessionsJSON(t, home, map[string]any{
		dmKey: dm("20261218_101500_ab12cd34", "20261201_090000_00000001"),
		// Not the DM: a Matrix thread inside it, a group room, and Discord.
		dmKey + ":$thread": map[string]any{"session_id": "t1", "platform": "matrix", "chat_type": "dm",
			"origin": map[string]any{"platform": "matrix", "chat_type": "dm", "thread_id": "$thread"}},
		"agent:main:matrix:group:!room:example.org": map[string]any{"session_id": "g1", "platform": "matrix", "chat_type": "group"},
		"agent:main:discord:dm:123":                 map[string]any{"session_id": "d1", "platform": "discord", "chat_type": "dm"},
	})
	m, err := (&Resolver{HermesHome: home}).Resolve(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if m.SessionKey != dmKey || m.SessionID != "20261218_101500_ab12cd34" {
		t.Fatalf("got %+v", m)
	}
	if len(m.PreviousSessionIDs) != 1 || m.PreviousSessionIDs[0] != "20261201_090000_00000001" {
		t.Fatalf("previous = %v", m.PreviousSessionIDs)
	}
}

func TestStateDBWinsAndGivesLineage(t *testing.T) {
	home := t.TempDir()
	// sessions.json is stale: the DB has the newer session after a /new.
	writeSessionsJSON(t, home, map[string]any{dmKey: dm("s2", "s1")})
	writeStateDB(t, home, map[string]map[string]any{dmKey: dm("s3", "s2")},
		map[string]string{"s3": "s2", "s2": "s1", "s1": ""})
	m, err := (&Resolver{HermesHome: home}).Resolve(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if m.SessionID != "s3" {
		t.Fatalf("session = %q, want s3 from state.db", m.SessionID)
	}
	if got := m.PreviousSessionIDs; len(got) != 2 || got[0] != "s2" || got[1] != "s1" {
		t.Fatalf("previous = %v", got)
	}
}

func TestLineageCycleStops(t *testing.T) {
	home := t.TempDir()
	writeStateDB(t, home, map[string]map[string]any{dmKey: dm("a", nil)}, map[string]string{"a": "b", "b": "a"})
	m, err := (&Resolver{HermesHome: home}).Resolve(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(m.PreviousSessionIDs) != 1 {
		t.Fatalf("previous = %v", m.PreviousSessionIDs)
	}
}

func TestFallsBackWhenStateDBHasNoRouting(t *testing.T) {
	home := t.TempDir()
	writeStateDB(t, home, nil, nil)
	writeSessionsJSON(t, home, map[string]any{dmKey: dm("s1", nil)})
	m, err := (&Resolver{HermesHome: home}).Resolve(context.Background())
	if err != nil || m.SessionID != "s1" {
		t.Fatalf("m=%+v err=%v", m, err)
	}
}

func TestAmbiguousAndPinnedKey(t *testing.T) {
	home := t.TempDir()
	other := "agent:main:matrix:dm:!xyz:example.org:8448"
	o := dm("s9", nil)
	o["session_key"] = other
	writeSessionsJSON(t, home, map[string]any{dmKey: dm("s1", nil), other: o})

	_, err := (&Resolver{HermesHome: home}).Resolve(context.Background())
	var amb *AmbiguousError
	if !errors.As(err, &amb) || len(amb.Keys) != 2 {
		t.Fatalf("err = %v", err)
	}
	m, err := (&Resolver{HermesHome: home, Key: other}).Resolve(context.Background())
	if err != nil || m.SessionID != "s9" {
		t.Fatalf("m=%+v err=%v", m, err)
	}
	if _, err := (&Resolver{HermesHome: home, Key: "agent:main:matrix:dm:!nope:x"}).Resolve(context.Background()); !errors.Is(err, ErrNotFound) {
		t.Fatalf("err = %v", err)
	}
}

func TestNoDMAndNoFiles(t *testing.T) {
	home := t.TempDir()
	if _, err := (&Resolver{HermesHome: home}).Resolve(context.Background()); !errors.Is(err, ErrUnavailable) {
		t.Fatalf("err = %v", err)
	}
	writeSessionsJSON(t, home, map[string]any{"agent:main:discord:dm:1": map[string]any{"session_id": "d"}})
	if _, err := (&Resolver{HermesHome: home}).Resolve(context.Background()); !errors.Is(err, ErrNotFound) {
		t.Fatalf("err = %v", err)
	}
}

func TestCaches(t *testing.T) {
	home := t.TempDir()
	writeSessionsJSON(t, home, map[string]any{dmKey: dm("s1", nil)})
	now := time.Unix(1000, 0)
	r := &Resolver{HermesHome: home, Now: func() time.Time { return now }}
	if m, _ := r.Resolve(context.Background()); m.SessionID != "s1" {
		t.Fatal(m)
	}
	writeSessionsJSON(t, home, map[string]any{dmKey: dm("s2", "s1")})
	if m, _ := r.Resolve(context.Background()); m.SessionID != "s1" {
		t.Fatalf("expected cached s1, got %s", m.SessionID)
	}
	now = now.Add(6 * time.Second)
	if m, _ := r.Resolve(context.Background()); m.SessionID != "s2" {
		t.Fatalf("expected refreshed s2, got %s", m.SessionID)
	}
}
