package fakegateway

import (
	"encoding/json"
	"path"
	"slices"
	"strings"

	"github.com/RashKash103/hermes-android/bridge/internal/hermesplugin"
	"github.com/RashKash103/hermes-android/bridge/internal/keys"
)

// The fake's MCP servers and plugins, which the installer's calls change, as Hermes v1.0.8's
// mcp.servers.add/remove, reload.mcp and plugins.manage do. Lists and calls share adminState's lock.

type fakeMCP struct {
	Name, URL, Command string
	Args               []string
	// OAuth servers sign in (oauth.go).
	OAuth bool
}

type fakePlugin struct {
	Name, Description, Source string
	// Key is Hermes' registry key, category/name for bundled plugins in a category folder: names
	// collide across categories, keys don't. Empty means the name.
	Key     string
	Enabled bool
	// Env are the keys its manifest declares (requires_env).
	Env []string
}

func (p fakePlugin) key() string {
	if p.Key != "" {
		return p.Key
	}
	return p.Name
}

func (a *adminState) initInstalls() {
	if a.mcp != nil {
		return
	}
	a.mcpKeys = map[string]string{}
	a.mcp = []fakeMCP{{Name: "github", URL: "https://api.githubcopilot.com/mcp/"}, {Name: "calendar", URL: "https://calendar.example/mcp", OAuth: true}}
	a.oauth, a.signedIn = map[string]*fakeOAuth{}, map[string]bool{}
	a.plugins = []fakePlugin{
		{Name: "hermes-android", Description: "Tells the Hermes Android bridge which prompts are open.", Source: "user", Enabled: true},
		{Name: "disk-cleanup", Description: "Auto-track and clean up ephemeral files.", Source: "bundled"},
		// Two plugins with one name, as Hermes has (a model provider and an image backend).
		{Name: "deepinfra", Key: "model-providers/deepinfra", Description: "DeepInfra models.", Source: "bundled", Enabled: true},
		{Name: "deepinfra", Key: "image-gen/deepinfra", Description: "DeepInfra image generation.", Source: "bundled"},
		// A user plugin that asks for a key of its own, and for one Hermes reads itself.
		{Name: "notes-sync", Description: "Syncs notes with your notes app.", Source: "user", Enabled: true,
			Env: []string{"NOTES_SYNC_TOKEN", "OPENAI_API_KEY"}},
	}
	a.pluginEnv = map[string]string{}
	a.voice = map[string]string{"voice.voice_chat_mode": "auto", "tts.provider": "edge"}
}

// PluginEnv is what Hermes saved for a plugin's key, for tests.
func (s *Server) PluginEnv(name string) string {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	return s.admin.pluginEnv[name]
}

// VoiceSetting is what set_voice_settings saved under key, for tests.
func (s *Server) VoiceSetting(key string) string {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	return s.admin.voice[key]
}

// MCPReloads is how many times reload.mcp ran (with consent), for tests.
func (s *Server) MCPReloads() int {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	return s.admin.reloads
}

// MCPKey is the key Hermes stored for a server (env_var=value for set_api_key), for tests.
func (s *Server) MCPKey(name string) string {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	return s.admin.mcpKeys[name]
}

// InstallRequests are the requests the configured installer plugin received, for tests.
func (s *Server) InstallRequests() []string {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	return append([]string{}, s.admin.installs...)
}

// installCall answers the installer's calls; ok is false for any other method.
func (s *Server) installCall(method string, params json.RawMessage) (any, *rpcError, bool) {
	a := &s.admin
	a.mu.Lock()
	defer a.mu.Unlock()
	a.initInstalls()
	if res, ok := a.endpointCall(method, params); ok {
		return res, nil, true
	}
	switch method {
	case "mcp.servers.list":
		rows := []map[string]any{}
		for _, m := range a.mcp {
			transport, auth, env := "stdio", "none", []string{}
			if m.URL != "" {
				transport = "http"
			}
			if m.Name == "github" {
				auth, env = "bearer", []string{"MCP_GITHUB_API_KEY"}
			}
			var tokens any
			if m.OAuth {
				auth, tokens = "oauth", a.signedIn[m.Name]
			}
			rows = append(rows, map[string]any{"name": m.Name, "transport": transport, "url": nullable(m.URL), "command": nullable(m.Command),
				"args": append([]string{}, m.Args...), "env": env, "auth": auth, "oauth_tokens_present": tokens,
				"enabled": true, "tools": nil, "source": "config", "plugin": nil})
		}
		return map[string]any{"servers": rows}, nil, true
	case "mcp.servers.status":
		rows := []map[string]any{}
		for _, m := range a.mcp {
			transport, tools := "stdio", 3
			if m.URL != "" {
				transport = "http"
			}
			if m.Name == "github" {
				tools = 41
			}
			connected, status := true, "connected"
			if m.OAuth && !a.signedIn[m.Name] {
				connected, status, tools = false, "needs_auth", 0
			}
			rows = append(rows, map[string]any{"name": m.Name, "transport": transport, "tools": tools, "connected": connected,
				"disabled": false, "status": status, "needs_auth": !connected, "source": "config", "plugin": nil})
		}
		return map[string]any{"servers": rows, "checked_at": 1.79e9}, nil, true
	case "mcp.servers.add":
		var p struct {
			Name        string         `json:"name"`
			Config      map[string]any `json:"config"`
			BearerToken string         `json:"bearer_token"`
		}
		_ = json.Unmarshal(params, &p)
		if p.BearerToken != "" {
			a.mcpKeys[p.Name] = p.BearerToken
		}
		for _, m := range a.mcp {
			if m.Name == p.Name {
				return nil, &rpcError{Code: 4090, Message: "server '" + p.Name + "' already exists"}, true
			}
		}
		url, _ := p.Config["url"].(string)
		command, _ := p.Config["command"].(string)
		if url == "" && command == "" {
			return nil, &rpcError{Code: 4063, Message: "config must specify a 'url' (http) or 'command' (stdio), or a valid 'preset'"}, true
		}
		var args []string
		if raw, ok := p.Config["args"].([]any); ok {
			for _, x := range raw {
				if v, ok := x.(string); ok {
					args = append(args, v)
				}
			}
		}
		if strings.Contains(command, ";") {
			return nil, &rpcError{Code: 4001, Message: "server '" + p.Name + "' rejected: suspicious command/args configuration"}, true
		}
		a.mcp = append(a.mcp, fakeMCP{Name: p.Name, URL: url, Command: command, Args: args})
		return map[string]any{"ok": true, "name": p.Name}, nil, true
	case "mcp.servers.set_api_key":
		var p struct {
			Name   string `json:"name"`
			Value  string `json:"value"`
			EnvVar string `json:"env_var"`
		}
		_ = json.Unmarshal(params, &p)
		a.mcpKeys[p.Name] = p.EnvVar + "=" + p.Value
		return map[string]any{"ok": true, "name": p.Name}, nil, true
	case "mcp.servers.remove":
		var p struct {
			Name string `json:"name"`
		}
		_ = json.Unmarshal(params, &p)
		for i, m := range a.mcp {
			if m.Name == p.Name {
				a.mcp = append(a.mcp[:i], a.mcp[i+1:]...)
				return map[string]any{"ok": true, "name": p.Name}, nil, true
			}
		}
		return nil, &rpcError{Code: 4004, Message: "server '" + p.Name + "' not found"}, true
	case "mcp.servers.oauth.start", "mcp.servers.oauth.poll", "mcp.servers.oauth.callback", "mcp.servers.oauth.cancel":
		result, err := a.oauthCall(method, params)
		return result, err, true
	case "reload.mcp":
		var p struct {
			Confirm bool `json:"confirm"`
			Always  bool `json:"always"`
		}
		_ = json.Unmarshal(params, &p)
		if !p.Confirm || p.Always {
			return map[string]any{"status": "confirm_required", "message": "Reloading MCP resets the prompt cache."}, nil, true
		}
		a.reloads++
		return map[string]any{"status": "reloaded"}, nil, true
	case "plugins.manage":
		var p struct {
			Action     string `json:"action"`
			Identifier string `json:"identifier"`
			Name       string `json:"name"`
			Key        string `json:"key"`
			Enable     bool   `json:"enable"`
		}
		_ = json.Unmarshal(params, &p)
		find := func(name string) int {
			for i, pl := range a.plugins {
				if pl.Name == name || pl.key() == name {
					return i
				}
			}
			return -1
		}
		switch p.Action {
		case "", "list":
			rows := []map[string]any{}
			for _, pl := range a.plugins {
				status := "disabled"
				if pl.Enabled {
					status = "enabled"
				}
				rows = append(rows, map[string]any{"name": pl.Name, "key": pl.key(), "version": "0.1.0", "description": pl.Description,
					"source": pl.Source, "status": status})
			}
			bundled := 0
			for _, pl := range a.plugins {
				if pl.Source == "bundled" {
					bundled++
				}
			}
			return map[string]any{"ok": true, "plugins": rows, "user_count": len(rows) - bundled, "bundled_count": bundled}, nil, true
		case "install":
			// The folder's name for repo#folder, else the repository's, as Hermes names one without a manifest.
			repo, folder, _ := strings.Cut(p.Identifier, "#")
			name := strings.TrimSuffix(repo[strings.LastIndex(repo, "/")+1:], ".git")
			if folder != "" {
				name = folder[strings.LastIndex(folder, "/")+1:]
			}
			if find(name) >= 0 {
				return map[string]any{"ok": false, "error": "Plugin '" + name + "' already exists"}, nil, true
			}
			var env []string
			for _, e := range catalogEntries {
				if e["repo"] == repo && e["requires_env"] != nil {
					for _, v := range e["requires_env"].([]any) {
						env = append(env, v.(string))
					}
				}
			}
			a.plugins = append(a.plugins, fakePlugin{Name: name, Description: "Installed from " + p.Identifier, Source: "user", Enabled: p.Enable, Env: env})
			return map[string]any{"ok": true, "plugin_name": name, "enabled": p.Enable, "restart_required": true, "warnings": []any{}}, nil, true
		case "remove":
			i := find(p.Name)
			if i < 0 {
				return map[string]any{"ok": false, "error": "Plugin '" + p.Name + "' not found"}, nil, true
			}
			a.plugins = append(a.plugins[:i], a.plugins[i+1:]...)
			return map[string]any{"ok": true}, nil, true
		case "toggle":
			i := find(p.Key)
			if i < 0 {
				return map[string]any{"ok": false, "error": "Plugin '" + p.Key + "' not found"}, nil, true
			}
			a.plugins[i].Enabled = p.Enable
			return map[string]any{"ok": true, "restart_required": false}, nil, true
		}
		return map[string]any{"ok": false, "error": "unknown action"}, nil, true
	case "plugin.hermes-android.catalog":
		var p struct {
			Query    string `json:"query"`
			Category string `json:"category"`
			Offset   int    `json:"offset"`
			Limit    int    `json:"limit"`
		}
		_ = json.Unmarshal(params, &p)
		return fakePluginCatalog(p.Query, p.Category, p.Offset, p.Limit), nil, true
	case "plugin.hermes-android.preview_file":
		var p struct {
			Path string `json:"path"`
		}
		_ = json.Unmarshal(params, &p)
		if path.Base(p.Path) == "station.html" {
			return map[string]any{"name": "station.html", "kind": "html", "text": fakeStationPage}, nil, true
		}
		if strings.TrimSuffix(path.Base(p.Path), "`") != "forecast.html" {
			return map[string]any{"error": "That file isn't in Hermes' working folder, so the app doesn't open it."}, nil, true
		}
		return map[string]any{"name": "forecast.html", "kind": "html", "text": fakeForecastPage}, nil, true
	case "plugin.hermes-android.catalog_readme":
		var p struct {
			Name string `json:"name"`
		}
		_ = json.Unmarshal(params, &p)
		for _, e := range catalogEntries {
			if e["name"] == p.Name {
				if md, ok := catalogReadmes[p.Name]; ok {
					return map[string]any{"name": p.Name, "markdown": md, "url": e["repo"].(string) + "/blob/" + strings.Repeat("c", 40) + "/README.md", "truncated": false}, nil, true
				}
				return map[string]any{"error": "This plugin has no README to show here."}, nil, true
			}
		}
		return map[string]any{"error": "'" + p.Name + "' isn't in Hermes' plugin catalog."}, nil, true
	case "plugin.hermes-android.voice_settings":
		rows := []map[string]any{}
		for _, v := range hermesplugin.VoiceSettings() {
			// As voice_settings.py lists them: the file's entry, with the value Hermes has now.
			row := map[string]any{"key": v.Key, "group": v.Group, "label": v.Label, "value": a.voice[v.Key], "default": v.Default}
			if len(v.Choices) > 0 {
				row["choices"] = v.Choices
			}
			if len(v.Suggest) > 0 {
				row["suggest"] = v.Suggest
			}
			if v.When != "" {
				row["when"] = v.When
			}
			if v.More != "" {
				row["more"] = v.More
			}
			if v.Language {
				row["language"] = true
			}
			rows = append(rows, row)
		}
		return map[string]any{"settings": rows, "managed": false}, nil, true
	case "plugin.hermes-android.set_voice_settings":
		var p struct {
			Values map[string]string `json:"values"`
		}
		_ = json.Unmarshal(params, &p)
		saved := []string{}
		for k, v := range p.Values {
			if err := hermesplugin.VoiceSettingValue(k, v); err != nil {
				return map[string]any{"error": err.Error()}, nil, true
			}
			saved = append(saved, k)
		}
		for k, v := range p.Values {
			a.voice[k] = v
		}
		slices.Sort(saved)
		return map[string]any{"saved": saved}, nil, true
	case "plugin.hermes-android.hermes_keys":
		rows := []map[string]any{}
		for _, k := range hermesplugin.HermesKeys() {
			row := map[string]any{"name": k.Name, "group": k.Group, "set": a.pluginEnv[k.Name] != ""}
			if v := a.pluginEnv[k.Name]; v != "" {
				row["fingerprint"] = keys.Fingerprint(v)
			}
			rows = append(rows, row)
		}
		return map[string]any{"keys": rows}, nil, true
	case "plugin.hermes-android.set_hermes_keys":
		var p struct {
			Values map[string]string `json:"values"`
		}
		_ = json.Unmarshal(params, &p)
		saved := []string{}
		for name := range p.Values {
			if err := hermesplugin.HermesKeyName(name); err != nil {
				return map[string]any{"error": err.Error()}, nil, true
			}
			saved = append(saved, name)
		}
		for name, value := range p.Values {
			a.pluginEnv[name] = value
		}
		slices.Sort(saved)
		return map[string]any{"saved": saved}, nil, true
	case "plugin.hermes-android.plugin_keys", "plugin.hermes-android.set_plugin_keys":
		var p struct {
			Name   string            `json:"name"`
			Values map[string]string `json:"values"`
		}
		_ = json.Unmarshal(params, &p)
		var pl *fakePlugin
		for i := range a.plugins {
			if a.plugins[i].Name == p.Name && a.plugins[i].Source == "user" {
				pl = &a.plugins[i]
			}
		}
		if pl == nil {
			return map[string]any{"error": "'" + p.Name + "' isn't one of the plugins installed in Hermes."}, nil, true
		}
		if method == "plugin.hermes-android.plugin_keys" {
			rows := []map[string]any{}
			for _, name := range pl.Env {
				row := map[string]any{"name": name, "description": "", "url": "", "secret": true, "required": true, "set": a.pluginEnv[name] != ""}
				if err := hermesplugin.PluginKeyName(name); err != nil {
					row["refused"], row["set"] = err.Error()+".", false
				}
				rows = append(rows, row)
			}
			return map[string]any{"plugin": p.Name, "keys": rows}, nil, true
		}
		saved := []string{}
		for name, value := range p.Values {
			if !slices.Contains(pl.Env, name) {
				return map[string]any{"error": p.Name + " doesn't ask for " + name + "."}, nil, true
			}
			if err := hermesplugin.PluginKeyName(name); err != nil || value == "" {
				return map[string]any{"error": name + " is one Hermes reads itself; set it on Hermes' side."}, nil, true
			}
			saved = append(saved, name)
		}
		for name, value := range p.Values {
			a.pluginEnv[name] = value
		}
		slices.Sort(saved)
		return map[string]any{"saved": saved}, nil, true
	case "plugin.config-repo.install":
		// A stand-in installer plugin that proposes each change for review.
		a.installs = append(a.installs, string(params))
		var p struct {
			Action, Name string
		}
		_ = json.Unmarshal(params, &p)
		return map[string]any{"status": "proposed", "message": "Opened a pull request to " + p.Action + " " + p.Name + ".",
			"url": "https://git.example/config/pull/7"}, nil, true
	}
	return nil, nil, false
}

// catalogEntries stands in for Hermes' plugin catalog: a few entries, official first.
var catalogEntries = []map[string]any{
	{"name": "spotify", "title": "Spotify", "tier": "official", "category": "tools", "maintainer": "Nous Research",
		"description": "Play, queue and search music on your Spotify account.", "version": "1.2.0",
		"repo": "https://github.com/example/hermes-spotify", "requires_env": []any{"SPOTIFY_CLIENT_ID"}},
	{"name": "home-assistant", "title": "Home Assistant", "tier": "verified", "category": "automation", "maintainer": "Home folks",
		"description": "Lights, locks and scenes through your Home Assistant.", "repo": "https://github.com/example/plugins",
		"subdir": "home-assistant", "requires_env": []any{"HASS_TOKEN"}, "reserved_env": []any{"HASS_TOKEN"}},
	{"name": "weather", "title": "Weather", "tier": "community", "category": "web", "maintainer": "someone",
		"description": "Forecasts for any city, from Open-Meteo. No key needed.", "repo": "https://github.com/example/hermes-weather",
		"known_issues": []any{"Hourly forecasts can lag by an hour."}, "readme": true,
		"image": "https://raw.githubusercontent.com/example/hermes-weather/cccc/docs/banner.png",
		"screenshots": []any{
			"https://raw.githubusercontent.com/example/hermes-weather/cccc/docs/phone.png",
			"https://raw.githubusercontent.com/example/hermes-weather/cccc/docs/desktop.png",
		}},
}

// fakeForecastPage stands in for a skill's ::preview page: themed by the frame's variables, sized by
// its content, with a button that sends a prompt back (data-hermes-send).
const fakeForecastPage = `<!DOCTYPE html><html><head><style>
.card{border:1px solid var(--border);border-radius:16px;padding:16px;background:var(--card)}
.t{font-size:40px;color:var(--foreground)}.s{color:var(--muted-foreground)}
</style></head><body><div class="card"><div class="t" id="t">21°C</div><div class="s">Lisbon · sunny</div>
<button data-hermes-send="And tomorrow?">Tomorrow</button></div></body></html>`

// fakeStationPage stands in for a page the agent opens in the preview pane, which loads its data from
// a site: one that never answers (RFC 2606), so a test needs no network.
const fakeStationPage = `<!DOCTYPE html><html><head><title>Station</title></head><body style="font:18px sans-serif;padding:16px">
<h1>Station report</h1><p id="s">Loading</p>
<script>fetch("https://api.station.example/latest").catch(function(){document.getElementById("s").textContent="No reading"})</script>
</body></html>`

// showPane is the agent opening a page beside the chat (desktop_preview): the event as it opens,
// and the call, which is what the stored thread keeps.
func (s *Server) showPane(sess *session) {
	const file = "/opt/data/workspace/station.html"
	s.toolCall(sess, "desktop_preview", "Station", map[string]any{"action": "open", "url": file, "label": "Station"},
		`{"success": true, "url": "`+file+`", "label": "Station"}`,
		func() { s.publish(sess, "preview.open", map[string]any{"url": file, "label": "Station"}) })
}

// catalogReadmes are the READMEs catalog_readme returns, as the plugin cleans them.
var catalogReadmes = map[string]string{
	"weather": "# Weather\n\nAsk Hermes for **the forecast** anywhere.\n\n## Setup\n\nNothing to set: it uses " +
		"[Open-Meteo](https://open-meteo.com), which needs no key.\n\n- Current conditions\n- Hourly and daily forecasts\n\n" +
		"```\nweather Lisbon\n```\n",
}

func fakePluginCatalog(query, category string, offset, limit int) map[string]any {
	if limit < 1 || limit > 50 {
		limit = 20
	}
	var out []any
	categories := map[string]int{}
	for _, e := range catalogEntries {
		text := strings.ToLower(e["name"].(string) + " " + e["title"].(string) + " " + e["description"].(string))
		hit := true
		for _, w := range strings.Fields(strings.ToLower(query)) {
			hit = hit && strings.Contains(text, w)
		}
		if !hit {
			continue
		}
		categories[e["category"].(string)]++
		if category != "" && e["category"] != category {
			continue
		}
		v := map[string]any{"sha": strings.Repeat("c", 40), "docs_url": "", "version": "", "requires_env": []any{}, "known_issues": []any{}, "subdir": "",
			"image": "", "screenshots": []any{}, "readme": false}
		for k, x := range e {
			v[k] = x
		}
		v["source"] = e["repo"]
		if sub, _ := e["subdir"].(string); sub != "" {
			v["source"] = e["repo"].(string) + "#" + sub
		}
		out = append(out, v)
	}
	total := len(out)
	if offset > len(out) {
		offset = len(out)
	}
	out = out[offset:min(len(out), offset+limit)]
	if out == nil {
		out = []any{}
	}
	return map[string]any{"entries": out, "total": total, "categories": categories}
}
