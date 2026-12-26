package installer

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

// Hermes makes each change in place, through the gateway methods Hermes' own clients use
// (checked in Hermes v1.0.8; all served in serve mode as "legacy fallback"):
//   - MCP add: mcp.servers.add with an explicit config (url, or command and args; never a secret),
//     then one reload.mcp with confirm, the user's signed request being their consent to it, so
//     running threads pick the server up. A server that needs a key says so: the key is set on
//     Hermes' side.
//     A key goes as mcp.servers.add's bearer_token (HTTP) or through mcp.servers.set_api_key
//     (stdio): either way Hermes keeps it in its own .env, and config.yaml holds a ${VAR}.
//   - MCP remove: mcp.servers.remove, then the same reload.
//   - Plugin add: plugins.manage install from a git source, enabled. No capability consent is
//     given, so a plugin's declared capabilities stay pending until granted on Hermes' side.
//   - Plugin remove, enable, disable: plugins.manage remove, toggle.
//   - A plugin's keys (with its add, or alone): plugin.hermes-android.set_plugin_keys, which saves
//     them to Hermes' .env as `hermes plugins install` does when it prompts, under names the
//     plugin's manifest declares and Hermes itself never reads (keys.py; checked here too).
//   - Hermes' own keys: plugin.hermes-android.set_hermes_keys, to the same .env, only under the
//     fixed list of provider keys the phone may set (hermes_keys.txt; checked here too).
//   - Hermes' voice settings: plugin.hermes-android.set_voice_settings, which merges them into
//     config.yaml as Hermes' dashboard saves, only those on voice_settings.json (checked here too).
//   - A model endpoint: plugin.hermes-android.set_endpoint or remove_endpoint, which write
//     providers.app-<name> as Hermes' dashboard does, its key to .env (endpoints.py).
//
// Hermes has no call to switch an MCP server off, so enable and disable for MCP are refused.
type Hermes struct {
	Dialer *gateway.Dialer
}

// Describe implements Installer.
func (h *Hermes) Describe() string { return "hermes" }

// TakesKeys implements KeyTaker: Hermes stores keys itself.
func (h *Hermes) TakesKeys() bool { return true }

// Install implements Installer.
func (h *Hermes) Install(ctx context.Context, r Request) (Result, error) {
	c := caller{h.Dialer}
	switch {
	case r.Kind == KindMCP && r.Action == ActionAdd:
		cfg := map[string]any{}
		if r.URL != "" {
			cfg["url"] = r.URL
		} else {
			cfg["command"] = r.Command
			cfg["args"] = append([]string{}, r.Args...)
		}
		add := map[string]any{"name": r.Name, "config": cfg}
		if r.Key != "" && r.URL != "" {
			add["bearer_token"] = r.Key // Hermes keeps it in its .env; config gets a ${VAR} header
		}
		if res, _, err := h.do(ctx, c, "mcp.servers.add", add); err != nil || res.Status == StatusFailed {
			return res, err
		}
		if r.Key != "" && r.Command != "" {
			set := map[string]any{"name": r.Name, "value": r.Key}
			if r.KeyEnv != "" {
				set["env_var"] = r.KeyEnv
			}
			if res, _, err := h.do(ctx, c, "mcp.servers.set_api_key", set); err != nil || res.Status == StatusFailed {
				if err == nil {
					res.Message = "Hermes has " + r.Name + ", but didn't take its key: " + res.Message
				}
				return res, err
			}
		}
		return h.reloaded(ctx, c, "Hermes has "+r.Name+" now."), nil
	case r.Kind == KindHermes:
		res, err := h.saveKeys(ctx, c, "plugin.hermes-android.set_hermes_keys", map[string]any{"values": r.Keys}, len(r.Keys))
		if err != nil || res.Status == StatusFailed {
			return res, err
		}
		return Result{Status: StatusApplied, Message: "Saved. Hermes uses a new key from its next restart."}, nil
	case r.Kind == KindVoice:
		// The providers' keys first: settings that name a provider are no use without its key.
		if len(r.Keys) > 0 {
			res, err := h.saveKeys(ctx, c, "plugin.hermes-android.set_hermes_keys", map[string]any{"values": r.Keys}, len(r.Keys))
			if err != nil || res.Status == StatusFailed {
				return res, err
			}
		}
		if len(r.Settings) > 0 {
			res, err := h.saveKeys(ctx, c, "plugin.hermes-android.set_voice_settings", map[string]any{"values": r.Settings}, len(r.Settings))
			if err != nil || res.Status == StatusFailed {
				return res, err
			}
		}
		if len(r.Keys) > 0 {
			return Result{Status: StatusApplied, Message: "Saved. Hermes uses a new key from its next restart."}, nil
		}
		return Result{Status: StatusApplied, Message: "Saved. Hermes uses them from its next call."}, nil
	case r.Kind == KindEndpoint:
		return h.endpoint(ctx, c, r)
	case r.Kind == KindMCP && r.Action == ActionRemove:
		if res, _, err := h.do(ctx, c, "mcp.servers.remove", map[string]any{"name": r.Name}); err != nil || res.Status == StatusFailed {
			return res, err
		}
		return h.reloaded(ctx, c, r.Name+" is removed."), nil
	case r.Kind == KindMCP:
		return Result{Status: StatusFailed, Message: "Hermes can't switch an MCP server off. Remove it instead."}, nil
	case r.Action == ActionAdd:
		params := map[string]any{"action": "install", "identifier": r.Source, "enable": true}
		if r.Ref != "" {
			params["ref"] = r.Ref
		}
		res, a, err := h.do(ctx, c, "plugins.manage", params)
		if err != nil || res.Status == StatusFailed {
			return res, err
		}
		if len(r.Keys) == 0 {
			return h.pluginResult(a, "Installed "+r.Name+"."), nil
		}
		// Hermes names the plugin from its manifest, which may differ from the catalog's name.
		name := a.PluginName
		if name == "" {
			name = r.Name
		}
		if res, err := h.setKeys(ctx, c, name, r.Keys); err != nil || res.Status == StatusFailed {
			if err == nil {
				res.Message = "Hermes has " + name + ", but didn't take its keys: " + res.Message
			}
			return res, err
		}
		return h.pluginResult(a, "Installed "+name+", with its keys."), nil
	case r.Action == ActionKeys:
		res, err := h.setKeys(ctx, c, r.Name, r.Keys)
		if err != nil || res.Status == StatusFailed {
			return res, err
		}
		return Result{Status: StatusApplied, Message: "Saved " + r.Name + "'s keys. If it was already running without them, Hermes may need a restart."}, nil
	case r.Action == ActionRemove:
		res, _, err := h.do(ctx, c, "plugins.manage", map[string]any{"action": "remove", "name": r.Name})
		if err != nil || res.Status == StatusFailed {
			return res, err
		}
		return Result{Status: StatusApplied, Message: r.Name + " is removed."}, nil
	default:
		on := r.Action == ActionEnable
		res, a, err := h.do(ctx, c, "plugins.manage", map[string]any{"action": "toggle", "key": r.Name, "enable": on})
		if err != nil || res.Status == StatusFailed {
			return res, err
		}
		done := r.Name + " is off."
		if on {
			done = r.Name + " is on."
		}
		return h.pluginResult(a, done), nil
	}
}

// answer is what the methods above return, as far as the result needs.
type answer struct {
	OK              *bool  `json:"ok"`
	Error           string `json:"error"`
	RestartRequired bool   `json:"restart_required"`
	Warnings        []any  `json:"warnings"`
	PluginName      string `json:"plugin_name"`
}

// setKeys saves a plugin's keys through the hermes-android plugin's set_plugin_keys.
func (h *Hermes) setKeys(ctx context.Context, c caller, name string, values map[string]string) (Result, error) {
	return h.saveKeys(ctx, c, "plugin.hermes-android.set_plugin_keys", map[string]any{"name": name, "values": values}, len(values))
}

// saveKeys calls one of the hermes-android plugin's key savers, which answer {saved: [...]} or {error}.
func (h *Hermes) saveKeys(ctx context.Context, c caller, method string, params map[string]any, want int) (Result, error) {
	raw, err := c.call(ctx, method, params)
	if err != nil {
		var rpc *gateway.RPCError
		if errors.As(err, &rpc) {
			return Result{Status: StatusFailed, Message: rpc.Message}, nil
		}
		return Result{}, err
	}
	var got struct {
		Saved []string `json:"saved"`
		Error string   `json:"error"`
	}
	if json.Unmarshal(raw, &got) != nil || got.Error != "" || len(got.Saved) != want {
		msg := got.Error
		if msg == "" {
			msg = "Hermes didn't say it saved them."
		}
		return Result{Status: StatusFailed, Message: msg}, nil
	}
	return Result{Status: StatusApplied}, nil
}

// do calls method. A refusal (an RPC error, or ok: false) is a failed Result with Hermes' reason;
// otherwise the Result is applied, with Hermes' answer for the caller to read.
func (h *Hermes) do(ctx context.Context, c caller, method string, params any) (Result, answer, error) {
	raw, err := c.call(ctx, method, params)
	if err != nil {
		var rpc *gateway.RPCError
		if errors.As(err, &rpc) {
			return Result{Status: StatusFailed, Message: rpc.Message}, answer{}, nil
		}
		return Result{}, answer{}, err
	}
	var a answer
	_ = json.Unmarshal(raw, &a)
	if a.OK != nil && !*a.OK {
		msg := a.Error
		if msg == "" {
			msg = "Hermes didn't do it."
		}
		return Result{Status: StatusFailed, Message: msg}, a, nil
	}
	return Result{Status: StatusApplied}, a, nil
}

// pluginResult says what's left after a plugin change: a restart, warnings from the install.
func (h *Hermes) pluginResult(a answer, done string) Result {
	notes := []string{done}
	if a.RestartRequired {
		notes = append(notes, "Hermes needs a restart to load it.")
	}
	if len(a.Warnings) > 0 {
		notes = append(notes, "Hermes noted warnings about it; check them on Hermes' side.")
	}
	return Result{Status: StatusApplied, Message: strings.Join(notes, " ")}
}

// reloaded has Hermes reconnect its MCP servers once, so running threads see the change.
func (h *Hermes) reloaded(ctx context.Context, c caller, done string) Result {
	raw, err := c.call(ctx, "reload.mcp", map[string]any{"confirm": true})
	var a struct {
		Status string `json:"status"`
	}
	if err != nil || json.Unmarshal(raw, &a) != nil || a.Status != "reloaded" {
		return Result{Status: StatusApplied, Message: done + " New threads will use it; running ones after Hermes reloads MCP."}
	}
	return Result{Status: StatusApplied, Message: done}
}

// endpoint adds, changes or removes a model endpoint through the hermes-android plugin
// (endpoints.py), which answers {saved}, {removed} or {error}.
func (h *Hermes) endpoint(ctx context.Context, c caller, r Request) (Result, error) {
	method, params := "plugin.hermes-android.remove_endpoint", map[string]any{"name": r.Name}
	if r.Action == ActionAdd {
		method = "plugin.hermes-android.set_endpoint"
		params = map[string]any{"name": r.Name, "base_url": r.URL, "models": append([]string{}, r.Models...)}
		if r.Label != "" {
			params["label"] = r.Label
		}
		if r.APIMode != "" {
			params["api_mode"] = r.APIMode
		}
		if r.ContextLength != 0 {
			params["context_length"] = r.ContextLength
		}
		if r.Key != "" {
			params["key"] = r.Key
		}
		if r.ClearKey {
			params["clear_key"] = true
		}
		if r.PriceInput != "" {
			params["price_input"], params["price_output"] = r.PriceInput, r.PriceOutput
		}
	}
	raw, err := c.call(ctx, method, params)
	if err != nil {
		var rpc *gateway.RPCError
		if errors.As(err, &rpc) {
			return Result{Status: StatusFailed, Message: rpc.Message}, nil
		}
		return Result{}, err
	}
	var got struct {
		Saved      string `json:"saved"`
		Removed    string `json:"removed"`
		Error      string `json:"error"`
		Found      int    `json:"found"`
		ProbeError string `json:"probe_error"`
	}
	if json.Unmarshal(raw, &got) != nil || got.Error != "" || (got.Saved == "" && got.Removed == "") {
		msg := got.Error
		if msg == "" {
			msg = "Hermes didn't say it saved it."
		}
		return Result{Status: StatusFailed, Message: msg}, nil
	}
	if r.Action == ActionRemove {
		return Result{Status: StatusApplied, Message: r.Name + " is removed."}, nil
	}
	return Result{Status: StatusApplied, Message: endpointSaved(r.Name, got.Found, got.ProbeError)}, nil
}

// endpointSaved says what a saved endpoint answered when Hermes asked it for its models.
func endpointSaved(name string, found int, probeError string) string {
	switch {
	case found == 1:
		return "Saved " + name + ". It lists 1 model, now in the picker."
	case found > 1:
		return fmt.Sprintf("Saved %s. It lists %d models, now in the picker.", name, found)
	case probeError != "":
		if len(probeError) > 200 {
			probeError = probeError[:200]
		}
		return "Saved " + name + ", but Hermes couldn't list its models: " + probeError
	}
	return "Saved " + name + ". Its models show in the picker."
}
