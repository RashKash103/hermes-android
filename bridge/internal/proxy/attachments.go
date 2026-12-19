package proxy

import (
	"encoding/json"
	"sort"
	"strings"
)

// Attachments from the phone carry their bytes. Hermes queues each file for the session's next turn
// (tui_gateway/methods_prompt.py image.attach_bytes, media.attach_bytes, file.attach, image.detach):
// none of them runs a turn, answers a prompt or changes a setting. Their path forms (image.attach,
// media.attach, pdf.attach and file.attach with path) read files on the gateway's side, which the
// phone has no business naming, so only the byte forms pass, with exactly these parameters.
var attachParams = map[string][]string{
	"image.attach_bytes": {"session_id", "content_base64", "filename", "ext"},
	"media.attach_bytes": {"session_id", "content_base64", "filename", "ext"},
	"file.attach":        {"session_id", "data_url", "name"},
	// Drops a queued file by the path the attach reply gave; it reads nothing.
	"image.detach": {"session_id", "path"},
}

// attachRule is the check for one attachment method.
func attachRule(method string) check {
	allowed := map[string]bool{}
	for _, k := range attachParams[method] {
		allowed[k] = true
	}
	return func(_ *connState, params json.RawMessage) *refusal {
		var p map[string]json.RawMessage
		if err := json.Unmarshal(params, &p); err != nil {
			return &refusal{"invalid_params", method + " takes an object"}
		}
		var extra []string
		for k := range p {
			if !allowed[k] {
				extra = append(extra, k)
			}
		}
		if len(extra) > 0 {
			sort.Strings(extra)
			return &refusal{"invalid_params", method + " from the app takes only " +
				strings.Join(attachParams[method], ", ") + "; not " + strings.Join(extra, ", ")}
		}
		var sid string
		if json.Unmarshal(p["session_id"], &sid) != nil || sid == "" {
			return &refusal{"invalid_params", method + " needs a session_id"}
		}
		return nil
	}
}
