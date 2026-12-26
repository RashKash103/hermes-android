"""Tests for the hermes-android plugin, without Hermes.

    python3 -m unittest discover -s bridge/internal/hermesplugin/hermes-android -t bridge/internal/hermesplugin/hermes-android
"""
import importlib.util
import json
import os
import pathlib
import sys
import tempfile
import time
import types
import unittest
from unittest import mock

HERE = pathlib.Path(__file__).parent


def load():
    spec = importlib.util.spec_from_file_location("hermes_android_plugin", HERE / "__init__.py")
    mod = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = mod  # so it finds its own modules, as under Hermes
    spec.loader.exec_module(mod)
    return mod


class FakeCtx:
    def __init__(self):
        self.hooks, self.rpcs = {}, {}

    def register_hook(self, name, fn):
        self.hooks[name] = fn

    def register_rpc(self, name, fn):
        self.rpcs[name] = fn

    def register_tool(self, name, toolset, schema, handler, **kw):
        self.tools = getattr(self, "tools", {})
        self.tools[name] = (toolset, schema, handler, kw)

    def register_system_prompt_section(self, id, content, **kw):
        self.sections = {**getattr(self, "sections", {}), id: (content, kw)}


class PluginTest(unittest.TestCase):
    def setUp(self):
        # Never the real ~/.hermes: the tool stores artifacts under HERMES_HOME.
        home = tempfile.TemporaryDirectory()
        self.addCleanup(home.cleanup)
        old = os.environ.get("HERMES_HOME")
        os.environ["HERMES_HOME"] = home.name
        self.addCleanup(lambda: os.environ.__setitem__("HERMES_HOME", old) if old is not None else os.environ.pop("HERMES_HOME", None))
        self.sent = []
        events = types.ModuleType("hermes_cli.plugin_events")
        events.broadcast_plugin_event = lambda pid, ev, payload: self.sent.append((pid, ev, payload))
        sys.modules["hermes_cli"] = types.ModuleType("hermes_cli")
        sys.modules["hermes_cli.plugin_events"] = events
        self.mod = load()
        self.ctx = FakeCtx()
        self.mod.register(self.ctx)

    def test_only_the_apps_threads_are_told_to_use_show_artifact(self):
        section, kw = self.ctx.sections["hermes-android"]
        text = section({"client": "hermes-android", "platform": "desktop"})
        for word in ("show_artifact", "desktop_preview", "tool_describe", "refresh", "ask which", os.path.join(os.environ["HERMES_HOME"], "scripts")):
            self.assertIn(word, text)
        # Hermes drops a section over its limit, with only a warning in its log.
        self.assertLessEqual(len(text), kw["max_chars"])
        for info in ({}, {"client": ""}, {"client": "hermes-desktop", "platform": "desktop"}):
            self.assertEqual(section(info), "")

    def test_the_tool_listing_names_dashboards(self):
        # Hermes lists a deferred tool by its first sentence, clipped at 60 characters.
        first = self.mod.SHOW_ARTIFACT_SCHEMA["description"].split(". ")[0] + "."
        self.assertLessEqual(len(first), 60)
        self.assertIn("live dashboard", first)

    def tearDown(self):
        sys.modules.pop("hermes_cli.plugin_events", None)
        sys.modules.pop("hermes_cli", None)

    def test_registers_hooks_and_rpc(self):
        self.assertEqual(set(self.ctx.hooks), {"on_session_prompt", "on_session_prompt_settled", "on_session_end", "pre_tool_call"})
        self.assertEqual(set(self.ctx.rpcs), {"prompts", "transcribe", "artifact", "refresh_artifact", "image", "cron_runs", "cron_run_of", "cron_jobs", "memory_verdict", "artifacts", "archive_artifact", "delete_artifact", "archived_sessions", "thread_flags", "archive_session", "delete_session", "progress", "about", "usage", "search_messages", "kanban", "make_image", "pictures", "picture", "delete_picture", "memory_status", "learning", "soul", "soul_write", "memory_change", "curator_pause", "install", "catalog", "catalog_readme", "preview_file", "input_image", "plugin_keys", "set_plugin_keys", "hermes_keys", "set_hermes_keys", "voice_settings", "set_voice_settings", "voice_status", "voice_session", "voice_release", "speak", "voice_sample", "pull_request", "phone_ask", "phone_answer", "set_temporary", "end_temporary", "approval_rules", "endpoints", "set_endpoint", "remove_endpoint", "endpoint_prices"})
        toolset, schema, _, kw = self.ctx.tools["show_artifact"]
        self.assertEqual(schema["name"], "show_artifact")
        # Only on the surface that can show it, never on messaging platforms.
        self.assertEqual(tuple(kw["default_platforms"]), ("cli",))
        self.assertEqual(set(self.ctx.tools), {"show_artifact", "show_progress", "phone_location", "phone_set_alarm", "phone_calendar_events", "phone_add_calendar_event", "phone_photo", "phone_tasker_tasks", "phone_tasker_run"})

    def test_a_temporary_thread_saves_nothing_and_goes_when_left(self):
        hook = self.ctx.hooks["pre_tool_call"]
        self.assertIsNone(hook(tool_name="memory", session_id="t1", args={}))
        self.assertEqual({"temporary": "t1"}, self.ctx.rpcs["set_temporary"]({"session_id": "t1"}))
        self.assertEqual("block", hook(tool_name="memory", session_id="t1", args={})["action"])
        self.assertIn("error", self.ctx.rpcs["set_temporary"]({"session_id": "a/b"}))
        # Never a thread that isn't temporary, whatever the app asks.
        self.assertEqual("not_temporary", self.ctx.rpcs["end_temporary"]({"session_id": "kept"})["reason"])
        self.mod._delete_thread = lambda sid, archived_only: {"deleted": sid} if not archived_only else {}
        self.assertEqual({"deleted": "t1"}, self.ctx.rpcs["end_temporary"]({"session_id": "t1"}))
        self.assertIsNone(hook(tool_name="memory", session_id="t1", args={}))

    def test_about_says_which_hermes_runs(self):
        info = types.ModuleType("hermes_cli.version_info")

        class Info:
            display_version, commit = "1.0.8", "a6a705983d77e1f"
        info.get_version_info = lambda: Info()
        sys.modules["hermes_cli.version_info"] = info
        self.addCleanup(lambda: sys.modules.pop("hermes_cli.version_info", None))
        self.assertEqual(self.ctx.rpcs["about"]({}), {"hermes": "1.0.8", "commit": "a6a705983d77"})
        info.get_version_info = lambda: 1 / 0
        self.assertEqual(self.ctx.rpcs["about"](None), {"hermes": "unknown", "commit": None})

    def test_the_oldest_are_dropped_but_never_a_skills_own(self):
        folder = os.path.join(os.environ["HERMES_HOME"], "hermes-android", "artifacts")
        os.makedirs(folder)
        with open(os.path.join(folder, "kept.json"), "w") as f:
            json.dump({"id": "kept", "title": "Kept", "kind": "markdown", "content": "x", "owner": "a-skill"}, f)
        os.utime(os.path.join(folder, "kept.json"), (1, 1))
        self.mod.MAX_STORED_ARTIFACTS = 2
        for n in range(3):
            self.mod.show_artifact({"id": f"a{n}", "title": "A", "kind": "markdown", "content": "y"})
            os.utime(os.path.join(folder, f"a{n}.json"), (10 + n, 10 + n))
        # It counts toward the limit, but only the agent's oldest go.
        self.assertEqual(sorted(os.listdir(folder)), ["a2.json", "kept.json"])

    def test_a_script_kept_artifact_shows_by_id_and_stays_its_own(self):
        # As a skill's script publishes it (docs/deploy.md): no ref, no version needed.
        folder = os.path.join(os.environ["HERMES_HOME"], "hermes-android", "artifacts")
        os.makedirs(folder)
        board = {"title": "Releases", "sections": [{"type": "text", "markdown": "hi"}]}
        with open(os.path.join(folder, "releases.json"), "w") as f:
            json.dump({"id": "releases", "title": "Releases", "kind": "dashboard", "content": json.dumps(board),
                       "owner": "release-tracker", "version": 5}, f)
        out = json.loads(self.mod.show_artifact({"id": "releases"}))
        self.assertEqual(out["artifact"], {"id": "releases", "title": "Releases", "kind": "dashboard", "version": 5})
        # The app reads it by the pin's ref too.
        stored = self.mod.get_artifact({"ref": self.mod.artifact_ref("releases")})
        self.assertEqual((stored["id"], stored["ref"]), ("releases", self.mod.artifact_ref("releases")))
        # The model can't overwrite what a script keeps.
        out = json.loads(self.mod.show_artifact({"id": "releases", "title": "Releases", "kind": "markdown", "content": "# mine"}))
        self.assertIn("release-tracker keeps", out["error"])
        self.assertEqual(self.mod.get_artifact({"id": "releases"})["version"], 5)
        # Nothing kept under that id: say so.
        self.assertIn("error", json.loads(self.mod.show_artifact({"id": "nothing"})))

    def test_prompt_lifecycle_carries_ids_only(self):
        self.ctx.hooks["on_session_prompt"](session_id="s1", kind="approval", prompt_id="p1", execution_generation=4,
                                            params={"command": "rm -rf /secret-path", "description": "danger"})
        self.assertEqual(self.ctx.rpcs["prompts"]({})["prompts"][0]["prompt_id"], "p1")
        self.ctx.hooks["on_session_prompt_settled"](session_id="s1", kind="approval", prompt_id="p1", reason="answered")
        self.assertEqual(self.ctx.rpcs["prompts"]({}), {"prompts": []})
        self.assertEqual([e for _, e, _ in self.sent], ["prompt.opened", "prompt.settled"])
        self.assertTrue(all(pid == "hermes-android" for pid, _, _ in self.sent))
        wire = json.dumps([p for _, _, p in self.sent])
        self.assertNotIn("secret-path", wire)
        self.assertNotIn("danger", wire)
        opened = self.sent[0][2]
        self.assertEqual(set(opened), {"session_id", "prompt_id", "kind", "execution_generation", "opened_at"})

    def test_turn_end(self):
        hook = self.ctx.hooks["on_session_end"]
        hook(session_id="s1", turn_id="t1", completed=True, failed=False, interrupted=False, platform="local", model="m")
        hook(session_id="s1", turn_id="t2", completed=False, failed=True, interrupted=False)
        hook(session_id="s1", turn_id="t3", completed=False, failed=False, interrupted=True)  # stopped: quiet
        self.assertEqual([(e, p["outcome"]) for _, e, p in self.sent], [("turn.ended", "done"), ("turn.ended", "error")])

    def test_a_silent_scheduled_run_says_so(self):
        replies = {"quiet": "[SILENT]", "news": "Two releases moved."}

        class Reader:
            class sessions:
                @staticmethod
                def picker_session_facts(roots, segments, reply_ids):
                    return types.SimpleNamespace(last_replies={i: replies.get(i) for i in reply_ids})

        class Open:
            def __init__(self, home):
                pass

            def __enter__(self):
                return Reader

            def __exit__(self, *exc):
                return False

        modules = {
            "gateway": types.ModuleType("gateway"),
            "gateway.response_filters": types.SimpleNamespace(
                is_intentional_silence_response=lambda r: r.strip() == "[SILENT]"),
            "hermes_constants": types.SimpleNamespace(get_hermes_home=lambda: "/home/h"),
            "persistence_assembly": types.SimpleNamespace(open_persistence_reader=Open),
        }
        for name, m in modules.items():
            sys.modules[name] = m
            self.addCleanup(sys.modules.pop, name, None)
        hook = self.ctx.hooks["on_session_end"]
        hook(session_id="quiet", turn_id="t1", completed=True, failed=False, interrupted=False, platform="cron")
        hook(session_id="news", turn_id="t2", completed=True, failed=False, interrupted=False, platform="cron")
        # A person's own thread is never judged silent.
        hook(session_id="quiet", turn_id="t3", completed=True, failed=False, interrupted=False, platform="tui")
        self.assertEqual([p["outcome"] for _, _, p in self.sent], ["silent", "done", "done"])

    def test_a_failed_silence_check_still_notifies(self):
        hook = self.ctx.hooks["on_session_end"]
        hook(session_id="s1", turn_id="t1", completed=True, failed=False, interrupted=False, platform="cron")
        self.assertEqual([p["outcome"] for _, _, p in self.sent], ["done"])

    def test_progress_tool_tells_the_app_by_ref_only(self):
        _, schema, handler, kw = self.ctx.tools["show_progress"]
        self.assertEqual(schema["name"], "show_progress")
        self.assertEqual(kw["default_platforms"], ("cli",))
        answer = json.loads(handler({"title": "Refactor the secret-auth module", "steps": ["Read", "Change", "Test"], "current": 1},
                                    session_id="s1"))
        self.assertEqual(answer["progress_id"], "refactor-the-secret-auth-module")
        (pid, event, payload), = self.sent
        self.assertEqual((pid, event), ("hermes-android", "progress.updated"))
        self.assertEqual(set(payload), {"ref", "session_id", "status"})
        self.assertNotIn("secret", json.dumps(payload))
        listed = self.ctx.rpcs["progress"]({"session_id": "s1"})["trackers"]
        self.assertEqual([s["state"] for s in listed[0]["steps"]], ["done", "active", "pending"])
        self.assertEqual(self.ctx.rpcs["progress"]({"ref": payload["ref"]})["trackers"][0]["title"], "Refactor the secret-auth module")

        # A refused call says why and tells no one.
        self.assertIn("error", json.loads(handler({"progress_id": "nope"}, session_id="s1")))
        self.assertEqual(len(self.sent), 1)

    def test_bad_input_is_ignored(self):
        self.ctx.hooks["on_session_prompt"](session_id=None, kind="approval", prompt_id="p1")
        self.ctx.hooks["on_session_prompt"](session_id="s", kind="approval", prompt_id="x" * 300)
        self.ctx.hooks["on_session_end"](session_id=7)
        self.assertEqual(self.sent, [])

    def test_a_failing_broadcast_never_raises(self):
        sys.modules["hermes_cli.plugin_events"].broadcast_plugin_event = lambda *a: 1 / 0
        self.ctx.hooks["on_session_prompt"](session_id="s", kind="clarify", prompt_id="p")
        self.assertEqual(len(self.ctx.rpcs["prompts"]({})["prompts"]), 1)

    def test_table_is_bounded(self):
        for i in range(self.mod.MAX_OPEN + 10):
            self.ctx.hooks["on_session_prompt"](session_id="s", kind="clarify", prompt_id=f"p{i}")
        self.assertEqual(len(self.ctx.rpcs["prompts"]({})["prompts"]), self.mod.MAX_OPEN)


if __name__ == "__main__":
    unittest.main()


class TranscribeTest(unittest.TestCase):
    def setUp(self):
        self.calls = []
        transcriber = types.ModuleType("speech.transcription.transcriber")

        def transcribe_audio(path, model=None, source=None, **_):
            with open(path, "rb") as f:
                self.calls.append((path, f.read(), source))
            return {"success": True, "transcript": "  book the 9:40 to Lisbon  "}

        transcriber.transcribe_audio = transcribe_audio
        for name in ("speech", "speech.transcription"):
            sys.modules[name] = types.ModuleType(name)
        sys.modules["speech.transcription.transcriber"] = transcriber
        self.mod = load()

    def tearDown(self):
        for name in ("speech.transcription.transcriber", "speech.transcription", "speech"):
            sys.modules.pop(name, None)

    def test_bytes_in_text_out_and_the_file_is_gone(self):
        import base64
        import os
        out = self.mod.transcribe({"audio_base64": base64.b64encode(b"AAC!").decode(), "ext": "m4a"})
        self.assertEqual(out, {"text": "book the 9:40 to Lisbon"})
        path, data, source = self.calls[0]
        self.assertEqual((data, source), (b"AAC!", "hermes-android"))
        self.assertTrue(path.endswith(".m4a"))
        self.assertFalse(os.path.exists(path))

    def test_refuses_what_is_not_audio(self):
        import base64
        good = base64.b64encode(b"x").decode()
        for params in ({"audio_base64": good, "ext": "sh"}, {"audio_base64": good, "ext": "../m4a"},
                       {"audio_base64": "not base64!", "ext": "m4a"}, {"audio_base64": "", "ext": "m4a"},
                       {"path": "/etc/passwd", "ext": "m4a"}, None):
            self.assertIn("error", self.mod.transcribe(params), params)
        self.assertEqual(self.calls, [])

    def test_a_failed_transcription_says_why(self):
        import base64
        sys.modules["speech.transcription.transcriber"].transcribe_audio = lambda *a, **k: {"success": False, "error": "no STT provider"}
        out = self.mod.transcribe({"audio_base64": base64.b64encode(b"x").decode(), "ext": "ogg"})
        self.assertEqual(out, {"error": "no STT provider"})


class ShowArtifactTest(unittest.TestCase):
    def test_a_dashboard_must_have_sections_of_a_known_type(self):
        board = {"title": "CI", "sections": [{"type": "stats", "items": [{"label": "Runs", "value": "4"}]}]}
        ok = json.loads(self.mod.show_artifact({"title": "CI", "kind": "dashboard", "content": json.dumps(board)}))
        self.assertEqual(ok["kind"], "dashboard")
        for content, why in [("not json", "JSON"), ("[1]", "object"), ('{"sections": []}', "sections"),
                             ('{"sections": [{"type": "sparkle"}]}', "known type")]:
            out = json.loads(self.mod.show_artifact({"title": "CI", "kind": "dashboard", "content": content}))
            self.assertIn(why, out["error"])

    def setUp(self):
        import tempfile
        home = tempfile.TemporaryDirectory()
        self.addCleanup(home.cleanup)
        old = os.environ.get("HERMES_HOME")
        os.environ["HERMES_HOME"] = home.name
        self.addCleanup(lambda: os.environ.__setitem__("HERMES_HOME", old) if old is not None else os.environ.pop("HERMES_HOME", None))
        self.home = home.name
        self.mod = load()

    def call(self, **args):
        return json.loads(self.mod.show_artifact(args))

    def test_keeps_the_newest_version_for_the_app_to_read(self):
        self.call(title="Pulse", kind="markdown", content="# v1")
        out = self.call(title="Pulse", kind="markdown", content="# v2")
        self.assertEqual(out["version"], 2)
        by_id = self.mod.get_artifact({"id": "pulse"})
        self.assertEqual((by_id["content"], by_id["version"]), ("# v2", 2))
        # The app pins by a hash of "tool:<id>" (PinRepository.refOf); the same one finds it.
        import hashlib
        ref = hashlib.sha256(b"tool:pulse").hexdigest()[:16]
        self.assertEqual(self.mod.get_artifact({"ref": ref})["title"], "Pulse")
        self.assertTrue(os.path.exists(os.path.join(self.home, "hermes-android", "artifacts", "pulse.json")))

    def test_lists_what_it_keeps_newest_first_without_content(self):
        self.call(title="Plan", kind="markdown", content="# Plan", id="plan")
        time.sleep(0.01)
        self.call(title="Pulse", kind="markdown", content="# v1", id="pulse")
        listed = self.mod.list_artifacts()["artifacts"]
        self.assertEqual([a["id"] for a in listed], ["pulse", "plan"])
        self.assertNotIn("content", listed[0])
        self.assertEqual(listed[0]["ref"], self.mod.artifact_ref("pulse"))
        # Something else in the folder is skipped, not listed or fatal.
        with open(os.path.join(self.home, "hermes-android", "artifacts", "junk.json"), "w") as f:
            f.write("not json")
        self.assertEqual(len(self.mod.list_artifacts()["artifacts"]), 2)

    def test_archives_and_deletes(self):
        self.call(title="Plan", kind="markdown", content="# Plan", id="plan")
        self.call(title="Pulse", kind="markdown", content="# v1", id="pulse")
        archived = lambda: {a["id"] for a in self.mod.list_artifacts()["artifacts"] if a.get("archived")}
        self.assertEqual(self.mod.archive_artifact({"id": "plan", "archived": True}), {"ok": True})
        self.assertEqual(archived(), {"plan"})
        # A skill's script rewriting its own record leaves it archived; Hermes revising it brings it back.
        path = os.path.join(self.home, "hermes-android", "artifacts", "plan.json")
        with open(path, encoding="utf-8") as f:
            record = json.load(f)
        with open(path, "w", encoding="utf-8") as f:
            json.dump({**record, "version": 9}, f)
        self.assertEqual(archived(), {"plan"})
        self.call(title="Plan", kind="markdown", content="# Plan 2", id="plan")
        self.assertEqual(archived(), set())
        self.mod.archive_artifact({"id": "pulse", "archived": True})
        self.mod.archive_artifact({"id": "pulse", "archived": False})
        self.assertEqual(archived(), set())
        self.mod.archive_artifact({"id": "pulse", "archived": True})
        self.assertEqual(self.mod.delete_artifact({"id": "pulse"}), {"ok": True})
        self.assertEqual(self.mod.delete_artifact({"id": "pulse"}), {"ok": True})
        self.assertEqual([a["id"] for a in self.mod.list_artifacts()["artifacts"]], ["plan"])
        self.assertEqual(self.mod.archive_artifact({"id": "pulse", "archived": True})["reason"], "not_found")
        for bad in (None, {}, {"id": "../plan"}, {"id": "plan\n"}, {"id": 3}):
            self.assertIn("error", self.mod.delete_artifact(bad))
            self.assertIn("error", self.mod.archive_artifact({**(bad or {}), "archived": True}))
        self.assertIn("error", self.mod.archive_artifact({"id": "plan"}))
        self.assertTrue(os.path.exists(path))

    def test_reading_takes_only_an_id_or_a_ref(self):
        self.assertEqual(self.mod.get_artifact({"id": "../../etc/passwd"}), {"error": "pass an id or a ref"})
        self.assertEqual(self.mod.get_artifact({"ref": "zz"}), {"error": "pass an id or a ref"})
        self.assertEqual(self.mod.get_artifact({"id": "missing"}), {"error": "not_found"})

    def test_names_a_new_artifact(self):
        out = self.call(title="Garden plan", kind="markdown", content="# Plan")
        self.assertEqual(out["artifact_id"], "garden-plan")
        self.assertEqual(self.call(title="  Q3: Sales & Costs!  ", kind="csv", content="a,b")["artifact_id"], "q3-sales-costs")
        self.assertEqual(self.call(title="!!!", kind="csv", content="a,b")["artifact_id"], "artifact")
        self.assertEqual((out["title"], out["kind"]), ("Garden plan", "markdown"))

    def test_keeps_the_id_of_a_revision_but_only_safe_characters(self):
        self.assertEqual(self.call(title="t", kind="svg", content="<svg/>", id="plan-1")["artifact_id"], "plan-1")
        self.assertEqual(self.call(title="t", kind="svg", content="<svg/>", id="../x y")["artifact_id"], "xy")

    def test_refuses_bad_input(self):
        self.assertIn("error", self.call(title="t", kind="pdf", content="x"))
        self.assertIn("error", self.call(title=" ", kind="html", content="x"))
        self.assertIn("error", self.call(title="t", kind="html", content=""))
        self.assertIn("error", self.call(title="t", kind="vega-lite", content="not json"))
        self.assertIn("error", self.call(title="t", kind="html", content="x" * (self.mod.MAX_ARTIFACT_CHARS + 1)))
        self.assertIn("error", json.loads(self.mod.show_artifact(None)))

    def test_remembers_the_thread_it_was_shown_in(self):
        self.mod.show_artifact({"title": "Plan", "kind": "markdown", "content": "# P"}, session_id="20261224_abc")
        self.assertEqual(self.mod.get_artifact({"id": "plan"})["thread"], "20261224_abc")
        # A revision with no thread keeps the one it had; showing it in another thread moves it there.
        self.call(title="Plan", kind="markdown", content="# P2")
        self.assertEqual(self.mod.get_artifact({"id": "plan"})["thread"], "20261224_abc")
        self.mod.show_artifact({"id": "plan"}, session_id="later")
        self.assertEqual(self.mod.get_artifact({"id": "plan"})["thread"], "later")
        self.mod.show_artifact({"title": "Odd", "kind": "markdown", "content": "# O"}, session_id="../bad id")
        self.assertNotIn("thread", self.mod.get_artifact({"id": "odd"}))
        # Deleted, its thread goes too, the next time one is noted.
        self.mod.delete_artifact({"id": "plan"})
        self.mod.show_artifact({"id": "odd"}, session_id="s2")
        self.assertNotIn("plan", self.mod._artifact_threads())

    def test_a_deleted_thread_isnt_sent(self):
        self.mod.show_artifact({"title": "Plan", "kind": "markdown", "content": "# P"}, session_id="gone")

        class Reader:
            class lineage:
                tip = staticmethod(lambda sid: sid)

            class sessions:
                summary = staticmethod(lambda sid, compact_rows=False: None if sid == "gone" else object())

        class Open:
            def __init__(self, home):
                pass

            def __enter__(self):
                return Reader

            def __exit__(self, *exc):
                return False

        with mock.patch.dict(sys.modules, {"hermes_constants": types.SimpleNamespace(get_hermes_home=lambda: "/h"),
                                           "persistence_assembly": types.SimpleNamespace(open_persistence_reader=Open)}):
            self.assertNotIn("thread", self.mod.get_artifact({"id": "plan"}))

    def test_a_script_rewriting_its_record_keeps_the_thread(self):
        folder = os.path.join(os.environ["HERMES_HOME"], "hermes-android", "artifacts")
        os.makedirs(folder)
        path = os.path.join(folder, "releases.json")
        record = {"id": "releases", "title": "Releases", "kind": "dashboard", "content": "{}", "owner": "release-tracker"}
        with open(path, "w") as f:
            json.dump(record, f)
        self.mod.show_artifact({"id": "releases"}, session_id="s1")
        with open(path, "w") as f:
            json.dump({**record, "version": 2}, f)
        self.assertEqual(self.mod.get_artifact({"id": "releases"})["thread"], "s1")

    def test_says_nothing_but_the_id_back(self):
        out = self.call(title="t", kind="html", content="<p>secret plans</p>")
        self.assertNotIn("secret plans", json.dumps(out))


class CronJobsTest(unittest.TestCase):
    """cron_jobs reads Hermes' jobs file through cron.jobs; here a fake one stands in."""

    def setUp(self):
        self.mod = load()
        self.jobs = [
            {"id": "daily", "prompt": "x" * 300, "schedule": {"kind": "cron", "expr": "0 8 * * *"}, "repeat": {"times": None}},
            {"id": "soon", "prompt": "Remind me", "schedule": {"kind": "once", "run_at": "2026-12-22T09:00:00"}},
            {"id": "twice", "prompt": "Check", "schedule": {"kind": "interval", "minutes": 60}, "repeat": {"times": 1, "completed": 0}},
            {"name": "no id"},
        ]
        cron = types.ModuleType("cron")
        jobs = types.ModuleType("cron.jobs")
        jobs.load_jobs = lambda: self.jobs
        patcher = mock.patch.dict(sys.modules, {"cron": cron, "cron.jobs": jobs})
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_whole_instructions_and_one_offs(self):
        out = self.mod.cron_jobs()["jobs"]
        self.assertEqual(set(out), {"daily", "soon", "twice"})
        self.assertEqual(out["daily"], {"prompt": "x" * 300, "once": False})
        self.assertTrue(out["soon"]["once"])
        self.assertTrue(out["twice"]["once"])

    def test_a_broken_store_is_an_error(self):
        def broken():
            raise OSError("no file")
        sys.modules["cron.jobs"].load_jobs = broken
        self.assertIn("error", self.mod.cron_jobs())


class CronRunsTest(unittest.TestCase):
    """cron_runs reads Hermes' store through its own reader; here a fake one stands in."""

    def setUp(self):
        self.mod = load()
        self.asked = []
        test = self

        class Window:
            def __init__(self, limit, offset=0):
                self.limit, self.offset = limit, offset

        class Reader:
            class sessions:
                @staticmethod
                def list_cron_job_runs(job_id, window):
                    test.asked.append((job_id, window.limit, window.offset))
                    rows = [types.SimpleNamespace(
                        entry=types.SimpleNamespace(session=types.SimpleNamespace(
                            session_id=f"local-{i}", started_at=1000.0 - i, ended_at=None if i == 0 else 1001.0 - i)),
                        cron_execution_id=f"x{i}") for i in range(3)]
                    return tuple(rows[window.offset:window.offset + window.limit])

                @staticmethod
                def cron_run_identity(session_id):
                    test.asked.append(session_id)
                    if session_id == "cron_a1b2_20261223":
                        return types.SimpleNamespace(cron_job_id="a1b2", cron_execution_id="x9")
                    return None

        class Open:
            def __init__(self, home):
                test.home = home

            def __enter__(self):
                if getattr(test, "broken", False):
                    raise OSError("state.db is locked")
                return Reader

            def __exit__(self, *exc):
                return False

        modules = {
            "hermes_constants": types.SimpleNamespace(get_hermes_home=lambda: "/home/h"),
            "persistence": types.ModuleType("persistence"),
            "persistence.conversation": types.ModuleType("persistence.conversation"),
            "persistence.conversation.sessions": types.SimpleNamespace(SessionWindow=Window),
            "persistence_assembly": types.SimpleNamespace(open_persistence_reader=Open),
        }
        for name, m in modules.items():
            sys.modules[name] = m
            self.addCleanup(sys.modules.pop, name, None)

    def test_lists_a_jobs_runs_newest_first_by_id(self):
        out = self.mod.cron_runs({"job_id": "a1b2c3d4e5f6", "limit": 2})
        self.assertEqual(out["runs"], [
            {"session_id": "local-0", "started_at": 1000.0, "ended_at": None, "execution_id": "x0"},
            {"session_id": "local-1", "started_at": 999.0, "ended_at": 1000.0, "execution_id": "x1"},
        ])
        self.assertTrue(out["more"])
        # One extra row, to tell whether there are more.
        self.assertEqual(self.asked, [("a1b2c3d4e5f6", 3, 0)])
        self.assertEqual(self.home, "/home/h")
        out = self.mod.cron_runs({"job_id": "a1b2c3d4e5f6", "offset": 2})
        self.assertEqual([r["session_id"] for r in out["runs"]], ["local-2"])
        self.assertFalse(out["more"])

    def test_names_the_job_a_session_is_a_run_of(self):
        self.assertEqual(self.mod.cron_run_of({"session_id": "cron_a1b2_20261223"}), {"job_id": "a1b2", "execution_id": "x9"})
        self.assertEqual(self.mod.cron_run_of({"session_id": "20261223_120000_ab12"}), {"job_id": None, "execution_id": None})
        for params in (None, {}, {"session_id": "../x"}, {"session_id": 5}, {"session_id": "a", "job_id": "b"}):
            self.assertIn("error", self.mod.cron_run_of(params), params)
        self.assertEqual(self.asked, ["cron_a1b2_20261223", "20261223_120000_ab12"])
        self.broken = True
        self.assertIn("error", self.mod.cron_run_of({"session_id": "s1"}))

    def test_refuses_bad_input_without_reading(self):
        for params in (None, {}, {"job_id": ""}, {"job_id": "../x"}, {"job_id": 5}, {"job_id": "a" * 65},
                       {"job_id": "abc", "limit": 0}, {"job_id": "abc", "limit": 51}, {"job_id": "abc", "limit": True},
                       {"job_id": "abc", "limit": "5"}, {"job_id": "abc", "offset": -1}):
            self.assertIn("error", self.mod.cron_runs(params), params)
        self.assertEqual(self.asked, [])

    def test_an_unreadable_store_is_an_error_not_a_crash(self):
        self.broken = True
        self.assertIn("error", self.mod.cron_runs({"job_id": "abc"}))


class ArchivedSessionsTest(unittest.TestCase):
    """archived_sessions lists archived threads through Hermes' own reader; a fake one stands in."""

    def setUp(self):
        self.mod = load()
        self.asked = []
        test = self

        class Window:
            def __init__(self, limit, offset=0):
                self.limit, self.offset = limit, offset

        class Query:
            def __init__(self, **kw):
                self.kw = kw

        class Reader:
            class sessions:
                @staticmethod
                def list_sessions(query, window, compact_rows=False):
                    test.asked.append((query.kw, window.limit, window.offset, compact_rows))
                    rows = [types.SimpleNamespace(
                        session=types.SimpleNamespace(session_id=f"s{i}", title="Trip" if i == 0 else None,
                                                      source="tui", started_at=900.0 - i),
                        preview=f"asked {i}", last_active=1000.0 - i) for i in range(3)]
                    return rows[window.offset:window.offset + window.limit]

        class Open:
            def __init__(self, home):
                pass

            def __enter__(self):
                if getattr(test, "broken", False):
                    raise OSError("state.db is locked")
                return Reader

            def __exit__(self, *exc):
                return False

        modules = {
            "hermes_constants": types.SimpleNamespace(get_hermes_home=lambda: "/home/h"),
            "persistence": types.ModuleType("persistence"),
            "persistence.conversation": types.ModuleType("persistence.conversation"),
            "persistence.conversation.sessions": types.SimpleNamespace(
                SessionWindow=Window, SessionQuery=Query, SessionOrder=types.SimpleNamespace(LAST_ACTIVE="last")),
            "persistence_assembly": types.SimpleNamespace(open_persistence_reader=Open),
        }
        for name, m in modules.items():
            sys.modules[name] = m
            self.addCleanup(sys.modules.pop, name, None)

    def test_lists_only_archived_threads_newest_first(self):
        out = self.mod.archived_sessions({"limit": 2})
        self.assertEqual(out["sessions"], [
            {"session_id": "s0", "title": "Trip", "preview": "asked 0", "source": "tui", "started_at": 900.0, "last_active_at": 1000.0},
            {"session_id": "s1", "title": None, "preview": "asked 1", "source": "tui", "started_at": 899.0, "last_active_at": 999.0},
        ])
        self.assertTrue(out["more"])
        self.assertEqual(self.asked, [({"order": "last", "archived_only": True}, 3, 0, True)])
        out = self.mod.archived_sessions({"offset": 2})
        self.assertEqual([r["session_id"] for r in out["sessions"]], ["s2"])
        self.assertFalse(out["more"])

    def test_refuses_bad_input_without_reading(self):
        for params in ({"limit": 0}, {"limit": 101}, {"limit": True}, {"limit": "5"}, {"offset": -1}):
            self.assertIn("error", self.mod.archived_sessions(params), params)
        self.assertEqual(self.asked, [])

    def test_an_unreadable_store_is_an_error_not_a_crash(self):
        self.broken = True
        self.assertIn("error", self.mod.archived_sessions({}))


class ThreadFlagsTest(unittest.TestCase):
    """thread_flags reads hidden and unread through Hermes' own reader; a fake one stands in."""

    def setUp(self):
        self.mod = load()
        self.read = []
        test = self
        rows = {
            "s1": (False, True),  # unread
            "s2-tip": (True, False),  # hidden, compressed: its tip carries the flags
            "s2": (False, True),
        }

        class Reader:
            class lineage:
                @staticmethod
                def tip(sid):
                    if sid == "gone":
                        raise LookupError(sid)
                    return "s2-tip" if sid == "s2" else sid

            class sessions:
                @staticmethod
                def summary(sid, compact_rows=False):
                    test.read.append((sid, compact_rows))
                    if sid not in rows:
                        return None
                    hidden, unread = rows[sid]
                    return types.SimpleNamespace(session=types.SimpleNamespace(hidden=hidden), unread=unread)

        class Open:
            def __init__(self, home):
                pass

            def __enter__(self):
                if getattr(test, "broken", False):
                    raise OSError("state.db is locked")
                return Reader

            def __exit__(self, *exc):
                return False

        modules = {
            "hermes_constants": types.SimpleNamespace(get_hermes_home=lambda: "/home/h"),
            "persistence_assembly": types.SimpleNamespace(open_persistence_reader=Open),
        }
        for name, m in modules.items():
            sys.modules[name] = m
            self.addCleanup(sys.modules.pop, name, None)

    def test_reads_each_thread_at_its_current_segment(self):
        out = self.mod.thread_flags({"session_ids": ["s1", "s2", "gone", "s1"]})
        self.assertEqual(out, {"flags": {"s1": {"hidden": False, "unread": True}, "s2": {"hidden": True, "unread": False}}})
        self.assertEqual(self.read, [("s1", True), ("s2-tip", True), ("gone", True)])

    def test_carries_each_threads_newest_reply_as_the_listing_shapes_it(self):
        asked = []

        def facts(roots, unlisted, segments):
            asked.append(set(segments))
            # Hermes' PickerFacts (persistence/conversation/sessions.py): fields, not a tuple.
            return types.SimpleNamespace(roots={}, segments={}, last_replies={"s1": "Done: added Dune...", "s2-tip": "Hidden one's answer", "other": "x"})

        # The fake reader's sessions gain Hermes' picker facts.
        sys.modules["persistence_assembly"].open_persistence_reader(None).__enter__().sessions.picker_session_facts = staticmethod(facts)
        out = self.mod.thread_flags({"session_ids": ["s1", "s2", "gone"]})
        self.assertEqual(out["flags"]["s1"]["reply"], "Done: added Dune...")
        self.assertEqual(out["flags"]["s2"]["reply"], "Hidden one's answer")
        self.assertEqual(asked, [{"s1", "s2-tip"}])

    def test_refuses_bad_input_without_reading(self):
        for params in ({}, {"session_ids": []}, {"session_ids": "s1"}, {"session_ids": ["a/b"]},
                       {"session_ids": [1]}, {"session_ids": ["s"] * 201}):
            self.assertIn("error", self.mod.thread_flags(params), params)
        self.assertEqual(self.read, [])

    def test_an_unreadable_store_is_an_error_not_a_crash(self):
        self.broken = True
        self.assertIn("error", self.mod.thread_flags({"session_ids": ["s1"]}))


class ArchiveAndDeleteTest(unittest.TestCase):
    """archive_session and delete_session write through Hermes' own session store; a fake one stands in."""

    def setUp(self):
        self.mod = load()
        self.events = []
        test = self

        class Guarded(RuntimeError):
            pass
        self.Guarded = Guarded
        self.rows = {"s1": types.SimpleNamespace(archived=False), "s2": types.SimpleNamespace(archived=True),
                     "s3": types.SimpleNamespace(archived=True)}

        class Sessions:
            @staticmethod
            def resolve_id(sid):
                return sid if sid in test.rows else None

            @staticmethod
            def get(sid):
                return test.rows.get(sid)

            @staticmethod
            def set_archived(sid, archived):
                test.rows[sid].archived = archived
                return types.SimpleNamespace(changed=True, archived_ids=(sid,))

            @staticmethod
            def delete(sid, refuse_guarded=False, media_root=""):
                test.events.append(("delete", sid, refuse_guarded, media_root))
                if sid == "s3":
                    raise Guarded("live lease")
                return (test.rows.pop(sid) and (sid,))

        class Store:
            sessions = Sessions
            scope = types.SimpleNamespace(profile_dir="/home/h")

            @staticmethod
            def close():
                test.events.append(("close",))

        modules = {
            "hermes_constants": types.SimpleNamespace(get_hermes_home=lambda: pathlib.Path("/home/h")),
            "persistence": types.ModuleType("persistence"),
            "persistence.core": types.ModuleType("persistence.core"),
            "persistence.core.errors": types.SimpleNamespace(SessionWriteGuarded=Guarded),
            "persistence_assembly": types.SimpleNamespace(open_persistence=lambda scope: Store, profile_scope=lambda: "scope"),
            "session_retention": types.SimpleNamespace(
                emit_session_deleted=lambda home, ids, reason, primary: test.events.append(("hook", reason, tuple(ids), primary)),
                after_sessions_removed=lambda store, home, ids, reason, primary, sessions_dir: test.events.append(
                    ("after", reason, tuple(ids), str(sessions_dir)))),
            "gateway": types.ModuleType("gateway"),
            "gateway.session_ingress_media": types.SimpleNamespace(native_inputs_root=lambda: "/home/h/media"),
        }
        for name, m in modules.items():
            sys.modules[name] = m
            self.addCleanup(sys.modules.pop, name, None)

    def test_archive_and_unarchive_fire_the_archive_hook(self):
        self.assertEqual(self.mod.archive_session({"session_id": "s1", "archived": True}), {"archived": True, "session_id": "s1"})
        self.assertTrue(self.rows["s1"].archived)
        self.assertEqual(self.mod.archive_session({"session_id": "s1", "archived": False}), {"archived": False, "session_id": "s1"})
        self.assertFalse(self.rows["s1"].archived)
        self.assertEqual(self.events, [("hook", "archive", ("s1",), "s1"), ("close",), ("hook", "archive", ("s1",), "s1"), ("close",)])
        self.assertEqual(self.mod.archive_session({"session_id": "gone", "archived": True})["reason"], "not_found")
        for bad in ({"session_id": "s1"}, {"session_id": "s1", "archived": "yes"}, {"session_id": "../s1", "archived": True}, {}):
            self.assertIn("error", self.mod.archive_session(bad), bad)

    def test_delete_takes_only_archived_threads_that_nothing_holds(self):
        self.assertEqual(self.mod.delete_session({"session_id": "s1"})["reason"], "not_archived")
        self.assertEqual(self.mod.delete_session({"session_id": "s3"})["reason"], "still_open")
        self.assertIn("s3", self.rows)
        self.assertEqual(self.mod.delete_session({"session_id": "s2"}), {"deleted": "s2"})
        self.assertNotIn("s2", self.rows)
        self.assertIn(("delete", "s2", True, "/home/h/media"), self.events)
        self.assertIn(("after", "delete", ("s2",), "/home/h/sessions"), self.events)
        self.assertEqual(self.mod.delete_session({"session_id": "s2"})["reason"], "not_found")


class MemoryVerdictTest(unittest.TestCase):
    """memory_verdict runs Hermes' own /memory handler; here a fake one records the call."""

    def setUp(self):
        self.mod = load()
        self.calls = []
        test = self

        def handle(subsystem, args, *, memory_store=None, set_mode_fn=None):
            test.calls.append((subsystem, args, memory_store))
            return f"Approved 1 {subsystem} write(s)." if args[0] == "approve" else f"Rejected pending {subsystem} write {args[1]}."

        modules = {
            "hermes_cli": types.ModuleType("hermes_cli"),
            "hermes_cli.write_approval_commands": types.SimpleNamespace(handle_pending_subcommand=handle),
            "tools": types.ModuleType("tools"),
            "tools.memory_tool": types.SimpleNamespace(load_on_disk_store=lambda: "store"),
        }
        for name, m in modules.items():
            sys.modules[name] = m
            self.addCleanup(sys.modules.pop, name, None)

    def test_approve_applies_with_an_on_disk_store_and_reject_drops(self):
        self.assertEqual(self.mod.memory_verdict({"verdict": "approve", "id": "a1b2c3d4"}), {"output": "Approved 1 memory write(s)."})
        self.assertEqual(self.mod.memory_verdict({"verdict": "reject", "id": "b2c3"})["output"], "Rejected pending memory write b2c3.")
        self.assertEqual(self.calls, [("memory", ["approve", "a1b2c3d4"], "store"), ("memory", ["reject", "b2c3"], None)])

    def test_one_write_by_id_only(self):
        for params in (None, {}, {"verdict": "approve", "id": "all"}, {"verdict": "approve", "id": "ALL"},
                       {"verdict": "approval", "id": "a1b2"}, {"verdict": "approve", "id": "a1b2 all"},
                       {"verdict": "approve", "id": "../x"}, {"verdict": "approve", "id": 5}, {"verdict": "mode", "id": "on"}):
            self.assertIn("error", self.mod.memory_verdict(params), params)
        self.assertEqual(self.calls, [])

    def test_a_failure_is_an_error_not_a_crash(self):
        def boom(*a, **k):
            raise RuntimeError("store locked")
        sys.modules["hermes_cli.write_approval_commands"].handle_pending_subcommand = boom
        self.assertIn("error", self.mod.memory_verdict({"verdict": "approve", "id": "a1b2c3d4"}))
