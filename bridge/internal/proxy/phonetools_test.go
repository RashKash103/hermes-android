package proxy

import (
	"strings"
	"testing"
)

func TestPhoneToolAnswersGoOnlyToOurPluginsAsks(t *testing.T) {
	where := `{"jsonrpc":"2.0","id":"p1","result":{"ok":true,"value":{"latitude":40.7,"longitude":-74,"accuracy_m":12,"age_s":3}}}`
	for _, tc := range []struct {
		ask, why string
	}{
		{`{"plugin":"other-plugin","name":"location"}`, "another plugin's request"},
		{`{"plugin":"hermes-android","name":"read_sms"}`, "a name the phone doesn't answer"},
		{`{"name":"location"}`, "no plugin"},
	} {
		c := newConnState()
		c.fromGateway([]byte(`{"jsonrpc":"2.0","id":"p1","method":"plugin.request","params":` + tc.ask + `}`))
		if _, fwd := c.fromApp([]byte(where)); fwd != nil {
			t.Errorf("%s: answered: %s", tc.why, fwd)
		}
	}
	c := newConnState()
	if _, fwd := c.fromApp([]byte(where)); fwd != nil {
		t.Fatalf("an answer nobody asked for went through: %s", fwd)
	}
	c.fromGateway([]byte(`{"jsonrpc":"2.0","id":"p1","method":"plugin.request","params":{"session_id":"s1","plugin":"hermes-android","name":"location","payload":{"why":"weather"}}}`))
	_, fwd := c.fromApp([]byte(where))
	if !strings.Contains(string(fwd), `"latitude":40.7`) {
		t.Fatalf("the phone's answer didn't go through: %s", fwd)
	}
	if _, fwd := c.fromApp([]byte(where)); fwd != nil {
		t.Fatalf("a second answer went through: %s", fwd)
	}
}

func TestPhoneToolAnswerShapes(t *testing.T) {
	for _, tc := range []struct {
		result string
		ok     bool
	}{
		{`{"ok":true,"value":{"latitude":1,"longitude":2,"accuracy_m":5,"age_s":0,"address":"1 Main St"}}`, true},
		{`{"ok":true,"value":{"latitude":1,"longitude":2}}`, true},
		{`{"ok":false,"error":"Declined on the phone."}`, true},
		{`{"ok":true}`, false},  // no value
		{`{"ok":false}`, false}, // no reason
		{`{"ok":true,"value":{"latitude":1},"error":"x"}`, false}, // both
		{`{"ok":true,"value":{"latitude":1,"approve":true}}`, false},
		{`{"ok":true,"value":"40.7,-74"}`, false},
		{`{"ok":false,"error":"` + strings.Repeat("x", 501) + `"}`, false},
	} {
		c := newConnState()
		c.fromGateway([]byte(`{"jsonrpc":"2.0","id":7,"method":"plugin.request","params":{"plugin":"hermes-android","name":"location"}}`))
		_, fwd := c.fromApp([]byte(`{"jsonrpc":"2.0","id":7,"result":` + tc.result + `}`))
		if (fwd != nil) != tc.ok {
			t.Errorf("%s: forwarded %v, want %v", tc.result, fwd != nil, tc.ok)
		}
	}
}
