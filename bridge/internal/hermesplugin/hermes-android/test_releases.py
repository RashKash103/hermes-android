"""Tests for the release tracker: run with python3 -m unittest from this folder."""

import datetime
import json
import os
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import releases  # noqa: E402

TODAY = datetime.date(2026, 12, 20)


class ReleasesTest(unittest.TestCase):
    def add(self, entries, **kw):
        out, answer = releases.apply(entries, {"action": "add", **kw})
        self.assertNotIn("error", answer, answer)
        return out

    def test_add_update_and_remove_by_title(self):
        e = self.add([], title="Dune: Part Three", kind="film", date="2026-12-29", image="https://img.example/d.jpg")
        self.assertEqual(e[0]["kind"], "Film")
        # The same title, however it's written, is the same entry: a date announced later.
        e = self.add(e, title="dune part three", date="2026-12-18", note="IMAX")
        self.assertEqual(len(e), 1)
        self.assertEqual((e[0]["date"], e[0]["note"], e[0]["image"]), ("2026-12-18", "IMAX", "https://img.example/d.jpg"))
        e, answer = releases.apply(e, {"action": "remove", "title": "DUNE: Part Three"})
        self.assertEqual((e, answer["removed"]), ([], "dune part three"))

    def test_refuses_what_it_cant_keep(self):
        for bad in ({"date": "next spring"}, {"date": "2026-02-30"}, {"image": "http://img.example/x.jpg"},
                    {"kind": "Podcast"}, {"title": " "}):
            _, answer = releases.apply([], {"action": "add", "title": "X", **bad})
            self.assertIn("error", answer, bad)
        _, answer = releases.apply([], {"action": "update", "title": "Nothing"})
        self.assertIn("error", answer)
        _, answer = releases.apply([], {"action": "explode"})
        self.assertIn("error", answer)

    def test_the_dashboard_orders_what_is_coming(self):
        e = []
        e = self.add(e, title="Later", kind="Book", date="2027-03-01")
        e = self.add(e, title="Unannounced", kind="Game")
        e = self.add(e, title="Soon", kind="Show", date="2026-12-21", note="S3")
        e = self.add(e, title="Last week", kind="Album", date="2026-12-13")
        e = self.add(e, title="Long ago", kind="Film", date="2025-01-01")
        board = releases.render(e, TODAY)
        by_title = {s.get("title"): s for s in board["sections"]}
        coming = by_title["Coming up"]["items"]
        self.assertEqual([t["title"] for t in coming], ["Soon", "Later", "Unannounced"])
        self.assertEqual(coming[0]["subtitle"], "Show · S3")
        self.assertEqual(coming[2]["badge"], "TBA")
        self.assertEqual([t["title"] for t in by_title["Just out"]["items"]], ["Last week"])
        events = by_title["Calendar"]["events"]
        self.assertEqual([ev["title"] for ev in events], ["Long ago", "Last week", "Soon", "Later"])
        self.assertEqual(events[1]["tone"], "good")
        self.assertEqual(board["sections"][-1]["type"], "form")

    def test_an_empty_tracker_says_how_to_start(self):
        board = releases.render([], TODAY)
        self.assertEqual([s["type"] for s in board["sections"]], ["text", "form"])

    def test_saves_and_loads(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "sub", "releases.json")
            self.assertEqual(releases.load(path), [])
            releases.save(path, [{"title": "A", "kind": "Film"}])
            self.assertEqual(releases.load(path), [{"title": "A", "kind": "Film"}])
            with open(path, "w") as f:
                f.write("{not json")
            self.assertEqual(releases.load(path), [])

    def test_schema_is_what_hermes_takes(self):
        self.assertEqual(releases.SCHEMA["name"], "releases")
        self.assertIn("never", releases.DESCRIPTION)
        json.dumps(releases.SCHEMA)


if __name__ == "__main__":
    unittest.main()
