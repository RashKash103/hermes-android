package fakegateway

import (
	"encoding/json"
	"fmt"
	"strconv"
	"strings"

	"github.com/RashKash103/hermes-android/bridge/internal/hermesplugin"
	"github.com/RashKash103/hermes-android/bridge/internal/keys"
)

// The fake's custom model endpoints, as the hermes-android plugin's endpoints.py keeps them in
// Hermes' providers: one written by hand on Hermes' side, and those the phone adds (app-<name>).
// A refreshed model.options "discovers" a model for an endpoint with none typed, as Hermes asks
// the endpoint's /v1/models; so does saving one, as endpoints.py asks it at once. Each endpoint's
// /v1/models prices its models (endpoint_prices): the hand-set one's own does; the phone's are
// priced only as the user typed.

type fakeEndpoint struct {
	ID, Label, URL, APIMode string
	Models                  []string
	Context                 int
	Key                     string
	// PriceIn and PriceOut are what the user typed, dollars per million tokens.
	PriceIn, PriceOut string
}

func (a *adminState) initEndpoints() {
	if a.endpoints == nil {
		a.endpoints = []fakeEndpoint{{ID: "my-proxy", Label: "My proxy", URL: "https://llm.example.com/v1", Models: []string{"proxy-large"}, Key: "hand-set"}}
	}
}

// EndpointKey is the key Hermes keeps for the phone's endpoint name, for tests.
func (s *Server) EndpointKey(name string) string {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	s.admin.initEndpoints()
	for _, e := range s.admin.endpoints {
		if e.ID == hermesplugin.EndpointPrefix+name {
			return e.Key
		}
	}
	return ""
}

func (e fakeEndpoint) models(refresh bool) []string {
	if len(e.Models) == 0 && refresh {
		return []string{strings.TrimPrefix(e.ID, hermesplugin.EndpointPrefix) + "-chat"}
	}
	return e.Models
}

// endpointRows are model.options' rows for the endpoints, after the fake's own providers.
func (s *Server) endpointRows(refresh bool) []map[string]any {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	s.admin.initEndpoints()
	rows := []map[string]any{}
	for _, e := range s.admin.endpoints {
		m := e.models(refresh || s.admin.refreshed[e.ID])
		if refresh {
			if s.admin.refreshed == nil {
				s.admin.refreshed = map[string]bool{}
			}
			s.admin.refreshed[e.ID] = true
		}
		rows = append(rows, map[string]any{"slug": e.ID, "name": e.Label, "models": m, "total_models": len(m), "authenticated": true, "auth_type": "api_key"})
	}
	return rows
}

// endpointOf is the endpoint serving model, if one does.
func (s *Server) endpointOf(model string) string {
	for _, row := range s.endpointRows(false) {
		for _, m := range row["models"].([]string) {
			if m == model {
				return row["slug"].(string)
			}
		}
	}
	return ""
}

func (a *adminState) endpointCall(method string, params json.RawMessage) (any, bool) {
	a.initEndpoints()
	switch method {
	case "plugin.hermes-android.endpoints":
		rows := []map[string]any{}
		for _, e := range a.endpoints {
			mine := strings.HasPrefix(e.ID, hermesplugin.EndpointPrefix)
			key := map[string]any{"set": e.Key != ""}
			if mine && e.Key != "" {
				key["fingerprint"] = keys.Fingerprint(e.Key)
			}
			name := e.ID
			if mine {
				name = strings.TrimPrefix(e.ID, hermesplugin.EndpointPrefix)
			}
			row := map[string]any{"id": e.ID, "name": name, "label": e.Label, "base_url": e.URL, "api_mode": e.APIMode,
				"models": append([]string{}, e.Models...), "context_length": e.Context, "key": key, "editable": mine}
			if e.PriceIn != "" {
				row["price"] = map[string]string{"input": e.PriceIn, "output": e.PriceOut}
			}
			rows = append(rows, row)
		}
		return map[string]any{"endpoints": rows, "managed": false}, true
	case "plugin.hermes-android.set_endpoint":
		var p struct {
			Name     string   `json:"name"`
			Label    string   `json:"label"`
			BaseURL  string   `json:"base_url"`
			APIMode  string   `json:"api_mode"`
			Models   []string `json:"models"`
			Context  int      `json:"context_length"`
			Key      *string  `json:"key"`
			ClearKey bool     `json:"clear_key"`
			PriceIn  string   `json:"price_input"`
			PriceOut string   `json:"price_output"`
		}
		if json.Unmarshal(params, &p) != nil || hermesplugin.EndpointName(p.Name) != nil || !strings.HasPrefix(p.BaseURL, "https://") {
			return map[string]any{"error": "Not an endpoint the phone may set."}, true
		}
		id := hermesplugin.EndpointPrefix + p.Name
		e := fakeEndpoint{ID: id, Label: p.Label, URL: p.BaseURL, APIMode: p.APIMode, Models: p.Models, Context: p.Context, PriceIn: p.PriceIn, PriceOut: p.PriceOut}
		if e.Label == "" {
			e.Label = p.Name
		}
		i := -1
		for j, old := range a.endpoints {
			if old.ID == id {
				i = j
			}
		}
		if i >= 0 && a.endpoints[i].Key != "" && p.Key == nil && !p.ClearKey && host(a.endpoints[i].URL) != host(p.BaseURL) {
			return map[string]any{"error": "Its key was entered for another address. Enter the key for the new one, or clear it."}, true
		}
		switch {
		case p.Key != nil:
			e.Key = *p.Key
		case i >= 0 && !p.ClearKey:
			e.Key = a.endpoints[i].Key
		}
		if i >= 0 {
			a.endpoints[i] = e
		} else {
			a.endpoints = append(a.endpoints, e)
		}
		// Asked at once for its models: an address on .invalid doesn't answer.
		if strings.HasSuffix(host(p.BaseURL), ".invalid") {
			return map[string]any{"saved": id, "probe_error": "It didn't list any models. Check the address, and the key if it needs one."}, true
		}
		if a.refreshed == nil {
			a.refreshed = map[string]bool{}
		}
		a.refreshed[id] = true
		return map[string]any{"saved": id, "found": len(e.models(true))}, true
	case "plugin.hermes-android.endpoint_prices":
		prices, defaults := map[string]any{}, map[string]any{}
		for _, e := range a.endpoints {
			if e.PriceIn != "" {
				defaults[e.ID] = map[string]any{"input": dollars(e.PriceIn), "output": dollars(e.PriceOut), "cache": nil,
					"free": e.PriceIn == "0" && e.PriceOut == "0"}
			}
			if strings.HasPrefix(e.ID, hermesplugin.EndpointPrefix) {
				continue
			}
			row := map[string]any{}
			for _, m := range e.models(true) {
				row[m] = map[string]any{"input": "$2.00", "output": "$6.00", "cache": "$0.20", "free": false}
			}
			prices[e.ID] = row
		}
		return map[string]any{"prices": prices, "defaults": defaults}, true
	case "plugin.hermes-android.remove_endpoint":
		var p struct {
			Name string `json:"name"`
		}
		_ = json.Unmarshal(params, &p)
		id := hermesplugin.EndpointPrefix + p.Name
		for j, e := range a.endpoints {
			if e.ID == id && hermesplugin.EndpointName(p.Name) == nil {
				a.endpoints = append(a.endpoints[:j], a.endpoints[j+1:]...)
				return map[string]any{"removed": id}, true
			}
		}
		return map[string]any{"error": "Hermes has no endpoint " + p.Name + "."}, true
	}
	return nil, false
}

// dollars is a typed price as the picker shows it, "0.5" → "$0.50", as Hermes formats one.
func dollars(p string) string {
	f, err := strconv.ParseFloat(p, 64)
	switch {
	case err != nil:
		return "?"
	case f == 0:
		return "free"
	}
	return fmt.Sprintf("$%.2f", f)
}

func host(u string) string {
	rest := strings.TrimPrefix(u, "https://")
	if i := strings.IndexByte(rest, '/'); i >= 0 {
		rest = rest[:i]
	}
	return strings.ToLower(rest)
}
