package fakegateway

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"net/url"
)

// Signing in to an OAuth MCP server as Hermes v1.0.8's mcp.servers.oauth.* do
// (tui_gateway/mcp_oauth_sessions.py): start takes the client's loopback and gives a session and
// the provider's sign-in URL; the client relays what the redirect carried, Hermes checks the
// state, and poll says approved. The fake's provider approves at once: its sign-in URL is the
// redirect itself, carrying a code and the state, so a browser opening it lands on the client.

type fakeOAuth struct {
	server, state, status, errMsg string
}

func token() string {
	b := make([]byte, 18)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// OAuthSignedIn says whether a server finished signing in, for tests.
func (s *Server) OAuthSignedIn(name string) bool {
	s.admin.mu.Lock()
	defer s.admin.mu.Unlock()
	return s.admin.signedIn[name]
}

func (a *adminState) oauthCall(method string, params json.RawMessage) (any, *rpcError) {
	var p map[string]string
	_ = json.Unmarshal(params, &p)
	name := p["name"]
	if method == "mcp.servers.oauth.start" {
		var server *fakeMCP
		for i := range a.mcp {
			if a.mcp[i].Name == name {
				server = &a.mcp[i]
			}
		}
		switch {
		case server == nil:
			return nil, &rpcError{Code: 4064, Message: "server '" + name + "' not found"}
		case server.URL == "":
			return nil, &rpcError{Code: 4001, Message: "stdio servers authenticate via env keys, not OAuth"}
		}
		redirect, err := url.Parse(p["client_redirect_uri"])
		if err != nil || redirect.Scheme != "http" || redirect.Hostname() != "127.0.0.1" || redirect.Port() == "" {
			return nil, &rpcError{Code: 4001, Message: "client_redirect_uri must be a loopback http URL like http://127.0.0.1:<port>/callback"}
		}
		id, flow := token(), &fakeOAuth{server: name, state: token(), status: "pending"}
		a.oauth[id] = flow
		q := url.Values{"code": {"fake-code-" + token()[:8]}, "state": {flow.state}}
		redirect.RawQuery = q.Encode()
		return map[string]any{"ok": true, "session_id": id, "auth_url": redirect.String(), "flow": "pkce"}, nil
	}
	flow := a.oauth[p["session_id"]]
	if flow == nil || flow.server != name {
		if method == "mcp.servers.oauth.poll" {
			return map[string]any{"ok": true, "status": "error", "error_message": "OAuth session not found or expired"}, nil
		}
		return map[string]any{"ok": false, "error_message": "OAuth session not found or expired"}, nil
	}
	switch method {
	case "mcp.servers.oauth.callback":
		if flow.status != "pending" {
			return map[string]any{"ok": false, "error_message": "OAuth callback already received"}, nil
		}
		if p["state"] != flow.state {
			return map[string]any{"ok": false, "error_message": "OAuth callback state mismatch"}, nil
		}
		if e := p["error"]; e != "" {
			flow.status, flow.errMsg = "error", "OAuth authorization failed: "+e
		} else {
			flow.status = "approved"
			a.signedIn[name] = true
		}
		return map[string]any{"ok": true, "session_id": p["session_id"]}, nil
	case "mcp.servers.oauth.cancel":
		if flow.status == "pending" {
			flow.status, flow.errMsg = "error", "OAuth cancelled by user"
		}
		return map[string]any{"ok": true, "status": flow.status}, nil
	}
	out := map[string]any{"ok": true, "session_id": p["session_id"], "status": flow.status, "error_message": nullable(flow.errMsg)}
	if flow.status == "approved" {
		out["tools"] = []string{"list_events", "create_event"}
	}
	return out, nil
}
