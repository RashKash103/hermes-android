package proxy

import (
	"encoding/json"
	"sort"
	"strings"
)

// transcribe is the hermes-android plugin's voice-note method (internal/hermesplugin/hermes-android):
// it turns audio bytes into text with Hermes' speech-to-text and returns only the text. It runs no
// turn and reads no file of the gateway's, so it can't answer or turn off an approval; the phone
// sends the text as a message, which the message rules then check.
const transcribeMethod = "plugin.hermes-android.transcribe"

var transcribeParams = map[string]bool{"audio_base64": true, "ext": true}

func transcribeRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if err := json.Unmarshal(params, &p); err != nil {
		return &refusal{"invalid_params", transcribeMethod + " takes an object"}
	}
	var extra []string
	for k := range p {
		if !transcribeParams[k] {
			extra = append(extra, k)
		}
	}
	if len(extra) > 0 {
		sort.Strings(extra)
		return &refusal{"invalid_params", transcribeMethod + " takes only audio_base64 and ext; not " + strings.Join(extra, ", ")}
	}
	return nil
}
