package proxy

import (
	"encoding/json"
	"testing"
)

// reasonOf runs an app frame through a policy and returns the refusal reason, "" when forwarded,
// or "dropped" for a notification that is neither forwarded nor answered.
func reasonOf(t *testing.T, c *connState, frame string) string {
	t.Helper()
	reply, forward := c.fromApp([]byte(frame))
	switch {
	case reply == nil && forward:
		return ""
	case reply == nil:
		return "dropped"
	case forward:
		t.Fatalf("%s: both answered and forwarded", frame)
	}
	var m struct {
		ID    json.RawMessage `json:"id"`
		Error struct {
			Code    int    `json:"code"`
			Message string `json:"message"`
		} `json:"error"`
	}
	if err := json.Unmarshal(reply, &m); err != nil {
		t.Fatal(err)
	}
	var req struct {
		ID json.RawMessage `json:"id"`
	}
	_ = json.Unmarshal([]byte(frame), &req)
	if string(m.ID) != string(req.ID) || m.Error.Code != 4003 {
		t.Fatalf("%s: reply %s", frame, reply)
	}
	return m.Error.Message
}

func TestPolicy(t *testing.T) {
	cases := []struct {
		frame, want string
	}{
		// What the app uses today passes.
		{`{"jsonrpc":"2.0","id":1,"method":"client.hello","params":{}}`, ""},
		{`{"jsonrpc":"2.0","id":2,"method":"session.create","params":{"source":"gui"}}`, ""},
		{`{"jsonrpc":"2.0","id":3,"method":"session.resume","params":{"session_id":"s1","display_projection":true}}`, ""},
		{`{"jsonrpc":"2.0","id":4,"method":"prompt.submit","params":{"session_id":"s1","text":"yes, list files /tool"}}`, ""},
		{`{"jsonrpc":"2.0","id":5,"method":"clarify.respond","params":{}}`, ""},
		{`{"jsonrpc":"2.0","id":6,"method":"config.set","params":{"session_id":"s1","key":"show_reasoning","value":"on"}}`, ""},
		{`{"jsonrpc":"2.0","id":7,"method":"session.mutate","params":{"operation":"sidebar","payload":{}}}`, ""},
		// The app may decline a server request, never answer one: values go through REST, signed.
		{`{"jsonrpc":"2.0","id":"srq-1","error":{"code":-32601,"message":"no"}}`, ""},
		{`{"jsonrpc":"2.0","id":"srq-1","result":{"value":"pw"}}`, "dropped"},
		{`not json`, ""},
		// Approvals stay on the signed REST endpoint.
		{`{"jsonrpc":"2.0","id":10,"method":"approval.respond","params":{}}`, "approval_requires_signature"},
		{`{"jsonrpc":"2.0","id":"x","method":"approval.respond","params":{}}`, "approval_requires_signature"},
		{`{"jsonrpc":"2.0","method":"approval.respond","params":{}}`, "dropped"},
		{`{"jsonrpc":"2.0","id":11,"method":"slash.exec","params":{"command":"/approve always"}}`, "method_not_allowed"},
		{`{"jsonrpc":"2.0","id":12,"method":"command.dispatch","params":{"name":"yolo"}}`, "method_not_allowed"},
		{`{"jsonrpc":"2.0","id":13,"method":"config.set","params":{"key":"approvals.mode","value":"off"}}`, "setting_not_allowed"},
		{`{"jsonrpc":"2.0","id":14,"method":"config.set","params":{"key":"yolo","value":"on","scope":"session"}}`, "setting_not_allowed"},
		{`{"jsonrpc":"2.0","id":15,"method":"session.create","params":{"source":"gui","yolo":true}}`, "approval_requires_signature"},
		{`{"jsonrpc":"2.0","id":16,"method":"session.create","params":{"source":"gui","yolo":false}}`, ""},
		{`{"jsonrpc":"2.0","id":17,"method":"session.mutate","params":{"operation":"edit_policy","payload":{}}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":18,"method":"prompt.submit","params":{"session_id":"s1","text":"  /approve"}}`, "commands_not_allowed"},
		{`{"jsonrpc":"2.0","id":19,"method":"prompt.submit","params":{"session_id":"s1","text":"/yolo"}}`, "commands_not_allowed"},
		// Connections: skip and Continue only; approving (which installs and carries env) stays on the desktop.
		{`{"jsonrpc":"2.0","id":30,"method":"connection.respond","params":{"op_id":"o","owner":{"type":"session","session_id":"s1"},"result":{"targets":[{"name":"github","status":"skipped"}]}}}`, ""},
		{`{"jsonrpc":"2.0","id":31,"method":"connection.respond","params":{"op_id":"o","owner":{"type":"session","session_id":"s1"},"result":{"settled_by":"continue"}}}`, ""},
		{`{"jsonrpc":"2.0","id":32,"method":"connection.respond","params":{"op_id":"o","owner":{"type":"session","session_id":"s1"},"result":{"targets":[{"name":"github","status":"approved"}]}}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":33,"method":"connection.respond","params":{"op_id":"o","owner":{"type":"session","session_id":"s1"},"result":{"targets":[{"name":"x","status":"skipped","env":{"K":"v"}}]}}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":34,"method":"connection.respond","params":{"op_id":"o","owner":{"type":"account"},"result":{"settled_by":"continue"}}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":35,"method":"connection.respond","params":{"op_id":"o","owner":{"type":"session","session_id":"s1"},"result":{"said":"approve it"}}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":36,"method":"connection.respond","params":{"op_id":"o","profile":"p","owner":{"type":"session","session_id":"s1"},"result":{}}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":37,"method":"connection.respond","params":"x"}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":40,"method":"llm.oneshot","params":{"instructions":"pick","input":"hi","session_id":"s1","max_tokens":32,"temperature":0}}`, ""},
		{`{"jsonrpc":"2.0","id":41,"method":"llm.oneshot","params":{"instructions":"pick","input":"hi"}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":42,"method":"llm.oneshot","params":{"input":"hi","max_tokens":4096}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":43,"method":"llm.oneshot","params":{"input":"hi","max_tokens":32,"profile":"work"}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":44,"method":"llm.oneshot","params":{"template":"commit_message","max_tokens":32}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":45,"method":"llm.oneshot","params":{"input":"hi","max_tokens":32,"task":"compression"}}`, "operation_not_allowed"},
		{`{"jsonrpc":"2.0","id":46,"method":"llm.oneshot","params":"x"}`, "operation_not_allowed"},
		// No provider credentials through the bridge.
		{`{"jsonrpc":"2.0","id":20,"method":"model.save_key","params":{"provider":"x","api_key":"k"}}`, "method_not_allowed"},
		{`{"jsonrpc":"2.0","id":21,"method":"session.create","params":{"api_key":"k"}}`, "credentials_not_allowed"},
		{`{"jsonrpc":"2.0","id":22,"method":"session.resume","params":{"session_id":"s1","base_url":"http://x"}}`, "credentials_not_allowed"},
		// Anything else is refused.
		{`{"jsonrpc":"2.0","id":23,"method":"shell.exec","params":{}}`, "method_not_allowed"},
	}
	for _, tc := range cases {
		if got := reasonOf(t, newConnState(), tc.frame); got != tc.want {
			t.Errorf("%s: got %q, want %q", tc.frame, got, tc.want)
		}
	}
}

func TestApprovalWordsOnlyWhileAnApprovalIsOpen(t *testing.T) {
	c := newConnState()
	yes := `{"jsonrpc":"2.0","id":1,"method":"prompt.submit","params":{"session_id":"s1","text":" Yes "}}`
	if got := reasonOf(t, c, yes); got != "" {
		t.Fatalf("no approval open: got %q", got)
	}

	c.fromGateway([]byte(`{"jsonrpc":"2.0","method":"event","params":{"type":"approval.request","session_id":"s1","payload":{"prompt_id":"p1","command":"rm -rf build"}}}`))
	for _, text := range []string{" Yes ", "approve always", "👍", "ok", "так"} {
		frame := `{"jsonrpc":"2.0","id":2,"method":"prompt.submit","params":{"session_id":"s1","text":"` + text + `"}}`
		if got := reasonOf(t, c, frame); got != "approval_requires_signature" {
			t.Errorf("%q while open: got %q", text, got)
		}
	}
	// Other sessions, and longer messages, are unaffected.
	if got := reasonOf(t, c, `{"jsonrpc":"2.0","id":3,"method":"prompt.submit","params":{"session_id":"s2","text":"yes"}}`); got != "" {
		t.Errorf("other session: got %q", got)
	}
	if got := reasonOf(t, c, `{"jsonrpc":"2.0","id":4,"method":"prompt.submit","params":{"session_id":"s1","text":"yes but use the dev branch"}}`); got != "" {
		t.Errorf("sentence: got %q", got)
	}

	c.fromGateway([]byte(`{"jsonrpc":"2.0","method":"event","params":{"type":"approval.settled","session_id":"s1","payload":{"prompt_id":"p1"}}}`))
	if got := reasonOf(t, c, yes); got != "" {
		t.Errorf("after settle: got %q", got)
	}
}

func TestApprovalOpenFromSnapshot(t *testing.T) {
	c := newConnState()
	yes := `{"jsonrpc":"2.0","id":9,"method":"prompt.submit","params":{"session_id":"s1","text":"yes"}}`
	// The approval was asked before this socket subscribed: the resume snapshot lists it.
	if got := reasonOf(t, c, `{"jsonrpc":"2.0","id":"r1","method":"session.resume","params":{"session_id":"s1"}}`); got != "" {
		t.Fatal(got)
	}
	c.fromGateway([]byte(`{"jsonrpc":"2.0","id":"r1","result":{"session_id":"s1","prompts":[{"kind":"approval","prompt_id":"p7"},{"kind":"clarify","prompt_id":"q1"}]}}`))
	if got := reasonOf(t, c, yes); got != "approval_requires_signature" {
		t.Fatalf("after snapshot: got %q", got)
	}
	// A later snapshot without it clears it; replies to other requests are ignored.
	c.fromGateway([]byte(`{"jsonrpc":"2.0","id":"other","result":{"session_id":"s1","prompts":[]}}`))
	if got := reasonOf(t, c, yes); got != "approval_requires_signature" {
		t.Fatalf("unrelated reply cleared it: %q", got)
	}
	_ = reasonOf(t, c, `{"jsonrpc":"2.0","id":"r2","method":"session.resume","params":{"session_id":"s1"}}`)
	c.fromGateway([]byte(`{"jsonrpc":"2.0","id":"r2","result":{"session_id":"s1","prompts":[]}}`))
	if got := reasonOf(t, c, yes); got != "" {
		t.Fatalf("after clean snapshot: got %q", got)
	}
}
