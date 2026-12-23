package proxy

import (
	"encoding/json"
	"sort"
	"strings"
)

// transcribe is the hermes-android plugin's voice-note method (internal/hermesplugin/hermes-android):
// it turns audio bytes into text with Hermes' speech-to-text and returns only the text. It runs no
// turn and reads no file of the gateway's, so it can't answer or turn off an approval; the phone
// sends the text as a message, which the message rules then check.
const transcribeMethod = "plugin.hermes-android.transcribe"

var transcribeParams = map[string]bool{"audio_base64": true, "ext": true}

func transcribeRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if err := json.Unmarshal(params, &p); err != nil {
		return &refusal{"invalid_params", transcribeMethod + " takes an object"}
	}
	var extra []string
	for k := range p {
		if !transcribeParams[k] {
			extra = append(extra, k)
		}
	}
	if len(extra) > 0 {
		sort.Strings(extra)
		return &refusal{"invalid_params", transcribeMethod + " takes only audio_base64 and ext; not " + strings.Join(extra, ", ")}
	}
	return nil
}

// The voice-call methods of the hermes-android plugin (internal/hermesplugin/hermes-android
// voice.py). None runs a turn, reads a transcript or touches an approval: what the user says on a
// call reaches Hermes as a prompt.submit, which promptSubmit checks like any message.
//   - voice_status reads how Hermes is set up to talk; it passes on no credential.
//   - voice_session exchanges the phone's WebRTC offer for GPT-Live's answer with Hermes' own
//     credential (speech/voice/live_engines.py); the persona and hand-off rules are Hermes', locked
//     into the session. Only GPT-Live: no vendor key or token comes back.
//   - voice_release ends a session Hermes opened on Nous credits, at hang-up.
//   - speak turns text into audio with Hermes' text-to-speech (tools/tts_tool.py).
//   - voice_sample speaks the plugin's own fixed line in a speech provider and voice that
//     voice_settings.json allows, through a copy of the tts config: Hermes' config.yaml isn't
//     changed, and the phone sends no text.
const (
	voiceSampleMethod  = "plugin.hermes-android.voice_sample"
	voiceStatusMethod  = "plugin.hermes-android.voice_status"
	voiceSessionMethod = "plugin.hermes-android.voice_session"
	voiceReleaseMethod = "plugin.hermes-android.voice_release"
	speakMethod        = "plugin.hermes-android.speak"
)

// Limits, matching the plugin's (voice.py) and Hermes' own (gateway/session_surface.py keeps the
// newest 6000 characters of a call's transcript).
const (
	maxSDP          = 64 * 1024
	maxHistory      = 24
	maxHistoryText  = 1200
	maxReleaseID    = 200
	maxSpeak        = 4000
	maxVoiceContext = 16000
)

func voiceStatusRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil || len(p) != 0 {
		return &refusal{"invalid_params", voiceStatusMethod + " takes no parameters"}
	}
	return nil
}

func voiceSessionRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", voiceSessionMethod + " takes only sdp and history, a list of {role, text}"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	for k := range p {
		if k != "sdp" && k != "history" {
			return deny
		}
	}
	var sdp string
	if json.Unmarshal(p["sdp"], &sdp) != nil || strings.TrimSpace(sdp) == "" || len(sdp) > maxSDP {
		return deny
	}
	if raw, ok := p["history"]; ok {
		var turns []map[string]json.RawMessage
		if json.Unmarshal(raw, &turns) != nil || len(turns) > maxHistory {
			return deny
		}
		for _, t := range turns {
			var role, text string
			if len(t) != 2 || json.Unmarshal(t["role"], &role) != nil || json.Unmarshal(t["text"], &text) != nil ||
				(role != "user" && role != "assistant") || len(text) > maxHistoryText*4 {
				return deny
			}
		}
	}
	return nil
}

func voiceReleaseRule(_ *connState, params json.RawMessage) *refusal {
	return oneString(params, voiceReleaseMethod, "release_id", maxReleaseID)
}

// voiceSampleRule allows {provider, voice?}, short plain names; the plugin checks both against
// voice_settings.json.
func voiceSampleRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", voiceSampleMethod + " takes only provider and voice, short names"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	for k, raw := range p {
		var v string
		if (k != "provider" && k != "voice") || json.Unmarshal(raw, &v) != nil || v == "" || len(v) > 100 {
			return deny
		}
	}
	if _, ok := p["provider"]; !ok {
		return deny
	}
	return nil
}

func speakRule(_ *connState, params json.RawMessage) *refusal {
	return oneString(params, speakMethod, "text", maxSpeak*4)
}

// oneString allows exactly {key: a non-empty string of at most limit bytes}.
func oneString(params json.RawMessage, method, key string, limit int) *refusal {
	var p map[string]json.RawMessage
	var v string
	if json.Unmarshal(params, &p) != nil || len(p) != 1 || json.Unmarshal(p[key], &v) != nil || v == "" || len(v) > limit {
		return &refusal{"invalid_params", method + " takes only " + key}
	}
	return nil
}

// voiceTurnRefusal checks a call's prompt.submit fields: the surface may only be "voice-live"
// (Hermes then adds its spoken-delegation note to the model input), and voice_context, the call's
// recent transcript, rides only with it. Neither is read as a command or an approval answer
// (tui_gateway/methods_prompt.py; gateway/session_surface.py).
func voiceTurnRefusal(surface, context *string) *refusal {
	if surface != nil && *surface != "voice-live" {
		return &refusal{"invalid_params", "prompt.submit's surface can only be voice-live"}
	}
	if context != nil && (surface == nil || len(*context) > maxVoiceContext) {
		return &refusal{"invalid_params", "prompt.submit's voice_context goes only with surface voice-live, and at most 16000 bytes"}
	}
	return nil
}
