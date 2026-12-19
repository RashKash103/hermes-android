package fakegateway

import (
	"sort"
	"time"
)

// What the hermes-android plugin (hermes-plugin/hermes-android) adds to a real gateway: global
// plugin.hermes-android.* events with IDs only, and a method listing the prompts open now.

const (
	pluginEventPrefix   = "plugin.hermes-android."
	pluginPromptsMethod = "plugin.hermes-android.prompts"
)

func (s *Server) pluginEventLocked(event string, payload map[string]any) {
	if s.opts.NoPlugin {
		return
	}
	s.broadcastLocked(pluginEventPrefix+event, payload)
}

func (s *Server) pluginPromptLocked(sess *session, id string, p *prompt) map[string]any {
	return map[string]any{"session_id": sess.id, "prompt_id": id, "kind": p.kind,
		"execution_generation": p.generation, "opened_at": float64(p.opened.UnixMilli()) / 1000}
}

func (s *Server) promptSettledLocked(sess *session, id string) {
	s.pluginEventLocked("prompt.settled", map[string]any{"session_id": sess.id, "prompt_id": id})
}

func (s *Server) pluginPrompts() map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	type row struct {
		at time.Time
		v  map[string]any
	}
	var rows []row
	for _, sess := range s.sessions {
		for id, p := range sess.prompts {
			rows = append(rows, row{p.opened, s.pluginPromptLocked(sess, id, p)})
		}
	}
	sort.Slice(rows, func(i, j int) bool { return rows[i].at.Before(rows[j].at) })
	out := make([]any, 0, len(rows))
	for _, r := range rows {
		out = append(out, r.v)
	}
	return map[string]any{"prompts": out}
}
