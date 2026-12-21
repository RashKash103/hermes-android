import sys
import types
import unittest

import matrixfix


class Adapter:
    """MatrixAdapter._apply_relation_metadata as Hermes v1.0.8 has it."""

    def _apply_relation_metadata(self, msg_content, *, reply_to=None, metadata=None):
        thread_id = str((metadata or {}).get("thread_id") or "")
        if reply_to:
            msg_content["m.relates_to"] = {"m.in_reply_to": {"event_id": reply_to}}
        if thread_id:
            relates_to = msg_content.get("m.relates_to", {})
            relates_to["rel_type"] = "m.thread"
            relates_to["event_id"] = thread_id
            relates_to["is_falling_back"] = True
            relates_to.setdefault("m.in_reply_to", {"event_id": reply_to or thread_id})
            msg_content["m.relates_to"] = relates_to


class ReplyAnchorTest(unittest.TestCase):
    def setUp(self):
        mod = types.ModuleType("fake_matrix_adapter")
        mod.MatrixAdapter = type("MatrixAdapter", (Adapter,), {})
        sys.modules["fake_matrix_adapter"] = mod
        self.addCleanup(sys.modules.pop, "fake_matrix_adapter")
        self.assertTrue(matrixfix.apply("fake_matrix_adapter"))
        self.assertTrue(matrixfix.apply("fake_matrix_adapter"))  # once only
        self.adapter = mod.MatrixAdapter()

    def relates(self, reply_to, metadata=None):
        content = {"msgtype": "m.text", "body": "hi"}
        self.adapter._apply_relation_metadata(content, reply_to=reply_to, metadata=metadata)
        return content.get("m.relates_to")

    def test_a_matrix_event_is_still_replied_to(self):
        self.assertEqual(self.relates("$abc:example.org"), {"m.in_reply_to": {"event_id": "$abc:example.org"}})

    def test_a_turn_sent_from_the_app_is_a_plain_message(self):
        self.assertIsNone(self.relates("adm_0123abcd"))
        # In a Matrix thread it stays in the thread, falling back to its root.
        self.assertEqual(self.relates("adm_0123abcd", {"thread_id": "$root"})["m.in_reply_to"], {"event_id": "$root"})

    def test_no_matrix_no_change(self):
        self.assertFalse(matrixfix.apply("no_such_module_here"))


if __name__ == "__main__":
    unittest.main()
