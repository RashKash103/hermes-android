package proxy

import (
	"encoding/json"
	"regexp"
)

// artifactMethod is the hermes-android plugin's read of an artifact's newest version
// (internal/hermesplugin/hermes-android get_artifact): it reads one file the show_artifact tool
// wrote, under the plugin's own folder, picked by an id or a ref of fixed shape. It runs no turn and
// touches no prompt, so it can't answer or turn off an approval.
const artifactMethod = "plugin.hermes-android.artifact"

var (
	artifactID  = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	artifactRef = regexp.MustCompile(`^[0-9a-f]{16}$`)
)

func artifactRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if err := json.Unmarshal(params, &p); err != nil || len(p) != 1 {
		return &refusal{"invalid_params", artifactMethod + " takes one of id or ref"}
	}
	var v string
	switch {
	case p["id"] != nil:
		if json.Unmarshal(p["id"], &v) != nil || !artifactID.MatchString(v) {
			return &refusal{"invalid_params", "id must be letters, digits, - or _"}
		}
	case p["ref"] != nil:
		if json.Unmarshal(p["ref"], &v) != nil || !artifactRef.MatchString(v) {
			return &refusal{"invalid_params", "ref must be 16 hex digits"}
		}
	default:
		return &refusal{"invalid_params", artifactMethod + " takes one of id or ref"}
	}
	return nil
}
