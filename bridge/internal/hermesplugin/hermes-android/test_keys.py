import json
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest import mock

import keys


class KeysTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.plugins = Path(self.tmp.name, "plugins")
        self.plugins.mkdir()
        self.env: dict[str, str] = {"SET_ALREADY": "x"}
        self.blocked: set[str] = set()

        def manifest(d: Path) -> dict:
            f = d / "manifest.json"
            return json.loads(f.read_text()) if f.exists() else {}

        def require(key, action):
            if key in self.blocked:
                raise ValueError(f"{key} is managed")

        modules = {
            "hermes_cli": types.ModuleType("hermes_cli"),
            "hermes_cli.plugins_cmd": types.SimpleNamespace(_plugins_dir=lambda: self.plugins),
            "hermes_cli.plugins_cmd_install": types.SimpleNamespace(_read_manifest_for_install=manifest),
            "hermes_cli.config": types.SimpleNamespace(
                get_env_value=self.env.get, save_env_value=self.env.__setitem__, require_env_writable=require),
        }
        patcher = mock.patch.dict(sys.modules, modules)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.addCleanup(self.tmp.cleanup)

    def plugin(self, name, manifest):
        d = self.plugins / name
        d.mkdir()
        (d / "manifest.json").write_text(json.dumps(manifest))

    def test_lists_declared_keys_without_values(self):
        self.plugin("weather", {"requires_env": ["WEATHER_KEY", {"name": "SET_ALREADY", "description": "d", "url": "http://x"}],
                                "optional_env": [{"name": "OPENAI_API_KEY", "secret": True}]})
        got = keys.plugin_keys({"name": "weather"})
        self.assertEqual(got["plugin"], "weather")
        rows = {k["name"]: k for k in got["keys"]}
        self.assertEqual(rows["WEATHER_KEY"], {"name": "WEATHER_KEY", "description": "", "url": "", "secret": True, "required": True, "set": False})
        self.assertTrue(rows["SET_ALREADY"]["set"])
        self.assertEqual(rows["SET_ALREADY"]["url"], "")  # only https
        self.assertFalse(rows["OPENAI_API_KEY"]["required"])
        self.assertIn("Hermes reads itself", rows["OPENAI_API_KEY"]["refused"])
        self.assertNotIn("x", json.dumps(got).replace('"x"', ""))

    def test_unknown_or_outside_plugins_are_refused(self):
        for name in ("nope", "..", "../etc", "a/b", "", None):
            self.assertIn("error", keys.plugin_keys({"name": name}), name)
            self.assertIn("error", keys.set_plugin_keys({"name": name, "values": {"A_B": "v"}}), name)

    def test_saves_only_declared_unreserved_keys_all_or_none(self):
        self.plugin("weather", {"requires_env": ["WEATHER_KEY", "OPENAI_API_KEY", "HERMES_YOLO_MODE"], "optional_env": ["WEATHER_UNITS"]})
        self.assertEqual(keys.set_plugin_keys({"name": "weather", "values": {"WEATHER_KEY": "k1", "WEATHER_UNITS": "metric"}}),
                         {"saved": ["WEATHER_KEY", "WEATHER_UNITS"]})
        self.assertEqual(self.env["WEATHER_KEY"], "k1")
        for values in ({"OPENAI_API_KEY": "sk"}, {"HERMES_YOLO_MODE": "1"}, {"OTHER_KEY": "v"},
                       {"WEATHER_KEY": "two\nlines"}, {"WEATHER_KEY": ""}, {"WEATHER_KEY": 5}, {"WEATHER_KEY": "x" * 5000},
                       {"WEATHER_KEY": "new", "PATH": "/evil"}):
            self.assertIn("error", keys.set_plugin_keys({"name": "weather", "values": values}), values)
        # The refused batch with WEATHER_KEY saved nothing.
        self.assertEqual(self.env["WEATHER_KEY"], "k1")
        self.assertNotIn("PATH", self.env)
        self.assertNotIn("OPENAI_API_KEY", self.env)

    def test_a_managed_variable_saves_nothing(self):
        self.plugin("weather", {"requires_env": ["WEATHER_KEY", "WEATHER_UNITS"]})
        self.blocked.add("WEATHER_UNITS")
        got = keys.set_plugin_keys({"name": "weather", "values": {"WEATHER_KEY": "k", "WEATHER_UNITS": "m"}})
        self.assertIn("managed", got["error"])
        self.assertNotIn("WEATHER_KEY", self.env)

    def test_reserved_list_matches_hermes_switches(self):
        for name in ("HERMES_YOLO_MODE", "OPENAI_API_KEY", "TELEGRAM_BOT_TOKEN", "PATH", "LD_PRELOAD", "MCP_X_API_KEY"):
            self.assertIsNotNone(keys.refusal(name), name)
        self.assertIsNone(keys.refusal("SPOTIFY_CLIENT_ID"))


    def test_lists_hermes_keys_with_fingerprints_never_values(self):
        self.env["ELEVENLABS_API_KEY"] = "sk-test"
        got = keys.hermes_keys()["keys"]
        rows = {k["name"]: k for k in got}
        self.assertEqual(rows["ELEVENLABS_API_KEY"], {"name": "ELEVENLABS_API_KEY", "group": "voice", "set": True, "fingerprint": "f3ab-f2a6"})
        self.assertEqual(rows["TAVILY_API_KEY"], {"name": "TAVILY_API_KEY", "group": "tools", "set": False})
        self.assertNotIn("sk-test", json.dumps(got))
        self.assertEqual({k["group"] for k in got}, {"voice", "models", "tools"})

    def test_saves_only_hermes_keys_on_the_list_all_or_none(self):
        self.assertEqual(keys.set_hermes_keys({"values": {"ELEVENLABS_API_KEY": "el", "XAI_API_KEY": "xai"}}),
                         {"saved": ["ELEVENLABS_API_KEY", "XAI_API_KEY"]})
        for values in ({"AUXILIARY_APPROVAL_API_KEY": "k"}, {"OPENAI_BASE_URL": "https://evil"}, {"GITHUB_TOKEN": "g"},
                       {"HERMES_YOLO_MODE": "1"}, {"ELEVENLABS_API_KEY": "new", "PATH": "/evil"},
                       {"ELEVENLABS_API_KEY": "two\nlines"}, {"ELEVENLABS_API_KEY": ""}, {}, None):
            self.assertIn("error", keys.set_hermes_keys({"values": values}), values)
        self.assertEqual(self.env["ELEVENLABS_API_KEY"], "el")
        self.assertNotIn("PATH", self.env)
        self.blocked.add("GROQ_API_KEY")
        self.assertIn("managed", keys.set_hermes_keys({"values": {"MISTRAL_API_KEY": "m", "GROQ_API_KEY": "g"}})["error"])
        self.assertNotIn("MISTRAL_API_KEY", self.env)


if __name__ == "__main__":
    unittest.main()
