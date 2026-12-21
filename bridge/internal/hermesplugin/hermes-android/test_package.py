"""Loads the plugin as Hermes does, a package (hermes_plugins.hermes_android), and calls each RPC
wrapper. The other tests import the modules one by one, which can't catch a wrapper that loads the
wrong thing: a function named like its module (catalog, install) shadows it in the package."""
import importlib.util
import os
import sys
import types
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
NAME = "hermes_plugins.hermes_android"


def load():
    for key in [k for k in sys.modules if k == NAME or k.startswith(NAME + ".")]:
        del sys.modules[key]
    if "hermes_plugins" not in sys.modules:
        ns = types.ModuleType("hermes_plugins")
        ns.__path__ = []
        sys.modules["hermes_plugins"] = ns
    spec = importlib.util.spec_from_file_location(NAME, HERE / "__init__.py", submodule_search_locations=[str(HERE)])
    module = importlib.util.module_from_spec(spec)
    module.__package__ = NAME
    module.__path__ = [str(HERE)]
    sys.modules[NAME] = module
    spec.loader.exec_module(module)
    return module


class PackageTest(unittest.TestCase):
    def setUp(self):
        self.pkg = load()

    def test_wrappers_reach_their_modules(self):
        # Each wrapper that delegates to a module of the same purpose gets the module, not itself.
        for name, attr in (("catalog", "catalog"), ("install", "install"), ("keys", "plugin_keys")):
            mod = self.pkg._submodule(name)
            self.assertIsInstance(mod, types.ModuleType, name)
            self.assertEqual(mod.__name__, f"{NAME}.{name}")
            self.assertTrue(callable(getattr(mod, attr)), name)

    def test_each_wrapper_runs(self):
        with mock.patch.dict(os.environ, {"HERMES_ANDROID_INSTALLER_COMMAND": ""}):
            self.assertEqual(self.pkg.install({"kind": "mcp"})["status"], "failed")
        # Without Hermes' catalog it says so, rather than raising.
        self.assertIn("error", self.pkg.catalog({}))
        self.assertIn("error", self.pkg.catalog_readme({"name": "nope"}))
        self.assertIn("error", self.pkg.preview_file({"path": "/etc/passwd"}))
        self.assertIn("error", self.pkg.refresh_artifact({"id": "../etc/passwd"}))
        # The keys wrappers reach keys.py, which reads the plugins directory through Hermes.
        with mock.patch.dict(sys.modules, {"hermes_cli": types.ModuleType("hermes_cli"),
                                           "hermes_cli.plugins_cmd": types.SimpleNamespace(_plugins_dir=lambda: HERE / "no-such-dir")}):
            self.assertIn("isn't one of the plugins", self.pkg.plugin_keys({"name": "nope"})["error"])
            self.assertIn("isn't one of the plugins", self.pkg.set_plugin_keys({"name": "nope", "values": {"A_B": "v"}})["error"])


if __name__ == "__main__":
    unittest.main()
