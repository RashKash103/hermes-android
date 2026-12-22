package proxy

import (
	"strings"
	"testing"
)

func TestDeviceAnswersOnlyToWhatHermesAskedThisSocket(t *testing.T) {
	c := newConnState()
	exec := `{"jsonrpc":"2.0","id":"r9","result":{"output":"hi\n","exit_code":0,"truncated":false}}`
	if _, fwd := c.fromApp([]byte(exec)); fwd != nil {
		t.Fatalf("an answer nobody asked for went through: %s", fwd)
	}
	c.fromGateway([]byte(`{"jsonrpc":"2.0","id":"r9","method":"device.exec","params":{"device_id":"phone-1234","exec_id":"e1","grant":"g1","command":"echo hi"}}`))
	// Not a sudo password in its place: the shape is device.exec's.
	if _, fwd := c.fromApp([]byte(`{"jsonrpc":"2.0","id":"r9","result":{"value":"hunter2"}}`)); fwd != nil {
		t.Fatalf("another request's answer went through: %s", fwd)
	}
	// That spent the request: Hermes gets one answer, and the right one is now too late.
	if _, fwd := c.fromApp([]byte(exec)); fwd != nil {
		t.Fatalf("a second answer went through: %s", fwd)
	}
	c.fromGateway([]byte(`{"jsonrpc":"2.0","id":"r10","method":"device.exec","params":{}}`))
	_, fwd := c.fromApp([]byte(strings.Replace(exec, "r9", "r10", 1)))
	if !strings.Contains(string(fwd), `"exit_code":0`) {
		t.Fatalf("the phone's answer didn't go through: %s", fwd)
	}
	// Sudo and secret requests are still only declined over the socket.
	c.fromGateway([]byte(`{"jsonrpc":"2.0","id":"r11","method":"sudo","params":{"session_id":"s1"}}`))
	if _, fwd := c.fromApp([]byte(`{"jsonrpc":"2.0","id":"r11","result":{"value":"pw"}}`)); fwd != nil {
		t.Fatalf("a sudo answer went through the socket: %s", fwd)
	}
}

func TestDeviceAuthorizeAnswers(t *testing.T) {
	for _, tc := range []struct {
		result string
		ok     bool
	}{
		{`{"grant":"g1","scope":"once"}`, true},
		{`{"grant":"g1","scope":"session","expires_in_s":3600}`, true},
		{`{"denied":true,"reason":"Not now"}`, true},
		{`{"grant":"g1"}`, false},                              // no scope
		{`{"grant":"g1","scope":"forever"}`, false},            // no such scope
		{`{"denied":true,"grant":"g1","scope":"once"}`, false}, // both
		{`{"grant":"g1","scope":"once","yolo":true}`, false},   // a key nobody reviewed
	} {
		c := newConnState()
		c.fromGateway([]byte(`{"jsonrpc":"2.0","id":5,"method":"device.authorize","params":{"tool":"terminal"}}`))
		_, fwd := c.fromApp([]byte(`{"jsonrpc":"2.0","id":5,"result":` + tc.result + `}`))
		if (fwd != nil) != tc.ok {
			t.Errorf("%s: forwarded %v, want %v", tc.result, fwd != nil, tc.ok)
		}
	}
}

func TestDeviceDeclaration(t *testing.T) {
	phone := `"device_id":"phone-1234abcd","mode":"ask","os":"linux","os_version":"Android 16 (Pixel 7)","arch":"aarch64",` +
		`"hostname":"Pixel 7","username":"hermes","home":"/data/user/0/app/files/device","shell":"bash 5.2.37","shell_available":true,` +
		`"cwd":"/data/user/0/app/files/device","temp_dir":"/data/user/0/app/cache/device-tmp","app_version":"0.1.19"`
	for _, tc := range []struct {
		params string
		ok     bool
	}{
		{`{"server_requests":true}`, true},
		{`{"device":{` + phone + `}}`, true},
		{`{"device":{"device_id":"phone-1234abcd","mode":"off"}}`, true},
		{`{"device":null}`, true},
		{`{"device":{` + strings.Replace(phone, `"mode":"ask"`, `"mode":"always"`, 1) + `}}`, true},
		{`{"device":{` + phone + `,"computer_use":true}}`, false},
		{`{"device":{` + strings.Replace(phone, `"os":"linux"`, `"os":"macos"`, 1) + `}}`, false},
		{`{"device":{"device_id":"phone-1234abcd","mode":"off","hostname":"x"}}`, false},
		{`{"device":{` + phone + `},"desktop_local":true}`, false},
		{`{"device":"yes"}`, false},
	} {
		got := reasonOf(t, newConnState(), `{"jsonrpc":"2.0","id":1,"method":"client.capabilities","params":`+tc.params+`}`)
		if (got == "") != tc.ok {
			t.Errorf("%s: refusal %q, want ok=%v", tc.params, got, tc.ok)
		}
	}
}
