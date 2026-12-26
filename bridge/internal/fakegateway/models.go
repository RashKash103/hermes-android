package fakegateway

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"strings"
)

// The fake's model catalog: two providers, one model with reasoning levels, and one whose
// selection guard asks for confirmation, like Hermes' cost guard
// (gateway/session_mutation_model.py _selection_guard_refusal).
const (
	defaultModel    = "fake-model"
	defaultProvider = "fake"
	guardedModel    = "fake-model-large"
)

var catalog = []map[string]any{
	{
		"slug": "fake", "name": "Fake", "models": []string{defaultModel, guardedModel, "fake-model-old"},
		"total_models": 3, "authenticated": true, "auth_type": "api_key",
		"unavailable_models": []string{"fake-model-old"},
		"capabilities": map[string]any{
			guardedModel: map[string]any{"fast": false, "reasoning": true, "reasoning_efforts": []string{"low", "medium", "high", "xhigh"}},
		},
		"pricing": map[string]any{
			defaultModel: map[string]any{"input": "$0.50", "output": "$1.50", "free": false},
			guardedModel: map[string]any{"input": "$15.00", "output": "$75.00", "free": false},
		},
	},
	{
		"slug": "other", "name": "Other Labs", "models": []string{"other/mini"},
		"total_models": 1, "authenticated": true, "auth_type": "oauth",
		"pricing": map[string]any{"other/mini": map[string]any{"free": true}},
	},
}

func providerOf(model string) string {
	for _, p := range catalog {
		for _, m := range p["models"].([]string) {
			if m == model {
				return p["slug"].(string)
			}
		}
	}
	return ""
}

func (s *Server) modelOptions(sessionID string, refresh bool) (any, *rpcError) {
	model, provider := defaultModel, defaultProvider
	if sessionID != "" {
		s.mu.Lock()
		sess := s.sessions[sessionID]
		if sess != nil {
			model, provider = sess.route()
		}
		s.mu.Unlock()
		if sess == nil {
			return nil, refusal("not_found", nil)
		}
	}
	rows := make([]map[string]any, 0, len(catalog))
	for _, p := range catalog {
		row := map[string]any{}
		for k, v := range p {
			row[k] = v
		}
		row["is_current"] = p["slug"] == provider
		rows = append(rows, row)
	}
	for _, row := range s.endpointRows(refresh) {
		row["is_current"] = row["slug"] == provider
		rows = append(rows, row)
	}
	return map[string]any{"model": model, "provider": provider, "providers": rows}, nil
}

func (sess *session) route() (model, provider string) {
	if sess.model == "" {
		return defaultModel, defaultProvider
	}
	return sess.model, sess.provider
}

// infoLocked is the session's live info: the snapshot's info and the session.info event payload.
func (sess *session) infoLocked() map[string]any {
	model, provider := sess.route()
	return map[string]any{
		"desktop_protocol": "hermes-gateway-v1", "source": sess.source, "title": sess.title,
		"model": model, "provider": provider, "reasoning_effort": sess.effort,
	}
}

func (s *Server) publishInfoLocked(sess *session) {
	info := sess.infoLocked()
	info["revision"] = sess.revision
	info["execution_generation"] = sess.generation
	s.publishLocked(sess, "session.info", info)
}

// pickModelLocked applies session.mutate operation model.
func (s *Server) pickModelLocked(sess *session, payload json.RawMessage) (map[string]any, *rpcError) {
	var p map[string]string
	if err := json.Unmarshal(payload, &p); err != nil || strings.TrimSpace(p["model"]) == "" {
		return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload.model"}})
	}
	for k := range p {
		if k != "model" && k != "provider" && k != "confirm" && k != "reasoning" {
			return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload." + k}})
		}
	}
	model := p["model"]
	provider := providerOf(model)
	if provider == "" {
		provider = s.endpointOf(model)
	}
	if provider == "" || (p["provider"] != "" && p["provider"] != provider) || model == "fake-model-old" {
		return nil, refusal("model_resolution_failed", nil)
	}
	if model == guardedModel {
		sum := sha256.Sum256(fmt.Appendf(nil, "%s|%s|%d", sess.id, model, sess.revision))
		token := hex.EncodeToString(sum[:])
		if p["confirm"] != token {
			return map[string]any{
				"status": "confirmation_required", "confirm_required": true, "confirm": token,
				"target_model": model, "target_provider": provider,
				"confirm_message": "fake-model-large costs $15.00 in and $75.00 out per million tokens, 30x the current model.",
				"warnings":        []map[string]any{{"kind": "cost", "title": "Expensive model", "message": "fake-model-large costs $15.00 in and $75.00 out per million tokens, 30x the current model."}},
			}, nil
		}
	}
	sess.model, sess.provider = model, provider
	if r := p["reasoning"]; r != "" {
		sess.effort = r
	} else if model != guardedModel {
		sess.effort = ""
	}
	sess.revision++
	s.publishInfoLocked(sess)
	return map[string]any{"session_id": sess.id, "operation": "model", "revision": sess.revision, "model": model, "provider": provider, "applied": true}, nil
}

var efforts = map[string]bool{"minimal": true, "low": true, "medium": true, "high": true, "xhigh": true, "max": true}

// setEffortLocked applies session.mutate operation reasoning: payload {effort: level or null}.
func (s *Server) setEffortLocked(sess *session, payload json.RawMessage) (map[string]any, *rpcError) {
	var p struct {
		Effort *string `json:"effort"`
	}
	raw := map[string]json.RawMessage{}
	if json.Unmarshal(payload, &raw) != nil || json.Unmarshal(payload, &p) != nil || len(raw) != 1 || raw["effort"] == nil {
		return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload.effort"}})
	}
	switch {
	case p.Effort == nil:
		sess.effort = ""
	case efforts[strings.ToLower(*p.Effort)]:
		sess.effort = strings.ToLower(*p.Effort)
	default:
		return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload.effort"}})
	}
	sess.revision++
	s.publishInfoLocked(sess)
	return map[string]any{"session_id": sess.id, "operation": "reasoning", "revision": sess.revision, "effort": p.Effort, "applied": true}, nil
}
