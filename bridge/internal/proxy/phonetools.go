package proxy

import (
	"encoding/json"
)

// The phone's own abilities as Hermes tools (docs/device.md, "Phone tools"): the plugin's tool asks
// its "desktop half" with ctx.request_client, which Hermes sends the thread's viewers, one at a
// time, as the server request plugin.request {plugin, name, payload} (gateway/session_plugin_rpc.py).
// The app is that half. Each answer goes only back to the hermes-android plugin's own tool that
// asked, which reads it as data: none of these is an approval, or reaches one. The bridge forwards
// the app's answer only to a plugin.request of hermes-android's, named below, that Hermes sent on
// this socket and that's still waiting, in the shape the phone gives that name.

// phoneToolResults are each phone tool's value, as the app answers it.
var phoneToolResults = map[string]shape{
	"location": {"latitude": num, "longitude": num, "accuracy_m": num, "age_s": num, "address": str, "place": str},
	"alarm":    {"time": str, "label": str, "set_in": str},
	"calendar_events": {"events": list{shape{
		"title": str, "start": str, "end": str, "all_day": boolean, "location": str, "calendar": str,
	}, 200}},
	"add_calendar_event": {"title": str, "start": str, "end": str, "calendar": str},
	"photo":              {"mime": str, "name": str, "data_base64": str},
	"tasker_tasks":       {"tasks": list{shape{"name": str, "about": str}, 100}},
	"tasker_run":         {"task": str, "finished": boolean, "output": str},
}

// maxPhotoBase64 bounds a photo's bytes in its answer: 12 MB of picture as base64.
const maxPhotoBase64 = 16 << 20

// ownPlugin is this app's plugin id in Hermes.
const ownPlugin = "hermes-android"

// pluginRequestMethod is the device map's name for a phone tool's request: "plugin.request:<name>".
const pluginRequestMethod = "plugin.request:"

// sawPluginRequest notes a phone tool's request from Hermes; c.mu is held.
func (c *connState) sawPluginRequest(id string, params json.RawMessage) {
	var p struct {
		Plugin string `json:"plugin"`
		Name   string `json:"name"`
	}
	if json.Unmarshal(params, &p) != nil || p.Plugin != ownPlugin {
		return
	}
	if _, ok := phoneToolResults[p.Name]; !ok || len(c.devices) >= maxDeviceAsks {
		return
	}
	c.devices[id] = pluginRequestMethod + p.Name
}

// phoneToolResultOK reports whether r is PluginRequestResult (tui_gateway/contracts/
// server_requests.py) for tool name: ok with the tool's value, or not ok with a short error.
func phoneToolResultOK(name string, r any) bool {
	if !(shape{"ok": boolean, "value": phoneToolResults[name], "error": str}).fits(r) {
		return false
	}
	m := r.(map[string]any)
	ok, _ := m["ok"].(bool)
	errText, hasErr := m["error"].(string)
	_, hasValue := m["value"]
	if ok {
		if v, isPhoto := m["value"].(map[string]any); isPhoto && name == "photo" {
			data, _ := v["data_base64"].(string)
			mime, _ := v["mime"].(string)
			if data == "" || len(data) > maxPhotoBase64 || (mime != "image/jpeg" && mime != "image/png" && mime != "image/webp") {
				return false
			}
		}
		return hasValue && !hasErr
	}
	return hasErr && errText != "" && len(errText) <= 500 && !hasValue
}
