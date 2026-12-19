package proxy

import (
	"encoding/json"
	"testing"
)

// Frames that Go and Python would read differently (security audit, finding 1). None may reach the
// gateway: each is refused or dropped.
func TestFramesTwoParsersReadDifferently(t *testing.T) {
	for _, frame := range []string{
		`{"jsonrpc":"2.0","id":1,"method":"approval.respond","params":{"choice":"once"},"error":1}`,
		`{"jsonrpc":2.0,"id":1,"method":"approval.respond","params":{"choice":"once"}}`,
		`{"jsonrpc":"2.0","id":1,"method":"approval.respond","params":{"choice":"once","n":NaN}}`,
		`[{"jsonrpc":"2.0","id":1,"method":"approval.respond","params":{"choice":"once"}}]`,
		`{"jsonrpc":"2.0","id":1,"method":"approval.respond","Method":"session.list","params":{}}`,
		`{"jsonrpc":"2.0","id":1,"Method":"session.list","method":"approval.respond","params":{}}`,
		`{"jsonrpc":"2.0","id":1,"method":"config.set","params":{"key":"approvals.mode","Key":"show_reasoning","value":"off"}}`,
		`{"jsonrpc":"2.0","id":1,"method":"config.set","params":{"key":"approvals.mode","\u212aey":"show_reasoning","value":"off"}}`,
		`{"jsonrpc":"2.0","id":1,"method":"session.create","params":{"yolo":true,"YOLO":false}}`,
		`{"jsonrpc":"2.0","id":1,"method":"prompt.submit","params":{"session_id":"s1","text":"/yolo","Text":"hi"}}`,
		`{"jsonrpc":"2.0","id":"srq-1","result":{"value":"pw"},"error":1}`,
		`{"jsonrpc":"2.0","id":"srq-1","result":{"value":"pw"},"error":{"code":1}}`,
		`{"jsonrpc":"2.0","id":1,"method":"session.list","params":{}} {"jsonrpc":"2.0","id":2,"method":"approval.respond"}`,
		`{"jsonrpc":"2.0","id":1,"method":"session.list","params":{},"extra":1}`,
		`{"jsonrpc":"2.0","id":{"a":1},"method":"session.list","params":{}}`,
		`{"jsonrpc":"2.0","id":1,"method":"session.list","params":[]}`,
	} {
		if reply, forward := newConnState().fromApp([]byte(frame)); forward != nil {
			t.Errorf("%s: forwarded %s (reply %s)", frame, forward, reply)
		}
	}
}

// The gateway receives the bridge's encoding of what it checked, not the app's bytes.
func TestForwardsItsOwnEncoding(t *testing.T) {
	_, forward := newConnState().fromApp([]byte("{ \"id\" : 7 , \"jsonrpc\":\"2.0\", \"method\":\"session.list\", \"params\":{\"limit\": 5 }}"))
	if string(forward) != `{"id":7,"jsonrpc":"2.0","method":"session.list","params":{"limit":5}}` {
		t.Fatalf("forwarded %s", forward)
	}
	// A declined server request keeps only the code and message.
	_, forward = newConnState().fromApp([]byte(`{"jsonrpc":"2.0","id":"srq-1","error":{"code":-32000,"message":"declined","data":{"value":"pw"}}}`))
	var m map[string]any
	if json.Unmarshal(forward, &m) != nil || len(m["error"].(map[string]any)) != 2 {
		t.Fatalf("forwarded %s", forward)
	}
}
