package api_test

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"testing"
)

func TestArtifactServesThePluginsCopy(t *testing.T) {
	e := newEnv(t)
	dir := t.TempDir()
	e.api.Artifacts = dir
	d := e.pair("pixel")
	record := `{"id": "releases", "ref": "0123456789abcdef", "title": "Releases", "kind": "dashboard",
		"content": "{\"sections\": []}", "version": 3, "updated_at": 1797700000.5}`
	if err := os.WriteFile(filepath.Join(dir, "releases.json"), []byte(record), 0o600); err != nil {
		t.Fatal(err)
	}
	res, body := d.do("GET", "/v1/artifacts/releases", nil)
	if res.StatusCode != http.StatusOK {
		t.Fatalf("get: %d %s", res.StatusCode, body)
	}
	var got map[string]any
	if err := json.Unmarshal(body, &got); err != nil {
		t.Fatal(err)
	}
	if got["title"] != "Releases" || got["kind"] != "dashboard" || got["version"] != 3.0 || got["content"] != `{"sections": []}` {
		t.Fatalf("got %v", got)
	}

	for path, want := range map[string]int{
		"/v1/artifacts/missing":      http.StatusNotFound,
		"/v1/artifacts/..%2Fsecrets": http.StatusBadRequest,
		"/v1/artifacts/a.b":          http.StatusBadRequest,
		"/v1/artifacts/" + long(65):  http.StatusBadRequest,
	} {
		if res, body := d.do("GET", path, nil); res.StatusCode != want {
			t.Errorf("%s: %d %s, want %d", path, res.StatusCode, body, want)
		}
	}
	// A file whose id doesn't match its name isn't served under that name.
	if err := os.WriteFile(filepath.Join(dir, "other.json"), []byte(record), 0o600); err != nil {
		t.Fatal(err)
	}
	if res, _ := d.do("GET", "/v1/artifacts/other", nil); res.StatusCode != http.StatusNotFound {
		t.Errorf("mismatched id: %d", res.StatusCode)
	}
	// Only paired phones.
	res, err := http.Get(e.server.URL + "/v1/artifacts/releases")
	if err != nil {
		t.Fatal(err)
	}
	_ = res.Body.Close()
	if res.StatusCode != http.StatusUnauthorized {
		t.Errorf("unauthenticated: %d", res.StatusCode)
	}
	e.api.Artifacts = ""
	if res, _ := d.do("GET", "/v1/artifacts/releases", nil); res.StatusCode != http.StatusServiceUnavailable {
		t.Errorf("unset: %d", res.StatusCode)
	}
}

func long(n int) string {
	b := make([]byte, n)
	for i := range b {
		b[i] = 'a'
	}
	return string(b)
}
