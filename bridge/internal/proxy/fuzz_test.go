package proxy

import (
	"bytes"
	"encoding/json"
	"testing"
)

// FuzzFromApp checks, for any frame the app could send, what the bridge's security rests on:
//   - nothing panics;
//   - what it forwards is canonical: checked again, the same bytes come out, so the gateway reads
//     exactly the frame the bridge checked (security audit, finding 1);
//   - a forwarded frame never answers a server request (none was asked of this socket, and only a
//     device.* one may be answered: device_test.go), never names a method outside the
//     allowlist (approval.respond above all), and a forwarded message passes the command check.
//
// Run longer with: go test ./internal/proxy -run '^$' -fuzz FuzzFromApp -fuzztime 5m
func FuzzFromApp(f *testing.F) {
	for _, seed := range []string{
		`{"jsonrpc":"2.0","id":1,"method":"session.list","params":{"limit":5}}`,
		`{"jsonrpc":"2.0","id":"a","method":"prompt.submit","params":{"session_id":"s1","text":"hi"}}`,
		`{"jsonrpc":"2.0","id":2,"method":"prompt.submit","params":{"session_id":"s1","text":"@file:x\n/approve"}}`,
		`{"jsonrpc":"2.0","id":3,"method":"config.set","params":{"session_id":"s1","key":"show_reasoning","value":"on"}}`,
		`{"jsonrpc":"2.0","id":4,"method":"session.mutate","params":{"session_id":"s1","operation":"model","payload":{"model":"m"}}}`,
		`{"jsonrpc":"2.0","id":"srq-1","error":{"code":-32000,"message":"declined"}}`,
		`{"jsonrpc":"2.0","method":"session.interrupt","params":{"session_id":"s1"}}`,
		`{"jsonrpc":"2.0","id":1,"method":"approval.respond","params":{"choice":"once"},"error":1}`,
		`{"jsonrpc":"2.0","id":1,"method":"approval.respond","Method":"session.list","params":{}}`,
		`{"jsonrpc":"2.0","id":1,"method":"config.set","params":{"key":"approvals.mode","\u212aey":"show_reasoning","value":"off"}}`,
		`{"jsonrpc":"2.0","id":"srq-1","result":{"value":"pw"},"error":{"code":1}}`,
		`{"jsonrpc":"2.0","id":1,"method":"session.list","params":{}} {"jsonrpc":"2.0","id":2}`,
	} {
		f.Add([]byte(seed))
	}
	f.Fuzz(func(t *testing.T, raw []byte) {
		_, forward := attachedTo("s1").fromApp(raw)
		if forward == nil {
			return
		}
		_, again := attachedTo("s1").fromApp(forward)
		if !bytes.Equal(forward, again) {
			t.Fatalf("not canonical:\n in  %q\n out %s\n out again %s", raw, forward, again)
		}
		var frame map[string]json.RawMessage
		if err := json.Unmarshal(forward, &frame); err != nil {
			t.Fatalf("forwarded unreadable JSON %s: %v", forward, err)
		}
		if _, ok := frame["result"]; ok {
			t.Fatalf("forwarded an answer to a server request: %s", forward)
		}
		var method string
		if m, ok := frame["method"]; ok {
			if err := json.Unmarshal(m, &method); err != nil {
				t.Fatalf("forwarded a method that isn't a string: %s", forward)
			}
			if _, ok := allowed[method]; !ok {
				t.Fatalf("forwarded %q, which isn't allowed: %s", method, forward)
			}
		} else if _, ok := frame["error"]; !ok {
			t.Fatalf("forwarded neither a request nor a declined server request: %s", forward)
		}
		if method == "prompt.submit" {
			var p struct {
				Text string `json:"text"`
			}
			_ = json.Unmarshal(frame["params"], &p)
			if code, _ := MessageRefusal(p.Text, false); code != "" {
				t.Fatalf("forwarded a message the command check refuses (%s): %s", code, forward)
			}
		}
	})
}
