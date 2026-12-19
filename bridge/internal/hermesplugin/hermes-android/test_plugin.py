"""Tests for the hermes-android plugin, without Hermes.

    python3 -m unittest discover -s bridge/internal/hermesplugin/hermes-android -t bridge/internal/hermesplugin/hermes-android
"""
import importlib.util
import json
import pathlib
import sys
import types
import unittest

HERE = pathlib.Path(__file__).parent


def load():
    spec = importlib.util.spec_from_file_location("hermes_android_plugin", HERE / "__init__.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class FakeCtx:
    def __init__(self):
        self.hooks, self.rpcs = {}, {}

    def register_hook(self, name, fn):
        self.hooks[name] = fn

    def register_rpc(self, name, fn):
        self.rpcs[name] = fn


class PluginTest(unittest.TestCase):
    def setUp(self):
        self.sent = []
        events = types.ModuleType("hermes_cli.plugin_events")
        events.broadcast_plugin_event = lambda pid, ev, payload: self.sent.append((pid, ev, payload))
        sys.modules["hermes_cli"] = types.ModuleType("hermes_cli")
        sys.modules["hermes_cli.plugin_events"] = events
        self.mod = load()
        self.ctx = FakeCtx()
        self.mod.register(self.ctx)

    def tearDown(self):
        sys.modules.pop("hermes_cli.plugin_events", None)
        sys.modules.pop("hermes_cli", None)

    def test_registers_hooks_and_rpc(self):
        self.assertEqual(set(self.ctx.hooks), {"on_session_prompt", "on_session_prompt_settled", "on_session_end"})
        self.assertEqual(set(self.ctx.rpcs), {"prompts", "transcribe"})

    def test_prompt_lifecycle_carries_ids_only(self):
        self.ctx.hooks["on_session_prompt"](session_id="s1", kind="approval", prompt_id="p1", execution_generation=4,
                                            params={"command": "rm -rf /secret-path", "description": "danger"})
        self.assertEqual(self.ctx.rpcs["prompts"]({})["prompts"][0]["prompt_id"], "p1")
        self.ctx.hooks["on_session_prompt_settled"](session_id="s1", kind="approval", prompt_id="p1", reason="answered")
        self.assertEqual(self.ctx.rpcs["prompts"]({}), {"prompts": []})
        self.assertEqual([e for _, e, _ in self.sent], ["prompt.opened", "prompt.settled"])
        self.assertTrue(all(pid == "hermes-android" for pid, _, _ in self.sent))
        wire = json.dumps([p for _, _, p in self.sent])
        self.assertNotIn("secret-path", wire)
        self.assertNotIn("danger", wire)
        opened = self.sent[0][2]
        self.assertEqual(set(opened), {"session_id", "prompt_id", "kind", "execution_generation", "opened_at"})

    def test_turn_end(self):
        hook = self.ctx.hooks["on_session_end"]
        hook(session_id="s1", turn_id="t1", completed=True, failed=False, interrupted=False, platform="local", model="m")
        hook(session_id="s1", turn_id="t2", completed=False, failed=True, interrupted=False)
        hook(session_id="s1", turn_id="t3", completed=False, failed=False, interrupted=True)  # stopped: quiet
        self.assertEqual([(e, p["outcome"]) for _, e, p in self.sent], [("turn.ended", "done"), ("turn.ended", "error")])

    def test_bad_input_is_ignored(self):
        self.ctx.hooks["on_session_prompt"](session_id=None, kind="approval", prompt_id="p1")
        self.ctx.hooks["on_session_prompt"](session_id="s", kind="approval", prompt_id="x" * 300)
        self.ctx.hooks["on_session_end"](session_id=7)
        self.assertEqual(self.sent, [])

    def test_a_failing_broadcast_never_raises(self):
        sys.modules["hermes_cli.plugin_events"].broadcast_plugin_event = lambda *a: 1 / 0
        self.ctx.hooks["on_session_prompt"](session_id="s", kind="clarify", prompt_id="p")
        self.assertEqual(len(self.ctx.rpcs["prompts"]({})["prompts"]), 1)

    def test_table_is_bounded(self):
        for i in range(self.mod.MAX_OPEN + 10):
            self.ctx.hooks["on_session_prompt"](session_id="s", kind="clarify", prompt_id=f"p{i}")
        self.assertEqual(len(self.ctx.rpcs["prompts"]({})["prompts"]), self.mod.MAX_OPEN)


if __name__ == "__main__":
    unittest.main()


class TranscribeTest(unittest.TestCase):
    def setUp(self):
        self.calls = []
        transcriber = types.ModuleType("speech.transcription.transcriber")

        def transcribe_audio(path, model=None, source=None, **_):
            with open(path, "rb") as f:
                self.calls.append((path, f.read(), source))
            return {"success": True, "transcript": "  book the 9:40 to Lisbon  "}

        transcriber.transcribe_audio = transcribe_audio
        for name in ("speech", "speech.transcription"):
            sys.modules[name] = types.ModuleType(name)
        sys.modules["speech.transcription.transcriber"] = transcriber
        self.mod = load()

    def tearDown(self):
        for name in ("speech.transcription.transcriber", "speech.transcription", "speech"):
            sys.modules.pop(name, None)

    def test_bytes_in_text_out_and_the_file_is_gone(self):
        import base64
        import os
        out = self.mod.transcribe({"audio_base64": base64.b64encode(b"AAC!").decode(), "ext": "m4a"})
        self.assertEqual(out, {"text": "book the 9:40 to Lisbon"})
        path, data, source = self.calls[0]
        self.assertEqual((data, source), (b"AAC!", "hermes-android"))
        self.assertTrue(path.endswith(".m4a"))
        self.assertFalse(os.path.exists(path))

    def test_refuses_what_is_not_audio(self):
        import base64
        good = base64.b64encode(b"x").decode()
        for params in ({"audio_base64": good, "ext": "sh"}, {"audio_base64": good, "ext": "../m4a"},
                       {"audio_base64": "not base64!", "ext": "m4a"}, {"audio_base64": "", "ext": "m4a"},
                       {"path": "/etc/passwd", "ext": "m4a"}, None):
            self.assertIn("error", self.mod.transcribe(params), params)
        self.assertEqual(self.calls, [])

    def test_a_failed_transcription_says_why(self):
        import base64
        sys.modules["speech.transcription.transcriber"].transcribe_audio = lambda *a, **k: {"success": False, "error": "no STT provider"}
        out = self.mod.transcribe({"audio_base64": base64.b64encode(b"x").decode(), "ext": "ogg"})
        self.assertEqual(out, {"error": "no STT provider"})

