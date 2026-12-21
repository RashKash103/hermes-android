package proxy

import (
	"encoding/json"
	"net/url"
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

// imageMethod is the plugin's fetch of a picture a dashboard names (images.py): https only, public
// addresses only, checked image bytes. It runs no turn and touches no prompt. The proxy checks the
// shape here too, so the phone can't even ask for anything but one https URL.
const imageMethod = "plugin.hermes-android.image"

func imageRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if err := json.Unmarshal(params, &p); err != nil || len(p) != 1 || p["url"] == nil {
		return &refusal{"invalid_params", imageMethod + " takes only url"}
	}
	var raw string
	if json.Unmarshal(p["url"], &raw) != nil || len(raw) > 2048 {
		return &refusal{"invalid_params", "url must be a string of at most 2048 bytes"}
	}
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "https" || u.Host == "" || u.User != nil {
		return &refusal{"invalid_params", "url must be an https URL"}
	}
	return nil
}

// artifactsMethod is the plugin's list of the artifacts it keeps (list_artifacts): ids, titles,
// kinds and times, no content, read from the same folder as artifactMethod. It runs no turn and
// touches no prompt, so it can't answer or turn off an approval. It takes no parameters.
const artifactsMethod = "plugin.hermes-android.artifacts"

func artifactsRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if len(params) > 0 && string(params) != "null" && (json.Unmarshal(params, &p) != nil || len(p) != 0) {
		return &refusal{"invalid_params", artifactsMethod + " takes no parameters"}
	}
	return nil
}

// The Library's archive and delete (archive_artifact, delete_artifact). Each touches only the
// plugin's own files, picked by an id of fixed shape: the artifact's record, and the list of
// archived ids. Neither runs a turn or touches a prompt, so neither can answer or turn off an
// approval.
const (
	archiveArtifactMethod = "plugin.hermes-android.archive_artifact"
	deleteArtifactMethod  = "plugin.hermes-android.delete_artifact"
)

func archiveArtifactRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil || len(p) != 2 || !isArtifactID(p["id"]) ||
		(string(p["archived"]) != "true" && string(p["archived"]) != "false") {
		return &refusal{"invalid_params", archiveArtifactMethod + " takes an id and archived"}
	}
	return nil
}

func deleteArtifactRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil || len(p) != 1 || !isArtifactID(p["id"]) {
		return &refusal{"invalid_params", deleteArtifactMethod + " takes an id"}
	}
	return nil
}

func isArtifactID(raw json.RawMessage) bool {
	var id string
	return raw != nil && json.Unmarshal(raw, &id) == nil && artifactID.MatchString(id)
}

// refreshArtifactMethod is the plugin's rerun of a live dashboard's own script (refresh.py). The
// script is named in the artifact's record, which only Hermes' side writes, and held to Hermes'
// rules for a scheduled job's script; it runs no turn and touches no prompt, so the call can't
// answer or turn off an approval. The phone gives an artifact id and its filters' values, which
// reach the script as data. The plugin checks them against what the dashboard declares; here, that
// the call holds nothing else.
const refreshArtifactMethod = "plugin.hermes-android.refresh_artifact"

var inputKey = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_]{0,31}$`)

func refreshArtifactRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if err := json.Unmarshal(params, &p); err != nil {
		return &refusal{"invalid_params", refreshArtifactMethod + " takes an id, and optional inputs and force"}
	}
	var id string
	if p["id"] == nil || json.Unmarshal(p["id"], &id) != nil || !artifactID.MatchString(id) {
		return &refusal{"invalid_params", "id must be letters, digits, - or _"}
	}
	for k, raw := range p {
		switch k {
		case "id":
		case "force":
			if s := string(raw); s != "true" && s != "false" {
				return &refusal{"invalid_params", "force must be true or false"}
			}
		case "inputs":
			var inputs map[string]*string
			if json.Unmarshal(raw, &inputs) != nil || inputs == nil || len(inputs) > 8 {
				return &refusal{"invalid_params", "inputs must be at most 8 strings by key"}
			}
			for key, v := range inputs {
				if !inputKey.MatchString(key) || v == nil || len(*v) > 800 {
					return &refusal{"invalid_params", "inputs must be at most 8 strings by key"}
				}
			}
		default:
			return &refusal{"invalid_params", refreshArtifactMethod + " takes an id, and optional inputs and force"}
		}
	}
	return nil
}
