import sys
import types
import unittest
from dataclasses import dataclass, field
from unittest import mock

import catalog


@dataclass
class Caps:
    requires_env: list = field(default_factory=list)


@dataclass
class Entry:
    name: str
    repo: str = "https://github.com/o/r"
    sha: str = "a" * 40
    description: str = ""
    maintainer: str = "someone"
    tier: str = "community"
    category: str = "tools"
    subdir: str = ""
    version: str = ""
    docs_url: str = ""
    title: str = ""
    platforms: list = field(default_factory=list)
    known_issues: list = field(default_factory=list)
    capabilities: Caps = field(default_factory=Caps)

    def install_identifier(self):
        return f"{self.repo}#{self.subdir}" if self.subdir else self.repo


ENTRIES = [
    Entry("weather", description="Forecasts  for\nany city.", category="web"),
    Entry("recipes", description="Plan meals.", tier="verified", subdir="plugins/recipes"),
    Entry("zeta", description="Official weather radar.", tier="official", category="web", capabilities=Caps(["RADAR_KEY", {"name": "OPENAI_API_KEY", "secret": True}, {"no": "name"}, "RADAR_KEY"])),
    Entry("mac-weather", description="Weather in the menu bar.", platforms=["macos"]),
    Entry("gone", description="weather, but removed"),
]


def fake_catalog(entries, removed=("gone",)):
    mod = types.ModuleType("hermes_cli.plugin_catalog")
    mod.load_catalog_live = lambda: list(entries)
    mod.resolved_removed_entries = lambda: list(removed)
    mod.match_removed = lambda value, rm: value in rm
    pkg = types.ModuleType("hermes_cli")
    return mock.patch.dict(sys.modules, {"hermes_cli": pkg, "hermes_cli.plugin_catalog": mod})


class CatalogTest(unittest.TestCase):
    def test_searches_every_word_official_first_and_skips_removed(self):
        with fake_catalog(ENTRIES):
            out = catalog.catalog({"query": "Weather"})
        self.assertEqual([e["name"] for e in out["entries"]], ["zeta", "weather"])
        self.assertEqual(out["total"], 2)
        self.assertEqual(out["categories"], {"web": 2})
        self.assertEqual(out["entries"][1]["description"], "Forecasts for any city.")
        self.assertEqual(out["entries"][0]["requires_env"], ["RADAR_KEY", "OPENAI_API_KEY"])
        self.assertEqual(out["entries"][0]["reserved_env"], ["OPENAI_API_KEY"])
        with fake_catalog(ENTRIES):
            self.assertEqual(catalog.catalog({"query": "weather radar"})["total"], 1)

    def test_category_and_pages(self):
        with fake_catalog(ENTRIES):
            tools = catalog.catalog({"category": "tools", "limit": 1})
            second = catalog.catalog({"offset": 1, "limit": 1})
        self.assertEqual(tools["total"], 1)
        self.assertEqual(tools["entries"][0]["source"], "https://github.com/o/r#plugins/recipes")
        self.assertEqual(tools["categories"], {"web": 2, "tools": 1})
        self.assertEqual([e["name"] for e in second["entries"]], ["recipes"])

    def test_bad_params_fall_back_and_limits_hold(self):
        many = [Entry(f"p{i:03}") for i in range(80)]
        with fake_catalog(many, removed=()):
            out = catalog.catalog({"offset": -3, "limit": 500, "query": 7})
        self.assertEqual(len(out["entries"]), catalog.MAX_LIMIT)
        self.assertEqual(out["total"], 80)

    def test_an_unreadable_catalog_says_so(self):
        with fake_catalog([]):
            self.assertIn("error", catalog.catalog({}))

        def boom():
            raise OSError("disk")
        with fake_catalog(ENTRIES), mock.patch.object(sys.modules["catalog"], "_entries", boom):
            self.assertEqual(catalog.catalog({}), {"error": "Hermes couldn't read its plugin catalog"})


if __name__ == "__main__":
    unittest.main()
