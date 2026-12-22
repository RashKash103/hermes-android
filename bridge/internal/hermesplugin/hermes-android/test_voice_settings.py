import json
import sys
import types
import unittest
from unittest import mock

import voice_settings as v


class VoiceSettingsTest(unittest.TestCase):
    def setUp(self):
        self.config = {"voice": {"voice_chat_mode": "chained"}, "tts": {"provider": "openai", "openai": {"voice": "nova"}}}
        self.saved = []
        self.managed = False
        self.locked = set()

        def save(patch, merge_existing=False):
            self.assertTrue(merge_existing, "a partial save must merge into what's there")
            self.saved.append(patch)

        modules = {
            "hermes_cli": types.ModuleType("hermes_cli"),
            "hermes_cli.config": types.SimpleNamespace(
                is_managed=lambda: self.managed, load_config_readonly=lambda: self.config, save_config=save),
            "hermes_cli.config_store": types.SimpleNamespace(
                managed_key_refusal=lambda key, action: f"{key} is managed" if key in self.locked else None),
        }
        patcher = mock.patch.dict(sys.modules, modules)
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_reads_every_setting_with_its_value(self):
        got = {s["key"]: s for s in v.voice_settings()["settings"]}
        self.assertEqual(got["voice.voice_chat_mode"]["value"], "chained")
        self.assertIn("gpt-live", got["voice.voice_chat_mode"]["choices"])
        self.assertEqual(got["tts.openai.voice"]["value"], "nova")
        self.assertEqual(got["stt.provider"]["value"], "")

    def test_saves_only_listed_settings_as_one_merged_patch(self):
        out = v.set_voice_settings({"values": {"voice.voice_chat_mode": "gpt-live", "tts.openai.voice": "marin", "stt.language": "pt-BR"}})
        self.assertEqual(out, {"saved": ["stt.language", "tts.openai.voice", "voice.voice_chat_mode"]})
        self.assertEqual(self.saved, [{"voice": {"voice_chat_mode": "gpt-live"}, "tts": {"openai": {"voice": "marin"}}, "stt": {"language": "pt-BR"}}])

    def test_refuses_anything_else_and_saves_nothing(self):
        for values in ({"approvals.mode": "off"}, {"stt.provider": "local_command"}, {"tts.provider": "command"},
                       {"tts.edge.voice": "../x"}, {"tts.edge.voice": "https://x"}, {"tts.edge.voice": ""},
                       {"stt.language": "english please"}, {"voice.voice_chat_mode": 3},
                       {"voice.voice_chat_mode": "gpt-live", "model.default": "x/y"}, {}, None):
            self.assertIn("error", v.set_voice_settings({"values": values}), values)
        self.assertEqual(self.saved, [])

    def test_a_managed_config_saves_nothing(self):
        self.locked.add("tts.provider")
        self.assertIn("managed", v.set_voice_settings({"values": {"voice.voice_chat_mode": "auto", "tts.provider": "edge"}})["error"])
        self.managed = True
        self.assertIn("error", v.set_voice_settings({"values": {"voice.voice_chat_mode": "auto"}}))
        self.assertEqual(self.saved, [])

    def test_the_list_never_holds_a_command_or_an_approval(self):
        for spec in v.specs():
            self.assertTrue(spec["key"].split(".")[0] in ("voice", "tts", "stt"), spec)
            self.assertNotIn("command", json.dumps(spec.get("choices", [])))


if __name__ == "__main__":
    unittest.main()
