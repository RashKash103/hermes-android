package fakegateway

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"
)

// The hermes-android plugin's phone_location tool, as v1.0.8 runs ctx.request_client
// (gateway/session_plugin_rpc.py): plugin.request to the thread's viewers one at a time, each that
// declines passing it to the next, the first answer ending it. A message "/where <why>" stands in
// for the model's call.
func (s *Server) whereTurn(ctx context.Context, sess *session, why string) string {
	s.mu.Lock()
	viewers := make([]*conn, 0, len(sess.subs))
	for c := range sess.subs {
		viewers = append(viewers, c)
	}
	s.mu.Unlock()
	for _, c := range viewers {
		answer, ok := s.deviceRequest(ctx, sess, c, "plugin.request", map[string]any{
			"plugin": "hermes-android", "name": "location", "payload": map[string]any{"why": why},
		})
		if !ok {
			continue // declined: the next viewer
		}
		var r struct {
			OK    bool   `json:"ok"`
			Error string `json:"error"`
			Value struct {
				Latitude  float64 `json:"latitude"`
				Longitude float64 `json:"longitude"`
				Address   string  `json:"address"`
			} `json:"value"`
		}
		if json.Unmarshal(answer, &r) != nil {
			return "Your phone's answer made no sense."
		}
		if !r.OK {
			return "Your phone didn't share it: " + r.Error
		}
		where := fmt.Sprintf("You're at %.4f, %.4f", r.Value.Latitude, r.Value.Longitude)
		if a := strings.TrimSpace(r.Value.Address); a != "" {
			where += " (" + a + ")"
		}
		return where + "."
	}
	return "No phone answered."
}
