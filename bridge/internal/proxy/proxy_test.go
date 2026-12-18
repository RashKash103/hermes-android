package proxy

import (
	"encoding/json"
	"testing"
)

func TestRefuse(t *testing.T) {
	cases := map[string]bool{
		`{"jsonrpc":"2.0","id":1,"method":"approval.respond","params":{}}`:   true,
		`{"jsonrpc":"2.0","id":"x","method":"approval.respond","params":{}}`: true,
		`{"jsonrpc":"2.0","id":2,"method":"clarify.respond","params":{}}`:    false,
		`{"jsonrpc":"2.0","id":3,"method":"prompt.submit","params":{}}`:      false,
		`{"jsonrpc":"2.0","method":"approval.respond","params":{}}`:          false, // notification: nothing to answer, gateway ignores
		`{"jsonrpc":"2.0","id":"srq-1","result":{"value":"pw"}}`:             false,
		`not json`: false,
	}
	for frame, blocked := range cases {
		reply := refuse([]byte(frame))
		if (reply != nil) != blocked {
			t.Errorf("%s: blocked=%v, want %v", frame, reply != nil, blocked)
			continue
		}
		if reply == nil {
			continue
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
		if string(m.ID) != string(req.ID) || m.Error.Code != 4003 || m.Error.Message != "approval_requires_signature" {
			t.Errorf("%s: reply %s", frame, reply)
		}
	}
}
