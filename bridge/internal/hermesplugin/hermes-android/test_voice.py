import base64
import json
import os
import tempfile
import unittest

import voice


class VoiceStatusTest(unittest.TestCase):
    def test_passes_on_only_what_the_phone_needs(self):
        status = voice.voice_status(resolve=lambda: {
            "selected": "auto", "mode": "gpt-live", "available": True,
            "engines": {
                "gpt-live": {"available": True, "reason": None, "model": "gpt-live-1.1", "voice": "marin",
                             "source": "/root/.hermes/.env", "credentials": {"api_key": True}},
                "grok-live": {"available": False},
            },
        })
        self.assertEqual(status["mode"], "gpt-live")
        self.assertEqual(status["selected"], "auto")
        self.assertEqual(status["live"], {"available": True, "reason": "", "model": "gpt-live-1.1", "voice": "marin"})
        self.assertNotIn(".env", json.dumps(status))

    def test_a_hermes_without_live_voice_is_chained(self):
        def broken():
            raise ImportError("no speech.voice")
        status = voice.voice_status(resolve=broken)
        self.assertEqual(status["mode"], "chained")
        self.assertFalse(status["live"]["available"])


class VoiceSessionTest(unittest.TestCase):
    OFFER = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\n"

    def test_exchanges_the_offer_and_returns_only_the_answer(self):
        seen = {}

        def create(sdp, history):
            seen.update(sdp=sdp, history=history)
            return {"session": {"id": "sess_1"}, "transport": {"type": "webrtc", "sdp": "v=0 answer"},
                    "release_id": "rel_1", "greeting": "Hey!", "engine": "gpt-live",
                    "client_secret": {"value": "ek_secret"}}

        answer = voice.voice_session({"sdp": self.OFFER, "history": [
            {"role": "user", "text": "  What's   up? "}, {"role": "tool", "text": "x"},
            {"role": "assistant", "text": "Not much."}]}, create=create)
        self.assertEqual(seen["sdp"], self.OFFER, "byte-exact, trailing CRLF kept")
        self.assertEqual(seen["history"], [
            {"type": "message", "role": "user", "content": [{"type": "input_text", "text": "What's up?"}]},
            {"type": "message", "role": "assistant", "content": [{"type": "output_text", "text": "Not much."}]},
        ])
        self.assertEqual(answer, {"sdp": "v=0 answer", "session_id": "sess_1", "release_id": "rel_1",
                                  "protocol": "live", "greeting": "Hey!"})
        self.assertNotIn("ek_secret", json.dumps(answer))

    def test_says_why_a_call_cant_open(self):
        from speech_stub import MissingLiveCredential  # noqa: F401 - installed by setUpModule

        def missing(sdp, history):
            raise MissingLiveCredential("GPT-Live needs a credential: no OpenAI key")

        def refused(sdp, history):
            raise RuntimeError("OpenAI answered 401")

        self.assertEqual(voice.voice_session({"sdp": self.OFFER}, create=missing)["kind"], "no_credential")
        self.assertEqual(voice.voice_session({"sdp": self.OFFER}, create=refused)["kind"], "refused")
        self.assertEqual(voice.voice_session({"sdp": ""})["kind"], "invalid")
        self.assertEqual(voice.voice_session({"sdp": "x" * (voice.MAX_SDP + 1)})["kind"], "invalid")


class SpeakTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.cache = os.path.join(tmp.name, "audio")
        os.makedirs(self.cache)

    def test_returns_hermes_audio_from_its_cache_and_deletes_it(self):
        path = os.path.join(self.cache, "tts_1.mp3")

        def synthesize(text):
            with open(path, "wb") as f:
                f.write(b"ID3 audio")
            return json.dumps({"success": True, "file_path": path, "file_paths": [path]})

        out = voice.speak({"text": "Peas do well in March."}, synthesize=synthesize, cache=self.cache)
        self.assertEqual(base64.b64decode(out["audio_base64"]), b"ID3 audio")
        self.assertEqual(out["ext"], "mp3")
        self.assertFalse(os.path.exists(path))

    def test_never_reads_or_deletes_a_file_outside_the_cache(self):
        out = voice.speak({"text": "hi"}, cache=self.cache, synthesize=lambda text: json.dumps(
            {"success": True, "file_path": "/etc/passwd"}))
        self.assertIn("error", out)
        self.assertTrue(os.path.exists("/etc/passwd"))

    def test_a_failure_says_so(self):
        out = voice.speak({"text": "hi"}, cache=self.cache, synthesize=lambda text: json.dumps(
            {"success": False, "error": "No TTS provider"}))
        self.assertEqual(out, {"error": "No TTS provider"})
        self.assertIn("error", voice.speak({"text": ""}))


class ReleaseTest(unittest.TestCase):
    def test_releases_once_with_its_id(self):
        seen = []
        self.assertEqual(voice.voice_release({"release_id": "rel_1"},
                                             release=lambda r: seen.append(r) or {"outcome": "confirmed"}),
                         {"outcome": "confirmed"})
        self.assertEqual(seen, ["rel_1"])
        self.assertIn("error", voice.voice_release({}))


ADDED = []


def setUpModule():
    # voice_session imports MissingLiveCredential from Hermes; outside Hermes, stand one in.
    import sys
    import types

    class MissingLiveCredential(ValueError):
        pass

    stub = types.ModuleType("speech_stub")
    stub.MissingLiveCredential = MissingLiveCredential
    sys.modules["speech_stub"] = stub
    for name in ("speech", "speech.voice"):
        if name not in sys.modules:
            sys.modules[name] = types.ModuleType(name)
            ADDED.append(name)
    policy = types.ModuleType("speech.voice.live_policy")
    policy.MissingLiveCredential = MissingLiveCredential
    sys.modules["speech.voice.live_policy"] = policy


def tearDownModule():
    import sys
    for name in ["speech_stub", "speech.voice.live_policy", *ADDED]:
        sys.modules.pop(name, None)
    ADDED.clear()


if __name__ == "__main__":
    unittest.main()
