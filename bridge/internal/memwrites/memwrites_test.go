package memwrites

import (
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestListReadsHermesRecords(t *testing.T) {
	home := t.TempDir()
	dir := filepath.Join(home, "pending", "memory")
	s := &Store{Home: home}
	if got, err := s.List(); err != nil || len(got) != 0 {
		t.Fatalf("no directory: %v %v", got, err)
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	files := map[string]string{
		// A background review's batch, newer: its deletes are pinned to whole entries.
		"b2c3d4e5.json": `{"id":"b2c3d4e5","summary":"background review consolidation (batch on memory): ...","origin":"background_review","created_at":200.5,
			"payload":{"action":"batch","target":"memory","operations":[{"action":"remove","old_text":"LIS","matched_entry":"Flies out of LIS"},{"action":"add","content":"Flies out of OPO"}]}}`,
		"a1b2c3d4.json": `{"id":"a1b2c3d4","summary":"add to user profile: Allergic to cats","origin":"foreground","created_at":100,
			"payload":{"action":"add","target":"user","content":"Allergic to cats"}}`,
		"deadbeef.json": `{"id":"other","payload":{}}`, // names another id
		"cafe0000.json": `not json`,
		"notes.txt":     `x`,
		"ALL.json":      `{"id":"ALL"}`,
	}
	for name, body := range files {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	got, err := s.List()
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 2 || got[0].ID != "a1b2c3d4" || got[1].ID != "b2c3d4e5" {
		t.Fatalf("list: %+v", got)
	}
	if w := got[0]; w.Target != "user" || len(w.Ops) != 1 || w.Ops[0] != (Op{Action: "add", Content: "Allergic to cats"}) {
		t.Fatalf("add: %+v", w)
	}
	if w := got[1]; w.Origin != "background_review" || len(w.Ops) != 2 || w.Ops[0].Entry != "Flies out of LIS" || w.Ops[1].Content != "Flies out of OPO" {
		t.Fatalf("batch: %+v", w)
	}
	if _, err := s.Get("ffffffff"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("get missing: %v", err)
	}
	if _, err := s.Get("../x"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("get bad id: %v", err)
	}
}
