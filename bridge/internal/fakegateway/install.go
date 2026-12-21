package fakegateway

import (
	"encoding/json"
	"strings"
)

// The fake's MCP servers and plugins, which the installer's calls change, as Hermes v1.0.8's
// mcp.servers.add/remove, reload.mcp and plugins.manage do. Lists and calls share adminState's lock.

type fakeMCP struct {
	Name, URL, Command string
	Args               []string
}

type fakePlugin struct {
	Name, Description, Source string
	// Key is Hermes' registry key, category/name for bundled plugins in a category folder: names
	// collide across categories, keys don't. Empty means the name.
	Key     string
	Enabled bool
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
	a.mcp = []fakeMCP{{Name: "github", URL: "https://api.githubcopilot.com/mcp/"}}
	a.plugins = []fakePlugin{
		{Name: "hermes-android", Description: "Tells the Hermes Android bridge which prompts are open.", Source: "user", Enabled: true},
		{Name: "disk-cleanup", Description: "Auto-track and clean up ephemeral files.", Source: "bundled"},
		// Two plugins with one name, as Hermes has (a model provider and an image backend).
		{Name: "deepinfra", Key: "model-providers/deepinfra", Description: "DeepInfra models.", Source: "bundled", Enabled: true},
		{Name: "deepinfra", Key: "image-gen/deepinfra", Description: "DeepInfra image generation.", Source: "bundled"},
	}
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
			rows = append(rows, map[string]any{"name": m.Name, "transport": transport, "url": nullable(m.URL), "command": nullable(m.Command),
				"args": append([]string{}, m.Args...), "env": env, "auth": auth, "oauth_tokens_present": false,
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
			rows = append(rows, map[string]any{"name": m.Name, "transport": transport, "tools": tools, "connected": true,
				"disabled": false, "status": "connected", "needs_auth": false, "source": "config", "plugin": nil})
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
			name := p.Identifier[strings.LastIndex(p.Identifier, "/")+1:]
			name = strings.TrimSuffix(name, ".git")
			if find(name) >= 0 {
				return map[string]any{"ok": false, "error": "Plugin '" + name + "' already exists"}, nil, true
			}
			a.plugins = append(a.plugins, fakePlugin{Name: name, Description: "Installed from " + p.Identifier, Source: "user", Enabled: p.Enable})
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
