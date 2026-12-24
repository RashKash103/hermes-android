package fakegateway

import (
	"encoding/json"
	"testing"
	"time"
)

func TestCronRunsListAJobsRunsNewestFirst(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	call := func(method, params string) map[string]any {
		t.Helper()
		res, e := s.dispatch(nil, method, json.RawMessage(params))
		if e != nil {
			t.Fatalf("%s: %+v", method, e)
		}
		blob, _ := json.Marshal(res)
		var out map[string]any
		_ = json.Unmarshal(blob, &out)
		return out
	}
	page := call("plugin.hermes-android.cron_runs", `{"job_id":"a1b2c3","limit":2}`)
	runs := page["runs"].([]any)
	if len(runs) != 2 || page["more"] != true {
		t.Fatalf("first page: %v", page)
	}
	newest, older := runs[0].(map[string]any), runs[1].(map[string]any)
	if newest["started_at"].(float64) <= older["started_at"].(float64) {
		t.Errorf("not newest first: %v", runs)
	}
	rows := call("session.transcript", `{"session_id":"`+older["session_id"].(string)+`"}`)["rows"].([]any)
	if last := rows[len(rows)-1].(map[string]any); last["role"] != "assistant" || last["text"] != "[SILENT]" {
		t.Errorf("the middle run's reply: %v", last)
	}
	if of := call("plugin.hermes-android.cron_run_of", `{"session_id":"`+older["session_id"].(string)+`"}`); of["job_id"] != "a1b2c3" {
		t.Errorf("cron_run_of a run: %v", of)
	}
	if of := call("plugin.hermes-android.cron_run_of", `{"session_id":"nobody"}`); of["job_id"] != nil {
		t.Errorf("cron_run_of another session: %v", of)
	}
	rest := call("plugin.hermes-android.cron_runs", `{"job_id":"a1b2c3","offset":2}`)
	if n := len(rest["runs"].([]any)); n != 1 || rest["more"] != false {
		t.Errorf("second page: %v", rest)
	}
	if n := len(call("plugin.hermes-android.cron_runs", `{"job_id":"nope"}`)["runs"].([]any)); n != 0 {
		t.Errorf("an unknown job has %d runs", n)
	}
	// The runs are sessions of source cron, as Hermes lists them.
	cron := 0
	for _, r := range call("session.list", `{"scope":"stored","picker":true,"limit":50}`)["sessions"].([]any) {
		if r.(map[string]any)["source"] == "cron" {
			cron++
		}
	}
	if cron != 4 {
		t.Errorf("session.list has %d cron rows, want 4", cron)
	}
}

func TestCronJobsSendsWholeInstructions(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	got, rerr := s.dispatch(nil, "plugin.hermes-android.cron_jobs", nil)
	if rerr != nil {
		t.Fatal(rerr)
	}
	jobs := got.(map[string]any)["jobs"].(map[string]any)
	brief := jobs["a1b2c3"].(map[string]any)
	if p := brief["prompt"].(string); len(p) <= 100 || brief["once"] != false {
		t.Errorf("morning brief: %v", brief)
	}
	if jobs["j1k2l3"].(map[string]any)["once"] != true || jobs["m4n5o6"].(map[string]any)["once"] != true {
		t.Errorf("one-offs: %v", jobs)
	}
}

func TestSearchFindsWhatWasSaid(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	id := s.CreateSession("gui", "Garden", "Where do tomatoes go?", "By the south fence.")
	got, rerr := s.dispatch(nil, "plugin.hermes-android.search_messages", []byte(`{"query":"South fence"}`))
	if rerr != nil {
		t.Fatal(rerr)
	}
	hits := got.(map[string]any)["hits"].([]map[string]any)
	if len(hits) != 1 || hits[0]["session_id"] != id || hits[0]["snippet"] != "By the >>>south<<< >>>fence<<<." {
		t.Fatalf("hits: %v", hits)
	}
}

func TestPicturesAreMadeKeptAndDeleted(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	made, rerr := s.dispatch(nil, "plugin.hermes-android.make_image", []byte(`{"prompt":"a turtle","shape":"portrait"}`))
	if rerr != nil {
		t.Fatal(rerr)
	}
	id := made.(map[string]any)["picture"].(map[string]any)["id"].(string)
	got, _ := s.dispatch(nil, "plugin.hermes-android.picture", []byte(`{"id":"`+id+`"}`))
	if data, _ := got.(map[string]any)["data"].(string); len(data) < 100 {
		t.Fatalf("picture: %v", got)
	}
	_, _ = s.dispatch(nil, "plugin.hermes-android.delete_picture", []byte(`{"id":"`+id+`"}`))
	listed, _ := s.dispatch(nil, "plugin.hermes-android.pictures", nil)
	if n := len(listed.(map[string]any)["pictures"].([]map[string]any)); n != 0 {
		t.Fatalf("%d pictures after delete", n)
	}
}
