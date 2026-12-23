import os
import tempfile
import unittest

import temporary
from temporary import Temporary


class TemporaryTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.dir.name, "hermes-android", "temporary.json")
        self.now = 1000.0
        self.results = {}
        self.deleted = []

        def delete(sid):
            self.deleted.append(sid)
            return self.results.get(sid, {"deleted": sid})

        self.delete = delete
        self.t = Temporary(self.path, delete, clock=lambda: self.now)

    def tearDown(self):
        self.dir.cleanup()

    def again(self):
        """The same file, as Hermes would read it after a restart."""
        return Temporary(self.path, self.delete, clock=lambda: self.now)

    def test_blocks_memory_and_skills_only_in_a_temporary_thread(self):
        self.t.mark("tmp")
        block = self.t.pre_tool_call(tool_name="memory", session_id="tmp", args={"action": "add"})
        self.assertEqual("block", block["action"])
        self.assertIn("temporary thread", block["message"])
        self.assertEqual("block", self.t.pre_tool_call(tool_name="skill_manage", session_id="tmp")["action"])
        # Other tools run; other threads save as usual.
        self.assertIsNone(self.t.pre_tool_call(tool_name="web_search", session_id="tmp"))
        self.assertIsNone(self.t.pre_tool_call(tool_name="memory", session_id="other"))
        # A compressed thread's agent has a new session_id, its conversation the one the app knows.
        self.assertEqual("block", self.t.pre_tool_call(tool_name="memory", session_id="new", conversation_id="tmp")["action"])

    def test_kept_across_a_restart(self):
        self.t.mark("tmp")
        self.assertTrue(self.again().is_temporary("tmp"))

    def test_leaving_deletes_it_and_only_a_temporary_one(self):
        self.assertEqual("not_temporary", self.t.end("kept")["reason"])
        self.assertEqual([], self.deleted)
        self.t.mark("tmp")
        self.assertEqual({"deleted": "tmp"}, self.t.end("tmp"))
        self.assertFalse(self.t.is_temporary("tmp"))
        self.assertFalse(self.again().is_temporary("tmp"))

    def test_a_thread_hermes_still_holds_is_deleted_by_a_later_sweep(self):
        self.t.mark("tmp")
        self.results["tmp"] = {"error": "Hermes still has that thread open.", "reason": "still_open"}
        self.assertEqual({"pending": "tmp"}, self.t.end("tmp"))
        # Still temporary meanwhile: still nothing saved.
        self.assertEqual("block", self.t.pre_tool_call(tool_name="memory", session_id="tmp")["action"])
        self.t.sweep()
        self.assertTrue(self.t.is_temporary("tmp"))
        del self.results["tmp"]
        self.again().sweep()
        self.assertFalse(self.again().is_temporary("tmp"))

    def test_one_already_gone_is_forgotten(self):
        self.t.mark("tmp")
        self.results["tmp"] = {"error": "That thread is already gone.", "reason": "not_found"}
        self.assertEqual({"deleted": "tmp"}, self.t.end("tmp"))
        self.assertFalse(self.t.is_temporary("tmp"))

    def test_an_idle_one_goes_after_a_day(self):
        self.t.mark("tmp")
        self.now += temporary.IDLE_S - 60
        self.t.touch("tmp")
        self.now += temporary.IDLE_S - 60
        self.t.sweep()
        self.assertEqual([], self.deleted)
        self.now += 120
        self.t.sweep()
        self.assertEqual(["tmp"], self.deleted)
        self.assertFalse(self.t.is_temporary("tmp"))

    def test_a_broken_file_means_none(self):
        os.makedirs(os.path.dirname(self.path))
        with open(self.path, "w") as f:
            f.write("not json")
        self.assertFalse(self.t.is_temporary("tmp"))
        self.assertEqual({"temporary": "tmp"}, self.t.mark("tmp"))

    def test_bounded(self):
        for i in range(temporary.MAX_THREADS):
            self.t.mark(f"s{i}")
        self.assertIn("error", self.t.mark("one-more"))
        # One already marked is marked again.
        self.assertEqual({"temporary": "s0"}, self.t.mark("s0"))


if __name__ == "__main__":
    unittest.main()
