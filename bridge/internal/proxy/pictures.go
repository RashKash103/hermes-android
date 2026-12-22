package proxy

import (
	"encoding/json"
	"regexp"
)

// The hermes-android plugin's pictures (internal/hermesplugin/hermes-android/pictures.py): one made
// by Hermes' own image tool, with the backend set up in Hermes, and the ones kept for the Library.
// None runs a turn or touches an approval.
const (
	makeImageMethod     = "plugin.hermes-android.make_image"
	picturesMethod      = "plugin.hermes-android.pictures"
	pictureMethod       = "plugin.hermes-android.picture"
	deletePictureMethod = "plugin.hermes-android.delete_picture"
)

var pictureID = regexp.MustCompile(`^p_[0-9a-f]{16}$`)

func makeImageRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", makeImageMethod + " takes a prompt (up to 2000 characters) and a shape: square, landscape or portrait"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	var prompt string
	if json.Unmarshal(p["prompt"], &prompt) != nil || prompt == "" || len([]rune(prompt)) > 2000 {
		return deny
	}
	for k, v := range p {
		var shape string
		switch k {
		case "prompt":
		case "shape":
			if json.Unmarshal(v, &shape) != nil || (shape != "square" && shape != "landscape" && shape != "portrait") {
				return deny
			}
		default:
			return deny
		}
	}
	return nil
}

func picturesRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if len(params) > 0 && string(params) != "null" && (json.Unmarshal(params, &p) != nil || len(p) > 0) {
		return &refusal{"invalid_params", picturesMethod + " takes no parameters"}
	}
	return nil
}

func pictureIDRule(method string) check {
	return func(_ *connState, params json.RawMessage) *refusal {
		var p map[string]json.RawMessage
		var id string
		if json.Unmarshal(params, &p) != nil || len(p) != 1 || json.Unmarshal(p["id"], &id) != nil || !pictureID.MatchString(id) {
			return &refusal{"invalid_params", method + " takes a picture's id"}
		}
		return nil
	}
}
