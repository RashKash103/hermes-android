package proxy

import "encoding/json"

// aboutMethod is the hermes-android plugin's answer to which Hermes is running (its version and
// commit), for the app's About section. It reads Hermes' install stamp and nothing else, so it can't
// answer or turn off an approval.
const aboutMethod = "plugin.hermes-android.about"

func aboutRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if len(params) == 0 || string(params) == "null" || (json.Unmarshal(params, &p) == nil && len(p) == 0) {
		return nil
	}
	return &refusal{"invalid_params", aboutMethod + " takes no params"}
}
