package proxy

import (
	"encoding/json"
	"regexp"
	"strings"
)

// This phone as Hermes' device (docs/device.md): the app declares it with client.capabilities
// {device}, and Hermes then sends the device.* server requests below to this socket alone. The
// phone answers them itself: it mints each grant in device.authorize, and runs a device.exec only
// with one it minted and still holds, so nothing the bridge passes on or makes up can widen what
// the phone allowed. The bridge forwards an answer only to a device.* request Hermes sent on this
// socket and not yet answered, in the shape Hermes' contract gives it
// (tui_gateway/contracts/server_requests.py); none of these is an approval of Hermes' own.

// maxDeviceAsks bounds the device.* requests waiting on the phone.
const maxDeviceAsks = 256

var deviceID = regexp.MustCompile(`^[A-Za-z0-9_-]{8,64}$`)

// deviceResults are each device.* request's result, as the contract gives it.
var deviceResults = map[string]shape{
	"device.authorize": {"grant": str, "scope": str, "expires_in_s": num, "denied": boolean, "reason": str},
	"device.exec":      {"output": str, "exit_code": num, "truncated": boolean},
	"device.cancel":    {"cancelled": boolean},
	"device.release":   {"released": boolean},
}

// sawDeviceRequest notes a device.* request from Hermes; c.mu is held.
func (c *connState) sawDeviceRequest(id, method string) {
	if _, ok := deviceResults[method]; !ok || len(c.devices) >= maxDeviceAsks {
		return
	}
	c.devices[id] = method
}

// deviceAnswer is the frame to forward for the app's result to a server request: nil unless it
// answers a device.* request still waiting, in that request's shape.
func (c *connState) deviceAnswer(f *appFrame) []byte {
	id := string(f.idJSON())
	c.mu.Lock()
	method, ok := c.devices[id]
	if ok {
		delete(c.devices, id)
	}
	c.mu.Unlock()
	if !ok {
		return nil
	}
	if name, tool := strings.CutPrefix(method, pluginRequestMethod); tool {
		if !phoneToolResultOK(name, f.result) {
			return nil
		}
	} else if !deviceResults[method].fits(f.result) || !deviceResultOK(method, f.result.(map[string]any)) {
		return nil
	}
	return encode(map[string]any{"jsonrpc": "2.0", "id": f.id, "result": f.result})
}

func deviceResultOK(method string, r map[string]any) bool {
	text := func(k string, max int) bool {
		v, ok := r[k].(string)
		return !ok || len(v) <= max
	}
	switch method {
	case "device.authorize":
		scope, _ := r["scope"].(string)
		denied, _ := r["denied"].(bool)
		grant, _ := r["grant"].(string)
		// A grant, once or for the chat; or a refusal.
		return text("grant", 200) && text("reason", 500) &&
			((denied && grant == "") || (!denied && grant != "" && (scope == "once" || scope == "session")))
	case "device.exec":
		_, hasCode := r["exit_code"].(json.Number)
		return hasCode && text("output", 2<<20)
	}
	return true
}

// deviceDeclaration is client.capabilities' device: this phone's facts, Off, or null. Only what
// the app sends: a phone has no computer-use driver, and is a Linux under Android.
func clientCapabilitiesRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", "client.capabilities takes server_requests, or this phone as a device"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	raw, ok := p["device"]
	if !ok || string(raw) == "null" {
		return nil // server_requests alone is checked by its shape
	}
	var d map[string]any
	if json.Unmarshal(raw, &d) != nil {
		return deny
	}
	id, _ := d["device_id"].(string)
	if !deviceID.MatchString(id) {
		return deny
	}
	if d["mode"] == "off" {
		if len(d) != 2 {
			return deny
		}
		return nil
	}
	want := map[string]string{
		"device_id": "s", "mode": "s", "os": "s", "os_version": "s", "arch": "s", "hostname": "s", "username": "s",
		"home": "s", "shell": "s", "shell_available": "b", "cwd": "s", "temp_dir": "s", "app_version": "s",
	}
	for k, v := range d {
		switch want[k] {
		case "s":
			if s, ok := v.(string); !ok || len(s) > 512 {
				return deny
			}
		case "b":
			if _, ok := v.(bool); !ok {
				return deny
			}
		default:
			return deny
		}
	}
	if (d["mode"] != "ask" && d["mode"] != "always") || d["os"] != "linux" {
		return deny
	}
	return nil
}
