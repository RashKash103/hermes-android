package api_test

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"testing"
)

func TestProgressServesTheTrackerByRef(t *testing.T) {
	e := newEnv(t)
	home := t.TempDir()
	e.api.Artifacts = filepath.Join(home, "artifacts")
	d := e.pair("pixel")
	ref := "0123456789abcdef"
	if res, _ := d.do("GET", "/v1/progress/"+ref, nil); res.StatusCode != http.StatusNotFound {
		t.Fatalf("no folder yet: %d", res.StatusCode)
	}
	dir := filepath.Join(home, "progress")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	record := `{"id": "ship-it", "ref": "` + ref + `", "session_id": "s1", "title": "Ship it", "status": "waiting",
		"steps": [{"label": "Plan", "state": "done"}, {"label": "Build", "state": "active"}], "percent": null,
		"note": "Which branch?", "hidden": false, "version": 4, "started_at": 1.0, "updated_at": 2.0}`
	if err := os.WriteFile(filepath.Join(dir, ref+".json"), []byte(record), 0o600); err != nil {
		t.Fatal(err)
	}
	res, body := d.do("GET", "/v1/progress/"+ref, nil)
	if res.StatusCode != http.StatusOK {
		t.Fatalf("get: %d %s", res.StatusCode, body)
	}
	var got map[string]any
	if err := json.Unmarshal(body, &got); err != nil {
		t.Fatal(err)
	}
	if got["title"] != "Ship it" || got["status"] != "waiting" || got["version"] != 4.0 || len(got["steps"].([]any)) != 2 || got["percent"] != nil {
		t.Fatalf("got %v", got)
	}
	for path, want := range map[string]int{
		"/v1/progress/fedcba9876543210": http.StatusNotFound,
		"/v1/progress/ship-it":          http.StatusBadRequest,
		"/v1/progress/..%2Fartifacts":   http.StatusBadRequest,
	} {
		if res, body := d.do("GET", path, nil); res.StatusCode != want {
			t.Errorf("%s: %d %s, want %d", path, res.StatusCode, body, want)
		}
	}
	// A file whose ref isn't its name isn't served.
	if err := os.WriteFile(filepath.Join(dir, "fedcba9876543210.json"), []byte(record), 0o600); err != nil {
		t.Fatal(err)
	}
	if res, _ := d.do("GET", "/v1/progress/fedcba9876543210", nil); res.StatusCode != http.StatusNotFound {
		t.Errorf("mismatched ref: %d", res.StatusCode)
	}
	e.api.Artifacts = ""
	if res, _ := d.do("GET", "/v1/progress/"+ref, nil); res.StatusCode != http.StatusServiceUnavailable {
		t.Errorf("unset: %d", res.StatusCode)
	}
}
