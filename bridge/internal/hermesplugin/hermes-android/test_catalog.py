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
    image: str = ""
    screenshots: list = field(default_factory=list)
    readme: bool = True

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


README = b"""# Cards

<p align="center"><img src="docs/banner.png" alt="Banner" width="600"></p>
<!-- a comment -->
See [the docs](docs/USAGE.md#setup), [the site](https://example.com) and [top](#cards).
![Phone](./docs/phone.png "On a phone")
Up a level: [x](../../etc/passwd) and [root](/LICENSE).

[ref]: docs/shot.png
[page]: CONTRIBUTING.md

```html
<b>kept in code</b> [y](z.md)
```
<script>alert(1)</script>
"""


class ReadmeTest(unittest.TestCase):
    def setUp(self):
        self.asked = []

    def fetch(self, body):
        def get(url, accept, limit):
            self.asked.append((url, limit))
            return body
        return get

    def test_fields_carry_pictures_only_from_github_hosts(self):
        e = Entry("cards", image="https://raw.githubusercontent.com/o/r/abc/b.png",
                  screenshots=["https://user-images.githubusercontent.com/1.png", "https://evil.example/2.png", "http://github.com/3.png"])
        with fake_catalog([e, Entry("gl", repo="https://gitlab.com/o/r"), Entry("bb", repo="https://bitbucket.org/o/r")], removed=()):
            out = {x["name"]: x for x in catalog.catalog({})["entries"]}
        self.assertEqual(out["cards"]["image"], "https://raw.githubusercontent.com/o/r/abc/b.png")
        self.assertEqual(out["cards"]["screenshots"], ["https://user-images.githubusercontent.com/1.png"])
        self.assertTrue(out["cards"]["readme"])
        self.assertTrue(out["gl"]["readme"])
        self.assertFalse(out["bb"]["readme"])

    def test_readme_at_the_pinned_commit_cleaned_and_resolved(self):
        sha = "b" * 40
        with fake_catalog([Entry("cards", sha=sha)], removed=()):
            out = catalog.catalog_readme({"name": "cards"}, fetch=self.fetch(README))
        self.assertEqual(self.asked, [(f"https://raw.githubusercontent.com/o/r/{sha}/README.md", catalog.MAX_README)])
        raw, blob = f"https://raw.githubusercontent.com/o/r/{sha}/", f"https://github.com/o/r/blob/{sha}/"
        md = out["markdown"]
        self.assertEqual(out["url"], blob + "README.md")
        self.assertFalse(out["truncated"])
        self.assertIn(f"![Banner]({raw}docs/banner.png)", md)
        self.assertIn(f"[the docs]({blob}docs/USAGE.md#setup)", md)
        self.assertIn("[the site](https://example.com)", md)
        self.assertIn("[top](#cards)", md)
        self.assertIn(f'![Phone]({raw}docs/phone.png "On a phone")', md)
        self.assertIn(f"[x]({blob})", md)  # out of the repo: its root, never further
        self.assertIn(f"[root]({blob}LICENSE)", md)
        self.assertIn(f"[ref]: {raw}docs/shot.png", md)
        self.assertIn(f"[page]: {blob}CONTRIBUTING.md", md)
        self.assertIn("<b>kept in code</b> [y](z.md)", md)
        for gone in ("<p", "<script", "comment", "width="):
            self.assertNotIn(gone, md)
        self.assertIn("alert(1)", md)  # a tag's text stays, as plain text

    def test_subdir_and_gitlab(self):
        sha = "c" * 40
        with fake_catalog([Entry("mono", sha=sha, subdir="plugins/mono/"), Entry("gl", sha=sha, repo="https://gitlab.com/o/r.git")], removed=()):
            mono = catalog.catalog_readme({"name": "mono"}, fetch=self.fetch(b"![a](a.png) [up](../shared.md)"))
            gl = catalog.catalog_readme({"name": "gl"}, fetch=self.fetch(b"[a](a.md)"))
        self.assertEqual(self.asked[0][0], f"https://raw.githubusercontent.com/o/r/{sha}/plugins/mono/README.md")
        self.assertIn(f"![a](https://raw.githubusercontent.com/o/r/{sha}/plugins/mono/a.png)", mono["markdown"])
        self.assertIn(f"[up](https://github.com/o/r/blob/{sha}/plugins/shared.md)", mono["markdown"])
        self.assertEqual(self.asked[1][0], f"https://gitlab.com/o/r/-/raw/{sha}/README.md")
        self.assertIn(f"[a](https://gitlab.com/o/r/-/blob/{sha}/a.md)", gl["markdown"])

    def test_long_readme_is_cut_at_a_line(self):
        body = b"line\n" * (catalog.MAX_README // 5 + 10)
        with fake_catalog([Entry("cards")], removed=()):
            out = catalog.catalog_readme({"name": "cards"}, fetch=self.fetch(body))
        self.assertTrue(out["truncated"])
        self.assertTrue(out["markdown"].endswith("line\n"))

    def test_refusals(self):
        def failing(url, accept, limit):
            raise ValueError("the server answered 404")
        with fake_catalog([Entry("cards"), Entry("off", readme=False), Entry("bb", repo="https://bitbucket.org/o/r"),
                           Entry("short", sha="abc")], removed=()):
            self.assertIn("Say which", catalog.catalog_readme({})["error"])
            self.assertIn("isn't in", catalog.catalog_readme({"name": "nope"})["error"])
            for name in ("off", "bb", "short"):
                self.assertIn("no README", catalog.catalog_readme({"name": name}, fetch=self.fetch(b"x"))["error"])
            self.assertEqual(catalog.catalog_readme({"name": "cards"}, fetch=failing)["error"], "Couldn't get its README: the server answered 404.")
        self.assertEqual(self.asked, [])


if __name__ == "__main__":
    unittest.main()
