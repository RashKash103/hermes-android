package proxy

import (
	"encoding/json"
	"net/url"
	"regexp"
	"strconv"
)

// Signing in to an MCP server that uses OAuth, from the phone (tui_gateway/methods_tools.py,
// mcp.servers.oauth.*; tui_gateway/mcp_oauth_sessions.py). Hermes runs the flow and keeps the
// tokens. The phone opens the sign-in page, catches the redirect on its own loopback, and hands
// the code and state back; Hermes checks the state and trades the code with the PKCE verifier only
// it holds, so the code is no use to anyone else. Nothing here runs a turn or touches an approval:
// start writes at most `auth: oauth` for a server already set up, and only for a URL server.
const (
	mcpOAuthStartMethod    = "mcp.servers.oauth.start"
	mcpOAuthPollMethod     = "mcp.servers.oauth.poll"
	mcpOAuthCallbackMethod = "mcp.servers.oauth.callback"
	mcpOAuthCancelMethod   = "mcp.servers.oauth.cancel"
)

var (
	// An MCP server's name in config.yaml, as the app lists it.
	mcpServerName = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$`)
	// mcp_oauth_sessions' secrets.token_urlsafe(24).
	mcpOAuthSession = regexp.MustCompile(`^[A-Za-z0-9_-]{16,64}$`)
)

// fields reads params as an object of strings, refusing any key outside allowed or a value that
// isn't a string.
func stringFields(params json.RawMessage, allowed ...string) (map[string]string, bool) {
	var raw map[string]json.RawMessage
	if json.Unmarshal(params, &raw) != nil {
		return nil, false
	}
	out := make(map[string]string, len(raw))
	for k, v := range raw {
		ok := false
		for _, a := range allowed {
			ok = ok || a == k
		}
		var s string
		if !ok || json.Unmarshal(v, &s) != nil {
			return nil, false
		}
		out[k] = s
	}
	return out, true
}

// The phone's own loopback, which Hermes' _validate_client_redirect_uri also requires: the
// sign-in comes back to the app, never to an address of Hermes'.
func phoneLoopback(s string) bool {
	u, err := url.Parse(s)
	if err != nil || u.Scheme != "http" || u.Hostname() != "127.0.0.1" || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
		return false
	}
	port, err := strconv.Atoi(u.Port())
	return err == nil && port >= 1024 && port <= 65535 && u.Path == "/callback"
}

func mcpOAuthStartRule(_ *connState, params json.RawMessage) *refusal {
	p, ok := stringFields(params, "name", "client_redirect_uri")
	if !ok || !mcpServerName.MatchString(p["name"]) || !phoneLoopback(p["client_redirect_uri"]) {
		return &refusal{"invalid_params", mcpOAuthStartMethod + " takes a server's name and the phone's loopback (http://127.0.0.1:<port>/callback)"}
	}
	return nil
}

// poll and cancel name the server and the flow.
func mcpOAuthFlowRule(method string) check {
	return func(_ *connState, params json.RawMessage) *refusal {
		p, ok := stringFields(params, "name", "session_id")
		if !ok || len(p) != 2 || !mcpServerName.MatchString(p["name"]) || !mcpOAuthSession.MatchString(p["session_id"]) {
			return &refusal{"invalid_params", method + " takes a server's name and its sign-in's session_id"}
		}
		return nil
	}
}

// callback hands back what the redirect carried: a code or an error, and always the state.
func mcpOAuthCallbackRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", mcpOAuthCallbackMethod + " takes a server's name, the session_id, the state, and a code or an error"}
	p, ok := stringFields(params, "name", "session_id", "code", "state", "error", "iss")
	if !ok || !mcpServerName.MatchString(p["name"]) || !mcpOAuthSession.MatchString(p["session_id"]) {
		return deny
	}
	if p["state"] == "" || (p["code"] == "") == (p["error"] == "") {
		return deny
	}
	for _, v := range p {
		if len(v) > 4096 {
			return deny
		}
	}
	return nil
}
