package fakegateway

import (
	"encoding/base64"
	"encoding/json"
	"testing"
	"time"
)

// A chained call's pieces, as a Hermes without a GPT-Live credential answers them.
func TestVoiceMethods(t *testing.T) {
	s, err := Start(Options{Dir: t.TempDir(), DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	call := func(method string, params any) map[string]any {
		t.Helper()
		raw, _ := json.Marshal(params)
		res, e := s.dispatch(nil, method, raw)
		if e != nil {
			t.Fatalf("%s: %v", method, e.Message)
		}
		blob, _ := json.Marshal(res)
		var out map[string]any
		_ = json.Unmarshal(blob, &out)
		return out
	}

	status := call("plugin.hermes-android.voice_status", map[string]any{})
	if status["mode"] != "chained" || status["live"].(map[string]any)["available"] != false {
		t.Fatalf("status %v", status)
	}
	if out := call("plugin.hermes-android.voice_session", map[string]any{"sdp": "v=0\r\n"}); out["kind"] != "no_credential" {
		t.Fatalf("session %v", out)
	}
	out := call("plugin.hermes-android.speak", map[string]any{"text": "Peas do well in March."})
	wav, err := base64.StdEncoding.DecodeString(out["audio_base64"].(string))
	if err != nil || string(wav[:4]) != "RIFF" || out["ext"] != "wav" {
		t.Fatalf("speak %v", out["ext"])
	}
	if got := s.Spoken(); len(got) != 1 || got[0] != "Peas do well in March." {
		t.Fatalf("spoken %v", got)
	}
}
