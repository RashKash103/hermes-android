package fakegateway

import (
	"bytes"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"math"
	"strings"
)

// voice answers the hermes-android plugin's call methods (internal/hermesplugin/hermes-android
// voice.py) the way a Hermes set up for chained voice does: GPT-Live has no credential, and
// speak returns a short tone in place of Hermes' voice, longer for longer text.
func (s *Server) voice(method string, params json.RawMessage) (any, *rpcError) {
	switch strings.TrimPrefix(method, "plugin.hermes-android.") {
	case "voice_status":
		if e := decode(params, []string{"profile"}, nil); e != nil {
			return nil, e
		}
		return map[string]any{
			"mode": "chained", "selected": "chained", "speak": true,
			"live": map[string]any{"available": false, "reason": "no OpenAI credential", "model": "gpt-live-1.1", "voice": ""},
		}, nil
	case "voice_session":
		if e := decode(params, []string{"sdp", "history", "profile"}, nil); e != nil {
			return nil, e
		}
		return map[string]any{"error": "GPT-Live needs a credential: no OpenAI key", "kind": "no_credential"}, nil
	case "voice_release":
		if e := decode(params, []string{"release_id", "profile"}, nil); e != nil {
			return nil, e
		}
		return map[string]any{"outcome": "unknown"}, nil
	case "voice_sample":
		var p struct {
			Provider string `json:"provider"`
			Voice    string `json:"voice"`
		}
		if e := decode(params, []string{"provider", "voice", "profile"}, &p); e != nil {
			return nil, e
		}
		s.mu.Lock()
		s.spoken = append(s.spoken, "sample:"+p.Provider+":"+p.Voice)
		s.mu.Unlock()
		// Long enough for the e2e to see it playing, and stop it.
		return map[string]any{"audio_base64": base64.StdEncoding.EncodeToString(tone(6)), "ext": "wav"}, nil
	default: // speak
		var p struct {
			Text string `json:"text"`
		}
		if e := decode(params, []string{"text", "profile"}, &p); e != nil {
			return nil, e
		}
		if strings.TrimSpace(p.Text) == "" {
			return map[string]any{"error": "text is missing or too long"}, nil
		}
		s.mu.Lock()
		s.spoken = append(s.spoken, p.Text)
		s.mu.Unlock()
		// About 15 characters a second, as speech goes, at most 4 seconds.
		secs := math.Min(4, math.Max(0.4, float64(len(p.Text))/15))
		return map[string]any{"audio_base64": base64.StdEncoding.EncodeToString(tone(secs)), "ext": "wav"}, nil
	}
}

// Spoken is what the fake was asked to speak, oldest first.
func (s *Server) Spoken() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]string(nil), s.spoken...)
}

// tone is a quiet 440 Hz WAV of secs seconds, 16 kHz mono.
func tone(secs float64) []byte {
	const rate = 16000
	n := min(int(secs*rate), rate*60) // a minute at most, so the sizes below fit a WAV header
	var pcm bytes.Buffer
	for i := 0; i < n; i++ {
		_ = binary.Write(&pcm, binary.LittleEndian, int16(2000*math.Sin(2*math.Pi*440*float64(i)/rate)))
	}
	var w bytes.Buffer
	w.WriteString("RIFF")
	size := uint32(pcm.Len()) //nolint:gosec // at most 60 s of 16-bit 16 kHz audio, under 2 MB
	_ = binary.Write(&w, binary.LittleEndian, 36+size)
	w.WriteString("WAVEfmt ")
	for _, v := range []any{uint32(16), uint16(1), uint16(1), uint32(rate), uint32(rate * 2), uint16(2), uint16(16)} {
		_ = binary.Write(&w, binary.LittleEndian, v)
	}
	w.WriteString("data")
	_ = binary.Write(&w, binary.LittleEndian, size)
	w.Write(pcm.Bytes())
	return w.Bytes()
}
