package hermesplugin

import (
	"strings"
	"testing"
)

// The phone changes only voice, speech-to-text and text-to-speech settings, never to a command.
func TestVoiceSettings(t *testing.T) {
	ss := VoiceSettings()
	if len(ss) < 10 {
		t.Fatalf("only %d settings: is voice_settings.json read?", len(ss))
	}
	for _, s := range ss {
		if top := strings.SplitN(s.Key, ".", 2)[0]; top != "voice" && top != "tts" && top != "stt" {
			t.Errorf("%s isn't a voice setting", s.Key)
		}
		for _, c := range s.Choices {
			if strings.Contains(c, "command") {
				t.Errorf("%s offers %s", s.Key, c)
			}
		}
	}
	for _, ok := range [][2]string{{"voice.voice_chat_mode", "gpt-live"}, {"tts.edge.voice", "en-US-AriaNeural"}, {"stt.language", "pt-BR"}, {"tts.provider", "elevenlabs"}} {
		if err := VoiceSettingValue(ok[0], ok[1]); err != nil {
			t.Errorf("%v: %v", ok, err)
		}
	}
	for _, bad := range [][2]string{{"approvals.mode", "off"}, {"stt.provider", "local_command"}, {"tts.provider", "command"},
		{"tts.edge.voice", "../x"}, {"tts.edge.voice", ""}, {"tts.edge.voice", "https://x"}, {"stt.language", "english"}, {"model.default", "x"}} {
		if VoiceSettingValue(bad[0], bad[1]) == nil {
			t.Errorf("%v allowed", bad)
		}
	}
}
