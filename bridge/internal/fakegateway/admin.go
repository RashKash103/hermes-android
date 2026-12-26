package fakegateway

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"strings"
	"sync"
	"time"
)

// What the app's Usage and Memory & Learning screens read: the plugin's usage, memory status,
// learning graph and soul, a learned node's text, and the MCP servers and plugins Hermes has. Fixed
// sample data, shaped as Hermes v1.0.8 and the plugin's admin.py answer.

var fakeLearning = map[string]string{
	"release-tracker":       "---\nname: release-tracker\n---\nTrack game, movie and TV releases.",
	"memory:profile:0:a1b2": "Prefers short, concise answers.",
	"memory:memory:0:c3d4":  "Video games: always PC (Steam).",
}

const fakeSoul = "You are Hermes Agent. Be direct: match the length of your reply to the weight of the ask."

// adminState is what the app's edits change: the soul, the learned memory entries, the curator's
// pause. It starts as the sample data.
type adminState struct {
	mu      sync.Mutex
	started bool
	soul    string
	learned map[string]string
	paused  bool
	// install.go's
	mcp     []fakeMCP
	plugins []fakePlugin
	reloads int
	mcpKeys map[string]string
	// pluginEnv is what set_plugin_keys saved, by variable.
	pluginEnv map[string]string
	// voice is what set_voice_settings saved, by dotted key.
	voice map[string]string
	// endpoints.go's: custom model endpoints, and those a refreshed model.options listed.
	endpoints []fakeEndpoint
	refreshed map[string]bool
	installs  []string
	// oauth.go's: sign-ins in flight, and the servers signed in.
	oauth    map[string]*fakeOAuth
	signedIn map[string]bool
}

func (a *adminState) init() {
	if !a.started {
		a.started, a.soul, a.learned = true, fakeSoul, map[string]string{}
		for k, v := range fakeLearning {
			a.learned[k] = v
		}
	}
}

func sha(text string) string {
	sum := sha256.Sum256([]byte(text))
	return hex.EncodeToString(sum[:])
}

// Soul is the soul as the app's edits left it, for tests.
func (s *Server) Soul() string {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	s.admin.init()
	return s.admin.soul
}

// Learned is a learned node's text as the app's edits left it, and whether there is one, for tests.
func (s *Server) Learned(id string) (string, bool) {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	s.admin.init()
	v, ok := s.admin.learned[id]
	return v, ok
}

// CuratorPaused is the curator's pause as the app's edits left it, for tests.
func (s *Server) CuratorPaused() bool {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	return s.admin.paused
}

// adminEdit answers the plugin's edit calls, which only the bridge makes, as admin.py does.
func (s *Server) adminEdit(method string, params json.RawMessage) (any, bool) {
	a := &s.admin
	a.mu.Lock()
	defer a.mu.Unlock()
	a.init()
	switch method {
	case "plugin.hermes-android.soul_write":
		var p struct {
			Text *string `json:"text"`
			Base *string `json:"base"`
		}
		if json.Unmarshal(params, &p) != nil || p.Text == nil || p.Base == nil {
			return map[string]any{"error": "text and base are required"}, true
		}
		if *p.Base != sha(a.soul) {
			return map[string]any{"error": "The soul changed since you opened it", "stale": true}, true
		}
		a.soul = *p.Text
		return map[string]any{"ok": true, "sha256": sha(a.soul)}, true
	case "plugin.hermes-android.memory_change":
		var p struct {
			ID      string  `json:"id"`
			Content *string `json:"content"`
		}
		_ = json.Unmarshal(params, &p)
		if !strings.HasPrefix(p.ID, "memory:") {
			return map[string]any{"error": "Only memory entries can be changed here"}, true
		}
		if _, ok := a.learned[p.ID]; !ok {
			return map[string]any{"error": "memory node id is stale — refresh the graph", "stale": true}, true
		}
		if p.Content == nil {
			delete(a.learned, p.ID)
			return map[string]any{"ok": true, "message": "deleted memory"}, true
		}
		a.learned[p.ID] = *p.Content
		return map[string]any{"ok": true, "message": "updated memory"}, true
	case "plugin.hermes-android.curator_pause":
		var p struct {
			Paused *bool `json:"paused"`
		}
		if json.Unmarshal(params, &p) != nil || p.Paused == nil {
			return map[string]any{"error": "paused must be true or false"}, true
		}
		a.paused = *p.Paused
		return map[string]any{"ok": true, "paused": a.paused}, true
	}
	return nil, false
}

func (s *Server) adminCall(method string, params json.RawMessage) (any, *rpcError, bool) {
	plugin := func(v any) (any, *rpcError, bool) {
		if s.opts.NoPlugin {
			return nil, unknownMethod(method), true
		}
		return v, nil, true
	}
	if v, ok := s.adminEdit(method, params); ok {
		return plugin(v)
	}
	if v, e, ok := s.installCall(method, params); ok {
		return v, e, ok
	}
	s.admin.mu.Lock()
	s.admin.init()
	soul, paused := s.admin.soul, s.admin.paused
	learned := map[string]string{}
	for k, v := range s.admin.learned {
		learned[k] = v
	}
	s.admin.mu.Unlock()
	switch method {
	case "plugin.hermes-android.usage":
		var p struct {
			Days int `json:"days"`
		}
		_ = json.Unmarshal(params, &p)
		if p.Days == 0 {
			p.Days = 30
		}
		today := time.Now()
		daily := []map[string]any{}
		for i, cost := range []float64{0.40, 0.18, 0.19, 0.42, 0.05, 0.05, 1.00} {
			daily = append(daily, map[string]any{
				"day": today.AddDate(0, 0, i-6).Format("2006-01-02"), "input_tokens": 9000.0 * (cost + 0.1), "output_tokens": 800.0,
				"cache_read_tokens": 150000.0 * cost, "reasoning_tokens": 300.0, "estimated_cost": cost, "actual_cost": 0.0,
				"sessions": 2.0, "api_calls": 8.0,
			})
		}
		return plugin(map[string]any{
			"days": p.Days,
			"totals": map[string]any{"input_tokens": 47000.0, "output_tokens": 26000.0, "cache_read_tokens": 2.5e6, "reasoning_tokens": 3600.0,
				"estimated_cost": 4.55, "actual_cost": 0.0, "sessions": 41.0, "api_calls": 151.0},
			"daily": daily,
			"models": []map[string]any{{"model": "claude-opus-5-5", "input_tokens": 49000.0, "output_tokens": 27000.0,
				"estimated_cost": 4.83, "sessions": 40.0, "api_calls": 165.0}},
			"tasks": []map[string]any{
				{"task": "background_review", "input_tokens": 2000.0, "output_tokens": 400.0, "estimated_cost": 0.19, "api_calls": 6.0, "models": []string{"claude-opus-5-5"}},
				{"task": "prompt_suggestion", "input_tokens": 300.0, "output_tokens": 79.0, "estimated_cost": 0.06, "api_calls": 4.0, "models": []string{"claude-opus-5-5"}},
			},
			"skills": []map[string]any{{"skill": "release-tracker", "loads": 1.0, "edits": 0.0}, {"skill": "hermes-agent", "loads": 1.0, "edits": 0.0}},
			"tools":  []map[string]any{{"tool": "terminal", "calls": 92.0}, {"tool": "web_search", "calls": 33.0}, {"tool": "read_file", "calls": 4.0}},
			"insights": map[string]any{
				"overview": map[string]any{"total_sessions": 5.0, "total_messages": 48.0, "user_messages": 22.0, "assistant_messages": 26.0,
					"total_tool_calls": 129.0, "total_hours": 2.5, "avg_session_duration": 1800.0, "avg_messages_per_session": 9.6},
				"models_without_pricing": []string{},
				"platforms":              []map[string]any{{"platform": "gui", "sessions": 4.0, "messages": 40.0}, {"platform": "matrix", "sessions": 1.0, "messages": 8.0}},
				"top":                    []map[string]any{{"label": "Most tool calls", "value": "92 calls", "date": "Dec 20"}},
				"starts":                 usageStarts(),
			},
		})
	case "plugin.hermes-android.memory_status":
		return plugin(map[string]any{
			"files": map[string]any{"memory": 2048, "user": 1024}, "provider": "",
			"curator": map[string]any{"enabled": true, "paused": paused, "interval_hours": 168, "last_run_at": "2026-12-17T18:56:00", "run_count": 3},
		})
	case "plugin.hermes-android.learning":
		nodes := []map[string]any{
			{"id": "release-tracker", "label": "release-tracker", "kind": "skill", "category": "productivity", "timestamp": 1.79e9, "use_count": 14, "state": "active", "pinned": false, "source": "agent"},
		}
		edges := []map[string]any{}
		for _, m := range []struct{ id, source string }{{"memory:profile:0:a1b2", "user"}, {"memory:memory:0:c3d4", "memory"}} {
			text, ok := learned[m.id]
			if !ok {
				continue
			}
			nodes = append(nodes, map[string]any{"id": m.id, "label": strings.TrimSuffix(text, "."), "kind": "memory", "category": "memory",
				"timestamp": nil, "use_count": 0, "state": "active", "pinned": false, "source": m.source})
			if m.id == "memory:memory:0:c3d4" {
				edges = append(edges, map[string]any{"source": "release-tracker", "target": m.id})
			}
		}
		return plugin(map[string]any{
			"nodes":    nodes,
			"edges":    edges,
			"clusters": []map[string]any{{"category": "productivity", "count": 1}, {"category": "memory", "count": len(nodes) - 1}},
			"stats":    map[string]any{"learned_skills": 1, "memory_nodes": len(nodes) - 1},
		})
	case "plugin.hermes-android.approval_rules":
		return map[string]any{"mode": "manual", "rules": []map[string]any{
			{"rule": "send_message(target=telegram:*)", "verb": "deny"},
			{"rule": "mcp_gmail_*", "verb": "ask"},
			{"rule": "read_file", "verb": "allow"},
		}}, nil, true
	case "plugin.hermes-android.soul":
		return plugin(map[string]any{"soul": soul, "truncated": false, "sha256": sha(soul)})
	case "learning.detail":
		var p struct {
			ID string `json:"id"`
		}
		_ = json.Unmarshal(params, &p)
		text, ok := learned[p.ID]
		if !ok {
			return map[string]any{"ok": false, "message": "not found"}, nil, true
		}
		kind := "skill"
		if len(p.ID) > 7 && p.ID[:7] == "memory:" {
			kind = "memory"
		}
		return map[string]any{"ok": true, "kind": kind, "id": p.ID, "label": p.ID, "content": text}, nil, true
	}
	return nil, nil, false
}

// usageStarts is when the fake's threads began: one a day over the last five days.
func usageStarts() []float64 {
	var out []float64
	for d := 0; d < 5; d++ {
		out = append(out, float64(time.Now().Add(-time.Duration(d)*24*time.Hour).Unix()))
	}
	return out
}
