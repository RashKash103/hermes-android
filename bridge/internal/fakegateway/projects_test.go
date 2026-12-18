package fakegateway

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/santhosh-tekuri/jsonschema/v6"
)

// methodResults compiles each contract method's result schema.
func methodResults(t *testing.T) map[string]*jsonschema.Schema {
	t.Helper()
	f, err := os.Open(contractPath)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	doc, err := jsonschema.UnmarshalJSON(f)
	if err != nil {
		t.Fatal(err)
	}
	c := jsonschema.NewCompiler()
	if err := c.AddResource("contract.json", doc); err != nil {
		t.Fatal(err)
	}
	out := map[string]*jsonschema.Schema{}
	for i, m := range doc.(map[string]any)["methods"].([]any) {
		name := m.(map[string]any)["name"].(string)
		if !strings.HasPrefix(name, "projects.") && name != "llm.oneshot" {
			continue
		}
		sch, err := c.Compile(fmt.Sprintf("contract.json#/methods/%d/result/schema", i))
		if err != nil {
			t.Fatalf("%s: %v", name, err)
		}
		out[name] = sch
	}
	return out
}

func TestProjectsFlowMatchesTheContract(t *testing.T) {
	results := methodResults(t)
	if len(results) < 9 {
		t.Fatalf("found %d projects.* and llm.oneshot result schemas in the contract", len(results))
	}
	events := loadEventSchemas(t)
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	call := func(method string, params any) map[string]any {
		t.Helper()
		raw, _ := json.Marshal(params)
		res, e := s.dispatch(nil, method, raw)
		if e != nil {
			t.Fatalf("%s: %+v", method, e)
		}
		blob, _ := json.Marshal(res)
		if sch := results[method]; sch != nil {
			v, _ := jsonschema.UnmarshalJSON(strings.NewReader(string(blob)))
			if err := sch.Validate(v); err != nil {
				t.Errorf("%s result does not match the contract: %v\n%s", method, err, blob)
			}
		}
		var out map[string]any
		_ = json.Unmarshal(blob, &out)
		return out
	}
	a := s.CreateSession("gui", "Release notes", "draft them")
	b := s.CreateSession("gui", "Garden")

	created := call("projects.create", map[string]any{"name": "Work stuff", "color": "#4F6BED"})
	pid := created["project"].(map[string]any)["id"].(string)
	if slug := created["project"].(map[string]any)["slug"]; slug != "work-stuff" {
		t.Errorf("slug = %v", slug)
	}
	call("projects.update", map[string]any{"id": pid, "name": "Work"})

	s.mu.Lock()
	rev := s.sessions[a].revision
	s.mu.Unlock()
	moved := call("session.mutate", map[string]any{"session_id": a, "expected_revision": rev, "operation": "sidebar",
		"payload": map[string]any{"project_membership": map[string]any{"state": "assigned", "project_id": pid}}})
	if moved["project_id"] != pid {
		t.Errorf("sidebar answered %v", moved)
	}

	tree := call("projects.tree", map[string]any{"per_project_limit": 50})
	nodes := tree["projects"].([]any)
	if len(nodes) != 2 {
		t.Fatalf("tree has %d nodes, want Work and Home", len(nodes))
	}
	work, home := nodes[0].(map[string]any), nodes[1].(map[string]any)
	if work["label"] != "Work" || fmt.Sprint(work["sessionIds"]) != fmt.Sprint([]any{a}) {
		t.Errorf("Work node: %v", work)
	}
	if home["isNoProject"] != true || !strings.Contains(fmt.Sprint(home["sessionIds"]), b) {
		t.Errorf("Home node: %v", home)
	}
	inside := call("projects.project_sessions", map[string]any{"project_id": pid, "limit": 50})
	lane := inside["project"].(map[string]any)["repos"].([]any)[0].(map[string]any)["groups"].([]any)[0].(map[string]any)
	if rows := lane["sessions"].([]any); len(rows) != 1 || rows[0].(map[string]any)["id"] != a {
		t.Errorf("project_sessions rows: %v", rows)
	}

	// The folder pick: a stateless one-shot answers with a folder's name, or "none".
	if got := call("llm.oneshot", map[string]any{"instructions": "pick", "input": "notes for work", "max_tokens": 32})["text"]; got != "Work" {
		t.Errorf("oneshot picked %v", got)
	}
	if got := call("llm.oneshot", map[string]any{"input": "tomatoes", "max_tokens": 32})["text"]; got != "none" {
		t.Errorf("oneshot without a match: %v", got)
	}

	// An archived or unknown project can't take sessions.
	s.mu.Lock()
	rev = s.sessions[b].revision
	s.mu.Unlock()
	raw, _ := json.Marshal(map[string]any{"session_id": b, "expected_revision": rev, "operation": "sidebar",
		"payload": map[string]any{"project_membership": map[string]any{"state": "assigned", "project_id": "p_nope"}}})
	if _, e := s.dispatch(nil, "session.mutate", raw); e == nil || e.Data["reason"] != "invalid_project" {
		t.Errorf("unknown project: %+v", e)
	}

	// Deleting the project sends its sessions Home.
	call("projects.delete", map[string]any{"id": pid})
	home = call("projects.project_sessions", map[string]any{"project_id": noProjectID})["project"].(map[string]any)
	if !strings.Contains(fmt.Sprint(home["sessionIds"]), a) {
		t.Errorf("after delete, Home has %v", home["sessionIds"])
	}
	raw, _ = json.Marshal(map[string]any{"id": pid})
	if _, e := s.dispatch(nil, "projects.get", raw); e == nil || e.Code != errNoProject {
		t.Errorf("deleted project: %+v", e)
	}

	s.mu.Lock()
	broadcasts := append([]map[string]any(nil), s.broadcasts...)
	s.mu.Unlock()
	seen := map[string]int{}
	for _, bc := range broadcasts {
		typ := bc["type"].(string)
		seen[typ]++
		events.check(t, typ, bc["payload"].(map[string]any))
	}
	if seen["projects.changed"] != 3 || seen["sessions.changed"] != 1 {
		t.Errorf("broadcasts: %v", seen)
	}
}
