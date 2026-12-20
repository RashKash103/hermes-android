"""Tests for progress.py: trackers made, moved forward and back, finished and listed."""
import os
import tempfile
import unittest

import progress


class ProgressTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.folder = os.path.join(d.name, "progress")

    def show(self, args, now=1000.0, session="s1"):
        return progress.show(args, session, self.folder, now=now)

    def test_steps_move_forward_and_back(self):
        answer, r = self.show({"title": "Ship it", "steps": ["Plan", {"label": "Docs", "state": "skipped"}, "Build", "Test"], "current": 2})
        self.assertEqual(answer["progress_id"], "ship-it")
        self.assertEqual([s["state"] for s in r["steps"]], ["done", "skipped", "active", "pending"])
        self.assertEqual(r["status"], "running")
        self.assertTrue(os.path.exists(os.path.join(self.folder, r["ref"] + ".json")))
        # Feedback sends it back a step, waiting on the user.
        _, r = self.show({"progress_id": "ship-it", "current": 0, "status": "waiting", "note": "Which branch?"}, now=1100.0)
        self.assertEqual([s["state"] for s in r["steps"]], ["active", "skipped", "pending", "pending"])
        self.assertEqual((r["status"], r["note"], r["version"]), ("waiting", "Which branch?", 2))
        self.assertEqual(r["started_at"], 1000.0)

    def test_done_finishes_the_steps_and_a_finished_one_needs_restarting(self):
        self.show({"title": "Migrate", "steps": ["One", "Two"], "percent": 40})
        _, r = self.show({"progress_id": "migrate", "status": "done", "note": "All moved"})
        self.assertEqual([s["state"] for s in r["steps"]], ["done", "done"])
        self.assertEqual(r["percent"], 100.0)
        answer, r = self.show({"progress_id": "migrate", "current": 0})
        self.assertIsNone(r)
        self.assertIn("finished", answer["error"])
        _, r = self.show({"progress_id": "migrate", "status": "running", "current": 0})
        self.assertEqual(r["status"], "running")

    def test_bad_calls_are_refused(self):
        for args, why in [
            ({}, "title"),
            ({"progress_id": "ghost"}, "no tracker"),
            ({"title": "X"}, "steps or a percent"),
            ({"title": "X", "steps": []}, "non-empty"),
            ({"title": "X", "steps": ["a"] * 13}, "at most"),
            ({"title": "X", "steps": [{"label": "a", "state": "maybe"}]}, "state"),
            ({"title": "X", "steps": ["a"], "current": 3}, "index"),
            ({"title": "X", "percent": 140}, "0 to 100"),
            ({"title": "X", "percent": True}, "0 to 100"),
            ({"title": "X", "percent": 5, "status": "sleeping"}, "status"),
        ]:
            answer, r = self.show(args)
            self.assertIsNone(r, args)
            self.assertIn(why, answer["error"], args)

    def test_listing(self):
        self.show({"title": "Mine", "percent": 10}, now=1000.0)
        self.show({"title": "Other", "percent": 10}, now=1001.0, session="s2")
        self.show({"title": "Old", "percent": 10}, now=1002.0)
        self.show({"progress_id": "old", "status": "done"}, now=1003.0)
        later = 1003.0 + progress.CONCLUDED_LISTED_S + 1
        everything = progress.listed({}, self.folder, now=later)["trackers"]
        self.assertEqual([t["id"] for t in everything], ["other", "mine"])
        self.assertEqual([t["id"] for t in progress.listed({"session_id": "s1"}, self.folder, now=later)["trackers"]], ["old", "mine"])
        self.assertEqual(progress.listed({"ref": "zz"}, self.folder)["trackers"], [])
        self.assertIn("error", progress.listed({"session_id": "../x"}, self.folder))

    def test_titles_are_one_short_line(self):
        _, r = self.show({"title": "  Long\n" + "word " * 40, "percent": 1})
        self.assertLessEqual(len(r["title"]), progress.MAX_TITLE)
        self.assertNotIn("\n", r["title"])

    def test_kept_trackers_are_bounded(self):
        for i in range(progress.MAX_KEPT + 5):
            self.show({"title": f"t{i}", "percent": 1}, now=1000.0 + i)
        self.assertEqual(len(os.listdir(self.folder)), progress.MAX_KEPT)


if __name__ == "__main__":
    unittest.main()
