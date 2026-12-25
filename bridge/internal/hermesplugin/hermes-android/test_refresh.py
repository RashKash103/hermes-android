"""Live dashboards (refresh.py), with stand-ins for Hermes' script runner that keep its rules."""
import contextvars
import json
import os
import pathlib
import sys
import tempfile
import threading
import types
import unittest
from unittest import mock

import refresh
import test_plugin

BOARD = {"title": "Air", "sections": [{"type": "text", "markdown": "hi"}]}
SCRIPT = """import json, os
i = json.loads(os.environ.get("HERMES_DASHBOARD_INPUTS", "{}"))
print(json.dumps({"title": "Air", "sections": [{"type": "text", "markdown": i.get("city", "nowhere")}]}))
"""
CITY = {"key": "city", "label": "City", "options": ["Oslo", "Lisbon"], "default": "Oslo"}


def fake_hermes(home):
    scripts = pathlib.Path(home, "scripts")
    scripts.mkdir()
    runner = types.ModuleType("cron.scheduler_script")

    def resolve(name):
        path = (scripts / name).resolve()
        if scripts.resolve() not in path.parents:
            return None, "Blocked: script path resolves outside the scripts directory"
        return (path, None) if path.is_file() else (None, "Script not found")
    runner._resolve_script_path = resolve
    runner._script_argv = lambda path: ([sys.executable, str(path)], {}, None)
    runner._terminate_cron_script_tree = lambda proc: proc.kill()
    runner._drain_script_pipes = lambda proc: proc.communicate()
    guard = types.ModuleType("cron.lifecycle_guard")

    def check(prompt, script=None):
        if "hermes gateway restart" in (scripts / script).read_text():
            raise ValueError("Blocked: gateway lifecycle command")
    guard.check_gateway_lifecycle = check
    cron = types.ModuleType("cron")
    cron.lifecycle_guard, cron.scheduler_script = guard, runner
    local = types.ModuleType("terminal_backends.local")
    local.build_subprocess_env = lambda strip_launch_profile=False: {"PATH": os.environ.get("PATH", "")}
    context = types.ModuleType("tools.context")
    context.host_feature_refusal = lambda feature, what: None
    redact = types.ModuleType("agent.redact")
    redact.redact_sensitive_text = lambda text: text.replace("sk-secret", "***")
    config = types.ModuleType("hermes_cli.config")
    config.saved = {}
    config.get_env_value = config.saved.get
    skills = types.ModuleType("tools.skills_tool")
    skills._turn_secret_capture = contextvars.ContextVar("capture", default=None)
    tools = types.ModuleType("tools")
    tools.skills_tool = skills
    passthrough = types.ModuleType("terminal_backends.env_passthrough")
    passthrough.owned = {"CHAT_PLATFORM_TOKEN"}
    passthrough._is_hermes_provider_credential = lambda name: name in passthrough.owned
    return {"terminal_backends.env_passthrough": passthrough, "hermes_cli": types.ModuleType("hermes_cli"), "hermes_cli.config": config, "tools.skills_tool": skills, "cron": cron, "cron.lifecycle_guard": guard, "cron.scheduler_script": runner,
            "terminal_backends": types.ModuleType("terminal_backends"), "terminal_backends.local": local,
            "tools": tools, "tools.context": context,
            "agent": types.ModuleType("agent"), "agent.redact": redact}


class RefreshTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = tmp.name
        for p in (mock.patch.dict(os.environ, {"HERMES_HOME": self.home}), mock.patch.dict(sys.modules, fake_hermes(self.home))):
            p.start()
            self.addCleanup(p.stop)
        refresh._failed.clear()
        self.mod = test_plugin.load()
        self.script("air.py", SCRIPT)
        self.now = 1000.0

    def script(self, name, text):
        pathlib.Path(self.home, "scripts", name).write_text(text)

    def show(self, **args):
        return json.loads(self.mod.show_artifact(args))

    def make(self, **spec):
        out = self.show(id="air", refresh={"script": "air.py", "inputs": [CITY], **spec})
        self.assertEqual(out.get("artifact_id"), "air", out)

    def ask(self, **params):
        return refresh.refresh_artifact({"id": "air", **params}, self.mod._artifacts_dir(), self.mod._dashboard_error,
                                        self.mod._artifact_view, now=lambda: self.now)

    def text(self, answer):
        return json.loads(answer["artifact"]["content"])["sections"][0]["markdown"]

    def test_the_script_draws_the_first_version(self):
        self.make()
        a = self.mod.get_artifact({"id": "air"})
        self.assertEqual((a["title"], a["kind"], self.text({"artifact": a})), ("Air", "dashboard", "Oslo"))
        # The app learns how often and what to filter by, and nothing about the script.
        self.assertEqual(a["refresh"], {"every": 300, "inputs": [{"key": "city", "label": "City", "type": "select",
                                                                  "options": ["Oslo", "Lisbon"], "default": "Oslo"}]})
        self.assertNotIn("air.py", json.dumps(a))

    def test_a_fresh_copy_is_not_run_again(self):
        self.make()
        self.assertEqual(self.ask()["artifact"]["refreshed_at"], 1000.0)
        with mock.patch.object(refresh, "run_script", side_effect=AssertionError("ran")):
            self.now += 299
            self.assertEqual(self.text(self.ask()), "Oslo")
        self.now += 2
        self.assertEqual(self.ask()["artifact"]["refreshed_at"], 1301.0)
        # The button runs it before then, but not in a burst.
        self.now += 6
        self.assertEqual(self.ask(force=True)["artifact"]["refreshed_at"], 1307.0)
        self.now += 1
        self.assertEqual(self.ask(force=True)["artifact"]["refreshed_at"], 1307.0)

    def test_the_version_moves_only_when_the_content_does(self):
        self.make()
        before = self.ask()["artifact"]
        self.now += 1000
        self.assertEqual(self.ask()["artifact"]["version"], before["version"])
        self.script("air.py", SCRIPT.replace('"nowhere")', '"nowhere") + "!"'))
        self.now += 1000
        after = self.ask()["artifact"]
        self.assertEqual((after["version"], self.text({"artifact": after})), (before["version"] + 1, "Oslo!"))

    def test_filters_answer_the_phone_and_leave_the_kept_copy(self):
        self.make()
        self.assertEqual(self.text(self.ask(inputs={"city": "Lisbon"})), "Lisbon")
        self.assertEqual(self.text(self.ask(inputs={"city": ""})), "nowhere")
        self.assertEqual(self.text({"artifact": self.mod.get_artifact({"id": "air"})}), "Oslo")

    def test_only_declared_filters_and_values(self):
        self.make(inputs=[CITY, {"key": "since", "label": "Since", "type": "date"}, {"key": "n", "label": "N", "type": "number"}])
        with mock.patch.object(refresh, "run_script", side_effect=AssertionError("ran")):
            for bad in ({"city": "Oslo; rm -rf /"}, {"script": "other.py"}, {"since": "2026-02-31"}, {"since": "today"},
                        {"n": "1e9"}, {"n": 4}, {"since": "2026-02-01\n"[::-1]}, ["city"], "city"):
                self.assertIn("error", self.ask(inputs=bad), bad)
            self.assertIn("error", self.ask(force="yes"))
            for bad in ("../air", "", None, "air\n"):
                self.assertIn("error", self.ask(id=bad), bad)
            self.assertEqual(self.ask(id="none"), {"error": "not_found"})

    def test_values_are_data_not_shell(self):
        self.make(inputs=[{"key": "city", "label": "City"}])
        nasty = "$(touch pwned) `id` '; exit 1"
        self.assertEqual(self.text(self.ask(inputs={"city": nasty})), nasty)

    def test_only_a_dashboard_with_a_script_runs(self):
        self.show(id="air", title="Air", kind="dashboard", content=json.dumps(BOARD))
        self.assertEqual(self.ask(), {"error": "not_live"})

    def test_a_script_must_pass_hermes_checks(self):
        self.script("stop.sh", "hermes gateway restart")
        for name, why in (("../.env", "outside"), ("/etc/passwd", "outside"), ("gone.py", "not found"), ("stop.sh", "Blocked")):
            self.assertIn(why, self.show(id="x", title="X", kind="dashboard", content=json.dumps(BOARD), refresh={"script": name})["error"])
        self.assertIn("only a dashboard", self.show(id="x", title="X", kind="html", content="<p>", refresh={"script": "air.py"})["error"])
        self.assertEqual(self.mod.list_artifacts()["artifacts"], [])
        # And again on each run: the file may have changed since.
        self.make()
        self.script("air.py", "hermes gateway restart")
        self.assertIn("Blocked", self.ask(force=True)["problem"])

    def test_a_failure_keeps_the_old_copy_and_waits(self):
        self.make()
        self.script("air.py", "import sys; sys.exit('no key: sk-secret')")
        answer = self.ask()
        self.assertEqual((self.text(answer), answer["problem"]), ("Oslo", "Its script failed (1): no key: ***"))
        with mock.patch.object(refresh, "run_script", side_effect=AssertionError("ran")):
            self.now += 30
            self.assertIn("no key", self.ask()["problem"])  # Opening it again soon doesn't.
        self.script("air.py", SCRIPT)
        self.assertNotIn("problem", self.ask(force=True))
        self.assertNotIn("problem", self.ask())

    def test_junk_and_slow_scripts(self):
        self.make()
        self.script("air.py", "print('hello')")
        self.assertIn("must be JSON", self.ask(force=True)["problem"])
        self.script("air.py", "import time; time.sleep(30)")
        with mock.patch.object(refresh, "TIMEOUT_S", 0.3):
            self.assertIn("took over", self.ask(force=True)["problem"])
            self.assertEqual(set(self.ask(inputs={"city": "Lisbon"})), {"problem"})

    def test_a_script_runs_below_hermes_priority_where_hermes_has_a_prefix(self):
        self.make()
        self.script("air.py", "import os, json; print(json.dumps({'sections': [{'type': 'text', 'text': str(os.environ.get('LOWERED'))}]}))")
        prefix = types.ModuleType("hermes_cli._subprocess_compat")
        prefix.agent_job_prefix = lambda program="": ["env", "LOWERED=yes"]
        with mock.patch.dict(sys.modules, {"hermes_cli._subprocess_compat": prefix}):
            self.assertIn("yes", json.dumps(self.ask(force=True)))
        # Hermes 1.0.8 has none: the script runs as it is.
        with mock.patch.dict(sys.modules, {"hermes_cli._subprocess_compat": None}):
            self.assertEqual(refresh._lower_priority("python3"), [])

    def test_one_run_at_a_time(self):
        self.make()
        started, go = threading.Event(), threading.Event()

        def slow(*_args):
            started.set()
            go.wait(5)
            return json.dumps(BOARD)
        with mock.patch.object(refresh, "run_script", side_effect=slow) as run:
            t = threading.Thread(target=self.ask)
            t.start()
            started.wait(5)
            self.assertTrue(self.ask()["refreshing"])
            with mock.patch.object(refresh, "_slots", threading.BoundedSemaphore(1)) as slots:
                slots.acquire()  # As many scripts as may run at once already do.
                self.assertIn("busy", self.ask(inputs={"city": "Lisbon"})["problem"])
            self.assertEqual(run.call_count, 1)
            run.side_effect = lambda *_args: json.dumps(BOARD)
            self.assertIn("artifact", self.ask(inputs={"city": "Lisbon"}))  # A filter doesn't wait for it.
            go.set()
            t.join()

    def test_one_deleted_meanwhile_stays_deleted(self):
        self.make()
        self.now += 1000

        def run(*_):
            self.mod.delete_artifact({"id": "air"})
            return '{"sections":[{"type":"markdown","markdown":"New"}]}'

        with mock.patch.object(refresh, "run_script", side_effect=run):
            self.ask()
        self.assertEqual(self.mod.get_artifact({"id": "air"}), {"error": "not_found"})

    def test_a_revision_made_meanwhile_wins(self):
        self.make()

        def revise(*_args):
            self.show(id="air", title="Air", kind="dashboard", content=json.dumps({**BOARD, "subtitle": "newer"}))
            return json.dumps(BOARD)
        with mock.patch.object(refresh, "run_script", side_effect=revise):
            self.assertIn("newer", self.ask()["artifact"]["content"])
        self.assertIn("newer", self.mod.get_artifact({"id": "air"})["content"])

    def test_a_revision_keeps_the_script_until_told_otherwise(self):
        self.make()
        self.show(id="air", title="Air", kind="dashboard", content=json.dumps(BOARD))
        self.assertIn("refresh", self.mod.get_artifact({"id": "air"}))
        self.assertEqual(self.show(id="air", refresh={"script": ""})["artifact_id"], "air")
        self.assertNotIn("refresh", self.mod.get_artifact({"id": "air"}))

    def test_a_skills_own_script_may_write_the_artifact_itself(self):
        folder = self.mod._artifacts_dir()
        os.makedirs(folder)
        record = {"id": "air", "title": "Air", "kind": "dashboard", "content": json.dumps(BOARD), "version": 1,
                  "owner": "air-skill", "refresh": {"script": "keep.py", "every": 60}}
        path = os.path.join(folder, "air.json")
        with open(path, "w") as f:
            json.dump(record, f)
        self.script("keep.py", f"import json; p={path!r}; r=json.load(open(p)); r['version']=2; json.dump(r, open(p, 'w'))")
        a = self.ask()["artifact"]
        self.assertEqual((a["version"], a["refreshed_at"]), (2, 1000.0))
        self.assertEqual(self.mod._stored("air")["owner"], "air-skill")

    def test_a_missing_key_is_asked_for_once(self):
        saved, asked = sys.modules["hermes_cli.config"].saved, []
        spec = {"script": "key.py", "keys": [{"name": "WEATHER_KEY", "prompt": "From weather.example"}]}
        self.script("key.py", "import json, os; print(json.dumps({'sections': [{'type': 'text', 'markdown': os.environ['WEATHER_KEY'][::-1] + os.environ['WEATHER_KEY']}]}))")
        # Nobody to ask (a scheduled run): the agent is told, and nothing is kept.
        self.assertIn("WEATHER_KEY isn't set", self.show(id="air", title="Air", refresh=spec)["error"])
        self.assertIsNone(self.mod._stored("air"))
        var = sys.modules["tools.skills_tool"]._turn_secret_capture

        def ask(name, prompt, metadata):
            asked.append((name, prompt, metadata["required_for"]))
            saved[name] = "s3cret-value"
        token = var.set(ask)
        self.addCleanup(var.reset, token)
        self.assertEqual(self.show(id="air", title="Air", refresh=spec).get("artifact_id"), "air")
        self.show(id="air", title="Air", refresh=spec)
        self.assertEqual(asked, [("WEATHER_KEY", "From weather.example", "the dashboard Air")])
        # The script had it; what it printed of it is taken out, and the app isn't told of it.
        a = self.mod.get_artifact({"id": "air"})
        self.assertEqual(self.text({"artifact": a}), "eulav-terc3s***")
        self.assertNotIn("WEATHER_KEY", json.dumps(a["refresh"]))
        # A platform plugin installed later claims the name: the script stops getting it.
        owned = sys.modules["terminal_backends.env_passthrough"].owned
        owned.add("WEATHER_KEY")
        self.assertIn("credential of Hermes' own", self.ask(force=True)["problem"])
        owned.clear()
        refresh._failed.clear()
        saved.clear()
        self.assertIn("It needs WEATHER_KEY", self.ask(force=True)["problem"])

    def test_a_key_hermes_reads_itself_is_never_asked_for(self):
        for name in ("OPENAI_API_KEY", "HERMES_YOLO_MODE", "PATH", "lower", None):
            self.assertIsNone(refresh.parse_spec({"script": "air.py", "keys": [{"name": name}]})[0], name)

    def test_a_platform_plugins_token_is_never_asked_for(self):
        self.script("key.py", "print(1)")
        out = self.show(id="air", title="Air", refresh={"script": "key.py", "keys": ["CHAT_PLATFORM_TOKEN"]})
        self.assertIn("credential of Hermes' own", out["error"])

    def test_a_malformed_spec_is_no_spec(self):
        for bad in (None, [], {}, {"script": "a\nb"}, {"script": "a.py", "every": "1"}, {"script": "a.py", "every": True},
                    {"script": "a.py", "inputs": [{"key": "a b"}]}, {"script": "a.py", "inputs": [CITY, CITY]},
                    {"script": "a.py", "inputs": [{**CITY, "default": "Rome"}]},
                    {"script": "a.py", "inputs": [{"key": "a", "type": "select"}]},
                    {"script": "a.py", "inputs": [{"key": f"k{n}"} for n in range(9)]}):
            self.assertIsNone(refresh.parse_spec(bad)[0], bad)
        self.assertEqual([refresh.parse_spec({"script": "a.py", "every": n})[0]["every"] for n in (1, 90, 1e9)], [30, 90, 86400])


if __name__ == "__main__":
    unittest.main()
