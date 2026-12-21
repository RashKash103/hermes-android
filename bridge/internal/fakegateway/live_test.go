package fakegateway

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestLiveDashboard(t *testing.T) {
	s := &Server{opts: Options{Dir: t.TempDir()}}
	s.storeArtifact("plan", "Plan", "markdown", "x", "")
	s.storeArtifact("city-air", "City air", "dashboard", liveBoard("Oslo", "", 0), "")
	s.artifacts["city-air"]["refresh"] = map[string]any{"every": liveEvery}
	ask := func(params string) string {
		t.Helper()
		res, e := s.dispatch(nil, "plugin.hermes-android.refresh_artifact", json.RawMessage(params))
		if e != nil {
			t.Fatal(e)
		}
		b, _ := json.Marshal(res)
		return string(b)
	}
	for _, c := range []struct{ params, want string }{
		{`{"id":"none"}`, "not_found"},
		{`{"id":"plan"}`, "not_live"},
		{`{"id":"city-air"}`, "Reading 1 for Oslo"},
		{`{"id":"city-air"}`, "Reading 1 for Oslo"}, // still fresh
		{`{"id":"city-air","force":true}`, "Reading 2 for Oslo"},
		{`{"id":"city-air","inputs":{"city":"Tokyo"}}`, "Reading 3 for Tokyo"},
		{`{"id":"city-air"}`, "Reading 2 for Oslo"}, // a filter leaves the kept copy
	} {
		if got := ask(c.params); !strings.Contains(got, c.want) {
			t.Errorf("%s = %s, want %q", c.params, got, c.want)
		}
	}
}
