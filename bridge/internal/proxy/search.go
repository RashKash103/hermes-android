package proxy

import "encoding/json"

// searchMethod is the hermes-android plugin's full-text search of what you and Hermes said
// (internal/hermesplugin/hermes-android admin.py search_messages), through Hermes' read-only store
// reader. It runs no turn and changes nothing; tool output and subagents' threads stay out.
const searchMethod = "plugin.hermes-android.search_messages"

func searchRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", searchMethod + " takes a query (up to 512 characters), and an optional limit (1-50) and offset"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	var q string
	if json.Unmarshal(p["query"], &q) != nil || q == "" || len([]rune(q)) > 512 {
		return deny
	}
	for k, v := range p {
		var n int
		switch k {
		case "query":
		case "limit":
			if json.Unmarshal(v, &n) != nil || n < 1 || n > 50 {
				return deny
			}
		case "offset":
			if json.Unmarshal(v, &n) != nil || n < 0 || n > 10000 {
				return deny
			}
		default:
			return deny
		}
	}
	return nil
}
