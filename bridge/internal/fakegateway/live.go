package fakegateway

import (
	"encoding/json"
	"fmt"
	"time"
)

// liveEvery is how many seconds the "/live" dashboard says a copy stays fresh.
const liveEvery = 300

var liveCities = []string{"Oslo", "Lisbon", "Tokyo"}

// liveBoard is what the "/live" dashboard's script prints: which city, and how often it has run.
func liveBoard(city, since string, run int) string {
	sub := "Hourly, from the monitoring station"
	if since != "" {
		sub += ", since " + since
	}
	b, _ := json.Marshal(map[string]any{"title": "City air", "subtitle": sub, "sections": []any{
		map[string]any{"type": "stats", "items": []any{
			map[string]any{"label": "City", "value": city},
			map[string]any{"label": "Air quality", "value": fmt.Sprint(20 + len(city)*3), "tone": "good", "caption": "index, lower is better"},
		}},
		map[string]any{"type": "text", "markdown": fmt.Sprintf("Reading %d for %s", run, city)},
	}})
	return string(b)
}

// showLive is "/live": a dashboard with a script of its own (refresh.py), so opening it, its
// refresh button and its filters redraw it with no turn.
func (s *Server) showLive(sess *session) {
	s.showArtifactCall(sess, "City air", "dashboard", "city-air", liveBoard(liveCities[0], "", 0))
	s.mu.Lock()
	s.artifacts["city-air"]["refresh"] = map[string]any{"every": liveEvery, "inputs": []any{
		map[string]any{"key": "city", "label": "City", "type": "select", "options": liveCities, "default": liveCities[0]},
		map[string]any{"key": "since", "label": "Since", "type": "date"},
	}}
	s.mu.Unlock()
}

// refreshArtifact is plugin.hermes-android.refresh_artifact, for the "/live" dashboard. The stored
// maps are read by other calls, so a run stores a new one.
func (s *Server) refreshArtifact(params json.RawMessage) (any, *rpcError) {
	var p struct {
		ID     string            `json:"id"`
		Inputs map[string]string `json:"inputs"`
		Force  bool              `json:"force"`
	}
	if e := decode(params, []string{"id", "inputs", "force"}, &p); e != nil {
		return nil, e
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	a, ok := s.artifacts[p.ID]
	if !ok {
		return map[string]any{"error": "not_found"}, nil
	}
	if a["refresh"] == nil {
		return map[string]any{"error": "not_live"}, nil
	}
	city, since := liveCities[0], p.Inputs["since"]
	if c, given := p.Inputs["city"]; given {
		city = c
	}
	kept := city == liveCities[0] && since == ""
	now := float64(time.Now().UnixMilli()) / 1000
	if at, _ := a["refreshed_at"].(float64); kept && !p.Force && now-at < liveEvery {
		return map[string]any{"artifact": a}, nil
	}
	s.liveRuns++
	next := map[string]any{}
	for k, v := range a {
		next[k] = v
	}
	next["content"], next["refreshed_at"] = liveBoard(city, since, s.liveRuns), now
	if kept {
		next["version"], next["updated_at"] = a["version"].(int)+1, now
		s.artifacts[p.ID] = next
		s.keepFile(next)
	}
	return map[string]any{"artifact": next}, nil
}
