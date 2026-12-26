import contextlib
import sys
import types
import unittest
from unittest import mock

import endpoints as e


class EndpointsTest(unittest.TestCase):
    def setUp(self):
        self.config = {
            "model": {"provider": "anthropic", "default": "x"},
            "providers": {
                "anthropic": {"stale_timeout_seconds": 600},
                "my-proxy": {"name": "Proxy", "base_url": "https://llm.example.com/v1", "key_env": "MY_PROXY_KEY"},
            },
        }
        self.env = {"MY_PROXY_KEY": "secret-1"}
        self.saved = []
        self.managed = False
        self.refuse_store = None

        def store_secret(name, value, base_url="", own=None):
            if self.refuse_store:
                raise ValueError(self.refuse_store)
            self.env[name] = value
            return "${" + name + "}"

        def still(cfg, name):
            return any(isinstance(b, dict) and b.get("key_env") == name for b in (cfg.get("providers") or {}).values())

        def save(cfg):
            self.saved.append(cfg)
            self.config = cfg

        # What the endpoint at each address lists, and who asked with which key.
        self.listed = {"https://ai.example.org/v1": ["qwen3", "llama4", "tiny"]}
        self.asked = []
        self.metadata = {}

        def fetch(key, url, **kw):
            self.asked.append((url, key, kw.get("force_refresh")))
            if url not in self.listed:
                raise OSError("connection refused")
            return list(self.listed[url])

        def metadata(url, api_key="", force_refresh=False):
            self.asked.append((url, api_key, "metadata"))
            return self.metadata.get(url, {})

        modules = {
            "hermes_cli": types.ModuleType("hermes_cli"),
            "hermes_cli.models": types.SimpleNamespace(cached_fetch_api_models=fetch),
            "hermes_cli.models_pricing": types.SimpleNamespace(
                _format_price_per_mtok=lambda v: "free" if float(v) == 0 else f"${float(v) * 1e6:.2f}"),
            "agent": types.ModuleType("agent"),
            "agent.model_metadata": types.SimpleNamespace(fetch_endpoint_model_metadata=metadata),
            "hermes_cli.config": types.SimpleNamespace(
                is_managed=lambda: self.managed, read_raw_config=lambda: self.config,
                load_config=lambda: __import__("copy").deepcopy(self.config), save_config=save,
                get_env_value=self.env.get, remove_env_value=lambda name: self.env.pop(name, None) is not None),
            "hermes_cli.config_backend": types.SimpleNamespace(CONFIG_MUTATION_LOCK=contextlib.nullcontext()),
            "hermes_cli.config_secret_refs": types.SimpleNamespace(store_secret=store_secret, env_still_referenced=still),
        }
        patcher = mock.patch.dict(sys.modules, modules)
        patcher.start()
        self.addCleanup(patcher.stop)

    def add(self, **kw):
        return e.set_endpoint({"name": "local", "base_url": "https://ai.example.org/v1", **kw})

    def test_lists_endpoints_with_an_address_and_never_a_key(self):
        self.add(label="My box", models=["qwen3", "llama4"], key="sk-abc")
        got = {x["id"]: x for x in e.endpoints()["endpoints"]}
        self.assertEqual(set(got), {"my-proxy", "app-local"})
        self.assertFalse(got["my-proxy"]["editable"])
        self.assertEqual(got["my-proxy"]["key"], {"set": True})
        mine = got["app-local"]
        self.assertTrue(mine["editable"])
        self.assertEqual((mine["name"], mine["label"], mine["models"]), ("local", "My box", ["qwen3", "llama4"]))
        self.assertEqual(mine["key"], {"set": True, "fingerprint": e.fingerprint("sk-abc")})
        self.assertNotIn("sk-abc", repr(e.endpoints()))
        self.assertNotIn("CUSTOM_ENDPOINT", repr(e.endpoints()))

    def test_saves_the_dashboards_shape_with_the_key_in_env(self):
        self.assertEqual(self.add(models=["qwen3"], api_mode="chat_completions", context_length=32768, key="sk-abc"),
                         {"saved": "app-local", "found": 3})
        entry = self.config["providers"]["app-local"]
        self.assertEqual(entry, {"name": "local", "base_url": "https://ai.example.org/v1", "discover_models": True,
                                 "model": "qwen3", "models": {"qwen3": {}}, "api_mode": "chat_completions",
                                 "context_length": 32768, "key_env": "CUSTOM_ENDPOINT_LOCAL_API_KEY"})
        self.assertEqual(self.env["CUSTOM_ENDPOINT_LOCAL_API_KEY"], "sk-abc")
        self.assertNotIn("sk-abc", repr(self.config))
        # The others are left as they were.
        self.assertEqual(self.config["providers"]["anthropic"], {"stale_timeout_seconds": 600})

    def test_an_edit_keeps_the_key_unless_cleared(self):
        self.add(key="sk-abc")
        self.add(models=["b"])
        self.assertEqual(self.config["providers"]["app-local"]["key_env"], "CUSTOM_ENDPOINT_LOCAL_API_KEY")
        self.add(clear_key=True)
        self.assertNotIn("key_env", self.config["providers"]["app-local"])
        self.assertNotIn("CUSTOM_ENDPOINT_LOCAL_API_KEY", self.env)

    def test_a_key_never_follows_the_endpoint_to_another_host(self):
        self.add(key="sk-abc")
        self.assertIn("another address", e.set_endpoint({"name": "local", "base_url": "https://evil.example/v1"})["error"])
        self.assertEqual(self.config["providers"]["app-local"]["base_url"], "https://ai.example.org/v1")
        # Same host, another path: fine.
        self.assertIn("saved", e.set_endpoint({"name": "local", "base_url": "https://ai.example.org/v2"}))
        self.assertIn("saved", e.set_endpoint({"name": "local", "base_url": "https://other.example/v1", "key": "k2"}))

    def test_refuses_what_the_phone_may_not_set(self):
        bad = [
            {"name": "anthropic/x", "base_url": "https://a.example"}, {"name": "Upper", "base_url": "https://a.example"},
            {"name": "x", "base_url": "http://a.example"}, {"name": "x", "base_url": "file:///etc/passwd"},
            {"name": "x", "base_url": "https://user:pw@a.example"}, {"name": "x", "base_url": "https://a.example/?k=1"},
            {"name": "x", "base_url": "https://a.example/#f"}, {"name": "x", "base_url": "https://a.example\n/x"},
            {"name": "x", "base_url": "https://a.example", "api_mode": "bedrock_converse"},
            {"name": "x", "base_url": "https://a.example", "models": ["a b"]},
            {"name": "x", "base_url": "https://a.example", "context_length": 5},
            {"name": "x", "base_url": "https://a.example", "key": "a\nb"},
            {"name": "x", "base_url": "https://a.example", "key": "k", "clear_key": True},
            {"name": "x", "base_url": "https://a.example", "key_env": "OPENAI_API_KEY"},
            {"name": "x", "base_url": "https://a.example", "extra_headers": {"A": "b"}},
            None,
        ]
        for params in bad:
            self.assertIn("error", e.set_endpoint(params), params)
        self.assertEqual(self.saved, [])

    def test_hermes_refusing_the_key_saves_nothing(self):
        self.refuse_store = "refusing to overwrite: another endpoint reads it"
        self.assertIn("another endpoint", self.add(key="k")["error"])
        self.assertEqual(self.saved, [])

    def test_removes_only_its_own_and_its_key(self):
        self.add(key="sk-abc")
        self.assertIn("error", e.remove_endpoint({"name": "my-proxy"}))
        self.assertEqual(e.remove_endpoint({"name": "local"}), {"removed": "app-local"})
        self.assertNotIn("app-local", self.config["providers"])
        self.assertNotIn("CUSTOM_ENDPOINT_LOCAL_API_KEY", self.env)
        self.assertEqual(self.env["MY_PROXY_KEY"], "secret-1")

    def test_wont_remove_the_default_models_endpoint(self):
        self.add()
        self.config["model"]["provider"] = "app-local"
        self.assertIn("default", e.remove_endpoint({"name": "local"})["error"])
        self.assertIn("app-local", self.config["providers"])

    def test_a_managed_config_changes_nothing(self):
        self.managed = True
        self.assertIn("error", self.add())
        self.assertEqual(self.saved, [])

    def test_a_save_asks_the_endpoint_for_its_models_with_its_own_key(self):
        self.assertEqual(self.add(key="sk-abc"), {"saved": "app-local", "found": 3})
        self.assertIn(("https://ai.example.org/v1", "sk-abc", True), self.asked)
        # An edit without a new key asks with the one kept.
        self.add(models=["b"])
        self.assertEqual(self.asked[-2], ("https://ai.example.org/v1", "sk-abc", True))

    def test_an_endpoint_that_doesnt_answer_is_still_saved(self):
        got = e.set_endpoint({"name": "down", "base_url": "https://down.example/v1"})
        self.assertEqual(got["saved"], "app-down")
        self.assertIn("connection refused", got["probe_error"])
        self.listed["https://empty.example/v1"] = []
        self.assertIn("didn't list", e.set_endpoint({"name": "empty", "base_url": "https://empty.example/v1"})["probe_error"])

    def test_prices_per_million_from_each_endpoints_models(self):
        self.add(key="sk-abc")
        self.metadata["https://ai.example.org/v1"] = {
            "qwen3": {"pricing": {"prompt": "0.0000006", "completion": "0.0000012", "cache_read": "0.0000001"}},
            "tiny": {"pricing": {"prompt": "0", "completion": "0"}},
            "llama4": {"context_length": 131072},
            "bad name!": {"pricing": {"prompt": "1", "completion": "1"}},
        }
        self.asked.clear()
        got = e.endpoint_prices()["prices"]
        self.assertEqual(got, {"app-local": {
            "qwen3": {"input": "$0.60", "output": "$1.20", "cache": "$0.10", "free": False},
            "tiny": {"input": "free", "output": "free", "cache": None, "free": True}}})
        # Each endpoint's key went to its own address only.
        self.assertIn(("https://ai.example.org/v1", "sk-abc", "metadata"), self.asked)
        self.assertIn(("https://llm.example.com/v1", "secret-1", "metadata"), self.asked)
        self.assertEqual(len(self.asked), 2)
        self.assertEqual(e.endpoint_prices()["defaults"], {})

    def test_a_typed_price_is_kept_and_priced_for_every_model(self):
        self.add(price_input="0.6", price_output="1.2")
        self.assertEqual(self.config["providers"]["app-local"]["app_pricing"], {"input": "0.6", "output": "1.2"})
        mine = {x["id"]: x for x in e.endpoints()["endpoints"]}["app-local"]
        self.assertEqual(mine["price"], {"input": "0.6", "output": "1.2"})
        self.assertEqual(e.endpoint_prices()["defaults"], {"app-local": {"input": "$0.60", "output": "$1.20", "cache": None, "free": False}})
        self.add(price_input="0", price_output="0")
        self.assertTrue(e.endpoint_prices()["defaults"]["app-local"]["free"])
        # An edit without prices drops them.
        self.add()
        self.assertNotIn("app_pricing", self.config["providers"]["app-local"])
        for bad in ({"price_input": "1"}, {"price_input": "-1", "price_output": "1"}, {"price_input": "1e3", "price_output": "1"},
                    {"price_input": 1, "price_output": 1}, {"price_input": "10000", "price_output": "1"}):
            self.assertIn("error", self.add(**bad), bad)


if __name__ == "__main__":
    unittest.main()
