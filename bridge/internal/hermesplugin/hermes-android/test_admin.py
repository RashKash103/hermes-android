"""Tests for admin.py's reads, with Hermes' stores faked."""
import contextlib
import hashlib
import importlib.util
import os
import pathlib
import sys
import tempfile
import types
import unittest

HERE = pathlib.Path(__file__).parent


def load():
    spec = importlib.util.spec_from_file_location("hermes_android_admin", HERE / "admin.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class FakeAnalytics:
    def session_usage_totals(self, *, started_after):
        return {"total_input": 47000, "total_output": 26000, "total_cache_read": 2_500_000, "total_reasoning": 3600,
                "total_estimated_cost": 4.55, "total_actual_cost": 0, "total_sessions": 41, "total_api_calls": 151}

    def daily_usage(self, *, started_after):
        return [{"day": "2026-12-19", "input_tokens": 9000, "output_tokens": 100, "cache_read_tokens": 0, "reasoning_tokens": 0,
                 "estimated_cost": 0.05, "actual_cost": 0, "sessions": 1, "api_calls": 2}, {"day": None}]

    def session_usage_by_model(self, *, started_after):
        return [{"model": "claude-opus-5-5", "input_tokens": 40000, "output_tokens": 25000, "estimated_cost": 4.27, "sessions": 40, "api_calls": 151}]

    def auxiliary_usage_by_model_task(self, *, started_after):
        return [{"model": "claude-opus-5-5", "task": "background_review", "input_tokens": 2000, "output_tokens": 400, "estimated_cost": 0.19, "api_calls": 6},
                {"model": "small", "task": "title", "input_tokens": 10, "output_tokens": 5, "estimated_cost": 0.01, "api_calls": 1}]


class AdminTest(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory()
        self.addCleanup(self.home.cleanup)
        self.mods = {}
        consts = types.ModuleType("hermes_constants")
        consts.get_hermes_home = lambda: pathlib.Path(self.home.name)
        assembly = types.ModuleType("persistence_assembly")

        @contextlib.contextmanager
        def reader(_home):
            yield types.SimpleNamespace(usage_analytics=FakeAnalytics())
        assembly.open_persistence_reader = reader
        insights = types.ModuleType("agent.insights")

        class Engine:
            def __init__(self, db, *, persistence=None):
                assert db is None and persistence is not None

            def get_usage_breakdown(self, days):
                return {"tools": [{"tool": "terminal", "count": 92, "percentage": 62.0}],
                        "skills": {"top_skills": [{"skill": "release-tracker", "view_count": 1, "manage_count": 0}]}}
        insights.InsightsEngine = Engine
        agent = types.ModuleType("agent")
        curator = types.ModuleType("agent.curator")
        curator.load_state = lambda: {"last_run_at": "2026-12-17T18:56:00", "run_count": 3, "paused": True}
        curator.is_enabled = lambda: True
        curator.is_paused = lambda: True
        curator.get_interval_hours = lambda: 168
        agent.curator = curator
        for name, mod in {"hermes_constants": consts, "persistence_assembly": assembly, "agent": agent,
                          "agent.insights": insights, "agent.curator": curator}.items():
            self.mods[name] = sys.modules.get(name)
            sys.modules[name] = mod
        self.addCleanup(self.restore)
        self.mod = load()

    def restore(self):
        for name, mod in self.mods.items():
            if mod is None:
                sys.modules.pop(name, None)
            else:
                sys.modules[name] = mod

    def test_usage_folds_auxiliary_calls_into_their_model(self):
        u = self.mod.usage({"days": 30})
        self.assertEqual(u["days"], 30)
        self.assertEqual(u["totals"]["estimated_cost"], 4.55)
        self.assertEqual([d["day"] for d in u["daily"]], ["2026-12-19"])
        opus = u["models"][0]
        self.assertEqual((opus["model"], opus["input_tokens"], opus["api_calls"]), ("claude-opus-5-5", 42000, 157))
        self.assertEqual(u["models"][1]["model"], "small")
        self.assertEqual([t["task"] for t in u["tasks"]], ["background_review", "title"])
        self.assertEqual(u["skills"], [{"skill": "release-tracker", "loads": 1.0, "edits": 0.0}])
        self.assertEqual(u["tools"], [{"tool": "terminal", "calls": 92.0}])

    def test_usage_checks_its_window(self):
        for bad in (0, 366, "30", True, 1.5):
            self.assertIn("error", self.mod.usage({"days": bad}))
        self.assertEqual(self.mod.usage(None)["days"], 30)

    def test_an_unreadable_store_is_an_error_not_a_crash(self):
        sys.modules["persistence_assembly"].open_persistence_reader = lambda _h: 1 / 0
        self.assertEqual(self.mod.usage({}), {"error": "Hermes' session store can't be read right now"})

    def test_memory_status_gives_sizes_and_the_curator_not_text(self):
        os.makedirs(os.path.join(self.home.name, "memories"))
        with open(os.path.join(self.home.name, "memories", "MEMORY.md"), "w") as f:
            f.write("x" * 2048)
        s = self.mod.memory_status({})
        self.assertEqual(s["files"], {"memory": 2048, "user": 0})
        self.assertEqual(s["curator"], {"enabled": True, "paused": True, "interval_hours": 168,
                                        "last_run_at": "2026-12-17T18:56:00", "run_count": 3})
        self.assertNotIn("xxxx", str(s))

    def test_learning_keeps_the_graph_but_not_memory_text(self):
        graph = types.ModuleType("agent.learning_graph")
        graph.build_learning_graph = lambda: {
            "nodes": [{"id": "release-tracker", "label": "release-tracker", "kind": "skill", "category": "productivity", "useCount": 14,
                       "state": "active", "createdBy": "agent", "pinned": False, "timestamp": 1.0},
                      {"id": "memory:profile:0:abcd", "label": "Prefers short answers", "kind": "memory", "memorySource": "user", "category": "memory"}],
            "edges": [{"source": "release-tracker", "target": "memory:profile:0:abcd"}, {"source": "release-tracker", "target": "gone"}],
            "clusters": [{"category": "productivity", "count": 1}],
            "memory": [{"title": "Prefers short answers", "body": "SECRET TEXT"}],
            "stats": {"learned_skills": 1, "note": "x"}}
        sys.modules["agent.learning_graph"] = graph
        self.addCleanup(lambda: sys.modules.pop("agent.learning_graph", None))
        g = self.mod.learning({})
        self.assertEqual([n["id"] for n in g["nodes"]], ["release-tracker", "memory:profile:0:abcd"])
        self.assertEqual((g["nodes"][0]["use_count"], g["nodes"][1]["source"]), (14, "user"))
        self.assertEqual(g["edges"], [{"source": "release-tracker", "target": "memory:profile:0:abcd"}])
        self.assertEqual(g["stats"], {"learned_skills": 1})
        self.assertNotIn("SECRET TEXT", str(g))

    def test_approval_rules_are_hermes_own_reading(self):
        policy = types.ModuleType("approval.tool_policy")

        class Unavailable(Exception):
            pass
        policy.ToolPolicyUnavailable = Unavailable
        Rule = types.SimpleNamespace
        policy._policy_rules = lambda: [Rule(key="mcp_gmail_*", verb="ask"), Rule(key="send_message(target=telegram:*)", verb="deny"),
                                        Rule(key="read_file", verb="allow")]
        context = types.ModuleType("approval.context")
        context._get_approval_mode = lambda: "smart"
        approval = types.ModuleType("approval")
        approval.tool_policy, approval.context = policy, context
        for name, mod in {"approval": approval, "approval.tool_policy": policy, "approval.context": context}.items():
            self.mods[name] = sys.modules.get(name)
            sys.modules[name] = mod
        self.assertEqual(self.mod.approval_rules({}), {"mode": "smart", "rules": [
            {"rule": "send_message(target=telegram:*)", "verb": "deny"}, {"rule": "mcp_gmail_*", "verb": "ask"}, {"rule": "read_file", "verb": "allow"}]})

        # A policy Hermes can't establish blocks every tool: the phone says why.
        def broken():
            raise Unavailable("approvals.tools['x'] = 'maybe' is not one of allow/ask/deny")
        policy._policy_rules = broken
        r = self.mod.approval_rules({})
        self.assertEqual((r["rules"], r["error"]), ([], "approvals.tools['x'] = 'maybe' is not one of allow/ask/deny"))

    def test_soul_reads_soul_md(self):
        empty = hashlib.sha256(b"").hexdigest()
        self.assertEqual(self.mod.soul({}), {"soul": "", "truncated": False, "sha256": empty})
        with open(os.path.join(self.home.name, "SOUL.md"), "w") as f:
            f.write("Be direct.")
        self.assertEqual(self.mod.soul({}), {"soul": "Be direct.", "truncated": False, "sha256": hashlib.sha256(b"Be direct.").hexdigest()})

    def test_soul_write_saves_over_only_the_soul_it_was_given(self):
        path = pathlib.Path(self.home.name) / "SOUL.md"
        path.write_text("Be direct.")
        path.chmod(0o640)
        base = self.mod.soul({})["sha256"]
        saved = self.mod.soul_write({"text": "Be brief.", "base": base})
        self.assertEqual(saved, {"ok": True, "sha256": hashlib.sha256(b"Be brief.").hexdigest()})
        self.assertEqual(path.read_text(), "Be brief.")
        self.assertEqual(path.stat().st_mode & 0o777, 0o640)
        # The old base no longer names the soul: an edit made elsewhere isn't overwritten.
        self.assertEqual(self.mod.soul_write({"text": "Ramble.", "base": base}), {"error": "The soul changed since you opened it", "stale": True})
        self.assertEqual(path.read_text(), "Be brief.")
        self.assertIn("error", self.mod.soul_write({"text": "x" * (self.mod.MAX_SOUL + 1), "base": saved["sha256"]}))
        self.assertIn("error", self.mod.soul_write({"text": "x"}))
        self.assertEqual(sorted(os.listdir(self.home.name)), ["SOUL.md"])

    def test_soul_write_makes_a_soul_where_there_was_none(self):
        self.assertTrue(self.mod.soul_write({"text": "Be kind.", "base": hashlib.sha256(b"").hexdigest()})["ok"])
        self.assertEqual((pathlib.Path(self.home.name) / "SOUL.md").read_text(), "Be kind.")

    def test_memory_change_edits_or_forgets_memory_entries_only(self):
        calls = []
        mutations = types.ModuleType("agent.learning_mutations")
        mutations.edit_node = lambda node, content: calls.append(("edit", node, content)) or {"ok": True, "message": "updated memory in MEMORY.md"}
        mutations.delete_node = lambda node: calls.append(("delete", node)) or {"ok": False, "message": "memory node id is stale — refresh the graph"}
        self.mods["agent.learning_mutations"] = sys.modules.get("agent.learning_mutations")
        sys.modules["agent.learning_mutations"] = mutations
        sys.modules["agent"].learning_mutations = mutations
        self.assertEqual(self.mod.memory_change({"id": "memory:memory:0:ab12", "content": "Flies out of OPO"}),
                         {"ok": True, "message": "updated memory in MEMORY.md"})
        self.assertEqual(self.mod.memory_change({"id": "memory:profile:2:cd34"}),
                         {"error": "memory node id is stale — refresh the graph", "stale": True})
        # A skill isn't changed here, however it's asked.
        self.assertIn("error", self.mod.memory_change({"id": "release-tracker", "content": "x"}))
        self.assertIn("error", self.mod.memory_change({"id": "memory:memory:0:ab12", "content": 7}))
        self.assertEqual(calls, [("edit", "memory:memory:0:ab12", "Flies out of OPO"), ("delete", "memory:profile:2:cd34")])

    def test_curator_pause_saves_and_reads_back(self):
        state = {"paused": False}
        curator = sys.modules["agent.curator"]
        curator.set_paused = lambda p: state.update(paused=p)
        curator.is_paused = lambda: state["paused"]
        self.assertEqual(self.mod.curator_pause({"paused": True}), {"ok": True, "paused": True})
        self.assertEqual(self.mod.curator_pause({"paused": False}), {"ok": True, "paused": False})
        self.assertIn("error", self.mod.curator_pause({"paused": "yes"}))
        # A write Hermes only logged as failed is reported, not taken as done.
        curator.set_paused = lambda p: None
        self.assertEqual(self.mod.curator_pause({"paused": True}), {"error": "Hermes didn't save the curator's state"})


if __name__ == "__main__":
    unittest.main()
