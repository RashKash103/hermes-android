package fakegateway

import (
	"encoding/json"
	"testing"
	"time"
)

func TestArtifactsListsWhatIsKeptWithoutContent(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	s.storeArtifact("plan", "Plan", "markdown", "# Plan", "")
	s.storeArtifact("pulse", "Pulse", "dashboard", "{}", "releases")
	res, e := s.dispatch(nil, "plugin.hermes-android.artifacts", nil)
	if e != nil {
		t.Fatal(e)
	}
	blob, _ := json.Marshal(res)
	var out struct {
		Artifacts []map[string]any `json:"artifacts"`
	}
	if err := json.Unmarshal(blob, &out); err != nil || len(out.Artifacts) < 2 {
		t.Fatalf("got %s", blob)
	}
	seen := map[string]map[string]any{}
	for _, a := range out.Artifacts {
		if _, has := a["content"]; has {
			t.Errorf("%v carries its content", a["id"])
		}
		seen[a["id"].(string)] = a
	}
	if seen["pulse"]["owner"] != "releases" || seen["plan"]["ref"] != artifactRef("plan") {
		t.Errorf("rows: %v", seen)
	}
	nop, _ := Start(Options{Dir: t.TempDir(), NoPlugin: true})
	defer nop.Close()
	if _, e := nop.dispatch(nil, "plugin.hermes-android.artifacts", nil); e == nil {
		t.Error("answered without the plugin")
	}
}
