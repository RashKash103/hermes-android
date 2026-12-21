package api_test

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"strings"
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

type fakeRefresher struct {
	artifact, problem string
	err               error
	forced            []bool
}

func (f *fakeRefresher) RefreshArtifact(_ context.Context, _ string, force bool) (json.RawMessage, string, error) {
	f.forced = append(f.forced, force)
	return json.RawMessage(f.artifact), f.problem, f.err
}

func TestRefreshArtifact(t *testing.T) {
	e := newEnv(t)
	e.api.Artifacts = t.TempDir()
	d := e.pair("pixel")
	if res, _ := d.do("POST", "/v1/artifacts/air/refresh", map[string]any{}); res.StatusCode != http.StatusServiceUnavailable {
		t.Errorf("no refresher: %d", res.StatusCode)
	}
	f := &fakeRefresher{}
	e.api.Refresher = f
	if err := os.WriteFile(filepath.Join(e.api.Artifacts, "air.json"), []byte(`{"id":"air","title":"Air","kind":"dashboard","content":"kept"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	const fresh = `{"id":"air","title":"Air","kind":"dashboard","content":"fresh","version":2,"refreshed_at":5,"refresh":{"every":60}}`
	for _, c := range []struct {
		name, id string
		body     map[string]any
		f        fakeRefresher
		code     int
		want     string
	}{
		{"ran", "air", map[string]any{"force": true}, fakeRefresher{artifact: fresh}, 200, `"content":"fresh"`},
		{"failed, with the old copy", "air", map[string]any{}, fakeRefresher{artifact: fresh, problem: "no key"}, 200, `"problem":"no key"`},
		{"no script", "air", map[string]any{}, fakeRefresher{}, 200, `"content":"kept"`},
		{"not kept", "gone", map[string]any{}, fakeRefresher{}, 404, "not_found"},
		{"no copy", "air", map[string]any{}, fakeRefresher{problem: "busy"}, 409, "busy"},
		{"no Hermes", "air", map[string]any{}, fakeRefresher{err: errors.New("down")}, 503, "gateway_unavailable"},
		{"another's", "air", map[string]any{}, fakeRefresher{artifact: `{"id":"other"}`}, 503, "unexpected"},
		{"a script of the phone's", "air", map[string]any{"script": "x.sh"}, fakeRefresher{artifact: fresh}, 400, "invalid_request"},
		{"bad id", "a.b", map[string]any{}, fakeRefresher{artifact: fresh}, 400, "bad artifact id"},
	} {
		*f = c.f
		res, body := d.do("POST", "/v1/artifacts/"+c.id+"/refresh", c.body)
		if res.StatusCode != c.code || !strings.Contains(string(body), c.want) {
			t.Errorf("%s: %d %s, want %d with %s", c.name, res.StatusCode, body, c.code, c.want)
		}
		if c.code == 400 && len(f.forced) != 0 {
			t.Errorf("%s: reached Hermes", c.name)
		}
	}
	res, err := http.Post(e.server.URL+"/v1/artifacts/air/refresh", "application/json", strings.NewReader("{}"))
	if err != nil {
		t.Fatal(err)
	}
	_ = res.Body.Close()
	if res.StatusCode != http.StatusUnauthorized {
		t.Errorf("unauthenticated: %d", res.StatusCode)
	}
}
