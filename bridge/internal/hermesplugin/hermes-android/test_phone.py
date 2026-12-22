import base64
import json
import os
import tempfile
import threading
import time
import unittest

import phone


class Unanswered(Exception):
    reason = "unanswered"


class Ctx:
    def __init__(self, answer=None, error=None, reason="failed"):
        self.answer, self.error, self.reason, self.asked = answer, error, reason, []

    def request_client(self, session_id, name, payload=None, *, timeout=60.0):
        self.asked.append((session_id, name, payload, timeout))
        if self.error is not None:
            e = Unanswered(self.error) if self.reason == "unanswered" else RuntimeError(self.error)
            raise e
        return self.answer


def call(ctx, name, args, session="s1", waiting=None, photos=None):
    return json.loads(phone.call(ctx, waiting, name, args, session, photos))


class ForegroundTest(unittest.TestCase):
    def test_location_from_the_threads_phone(self):
        ctx = Ctx({"latitude": 40.7127531, "longitude": -74.0059727, "accuracy_m": 12.4, "age_s": 3, "address": " 1 Main St ", "place": "Home"})
        out = call(ctx, "location", {"why": "  the weather there "})
        self.assertEqual(out, {"latitude": 40.712753, "longitude": -74.005973, "accuracy_m": 12, "age_s": 3, "address": "1 Main St", "place": "Home"})
        self.assertEqual(ctx.asked, [("s1", "location", {"why": "the weather there"}, phone.TIMEOUT_S)])

    def test_a_refusal_is_an_error_for_the_model(self):
        self.assertEqual(call(Ctx(error="Declined on the phone."), "location", {"why": "x"}), {"error": "Declined on the phone."})

    def test_wrong_calls_ask_nobody(self):
        ctx = Ctx({})
        for name, args in (("alarm", {"hour": 24, "minute": 0}), ("alarm", {"hour": True, "minute": 0}),
                           ("calendar_events", {"start": "tomorrow", "end": "2026-12-24"}),
                           ("add_calendar_event", {"start": "2026-12-24T09:00", "end": "2026-12-24T10:00"}), ("contacts", {})):
            self.assertIn("error", call(ctx, name, args), (name, args))
        self.assertIn("error", call(ctx, "location", {"why": "x"}, session=None))
        self.assertEqual(ctx.asked, [])

    def test_only_a_location_comes_back(self):
        for answer in ({"latitude": 91, "longitude": 0}, {"latitude": True, "longitude": 0}, "40,-74", None, {"latitude": 1}):
            self.assertIn("error", call(Ctx(answer), "location", {"why": "x"}), answer)

    def test_alarm_and_calendar(self):
        ctx = Ctx({"time": "09:25", "label": "Standup", "set_in": "clock"})
        self.assertEqual(call(ctx, "alarm", {"hour": 9, "minute": 25, "label": "Standup"}), {"time": "09:25", "label": "Standup", "set_in": "clock"})
        self.assertEqual(ctx.asked[0][2], {"hour": 9, "minute": 25, "label": "Standup", "why": ""})
        noted = call(Ctx({"time": "09:25", "label": "x", "set_in": "notification"}), "alarm", {"hour": 9, "minute": 25, "label": "x"})
        self.assertIn("tap", noted["note"])
        events = call(Ctx({"events": [{"title": "Standup", "start": "2026-12-23T09:30", "end": "2026-12-23T09:45", "all_day": False, "calendar": "Work"}, "junk"]}),
                      "calendar_events", {"start": "2026-12-23T00:00", "end": "2026-12-24T00:00"})
        self.assertEqual(events, {"events": [{"title": "Standup", "start": "2026-12-23T09:30", "end": "2026-12-23T09:45", "all_day": False, "calendar": "Work"}]})
        ctx = Ctx({"title": "Dentist", "start": "2026-12-24T09:00", "end": "2026-12-24T10:00", "calendar": "me@example.com"})
        added = call(ctx, "add_calendar_event", {"title": "Dentist", "start": "2026-12-24T09:00", "end": "2026-12-24T10:00", "notes": "Bring card"})
        self.assertTrue(added["added"])
        self.assertEqual(ctx.asked[0][2]["notes"], "Bring card")

    def test_a_photo_is_saved_for_vision(self):
        with tempfile.TemporaryDirectory() as d:
            png = b"\x89PNG\r\n\x1a\nfake"
            out = call(Ctx({"mime": "image/png", "name": "a.png", "data_base64": base64.b64encode(png).decode()}), "photo", {"why": "x"}, photos=d)
            self.assertTrue(out["path"].startswith(d) and out["path"].endswith(".png"))
            with open(out["path"], "rb") as f:
                self.assertEqual(f.read(), png)
            self.assertIn("error", call(Ctx({"mime": "text/html", "data_base64": "eA=="}), "photo", {}, photos=d))
            self.assertIn("error", call(Ctx({"mime": "image/png", "data_base64": "not base64!"}), "photo", {}, photos=d))
            self.assertEqual(len(os.listdir(d)), 1)


class TaskerTest(unittest.TestCase):
    def test_the_allowed_tasks(self):
        out = call(Ctx({"tasks": [{"name": "Lights off", "about": "Turns the living room lights off"}, {"about": "no name"}]}), "tasker_tasks", {})
        self.assertEqual(out, {"tasks": [{"name": "Lights off", "about": "Turns the living room lights off"}]})
        self.assertIn("note", call(Ctx({"tasks": []}), "tasker_tasks", {}))

    def test_running_one(self):
        ctx = Ctx({"task": "Battery", "finished": True, "output": "81%"})
        out = call(ctx, "tasker_run", {"task": "Battery", "inputs": {"Unit": "percent", "n": 2}, "why": "x"})
        self.assertEqual(out, {"task": "Battery", "finished": True, "output": "81%"})
        self.assertEqual(ctx.asked[0][2], {"task": "Battery", "inputs": {"unit": "percent", "n": "2"}, "why": "x"})
        started = call(Ctx({"task": "Lights off", "finished": False}), "tasker_run", {"task": "Lights off"})
        self.assertIn("didn't send a result", started["note"])

    def test_wrong_runs_ask_nobody(self):
        ctx = Ctx({})
        for args in ({}, {"task": " "}, {"task": "x", "inputs": "a=b"}, {"task": "x", "inputs": {"bad name": "v"}}, {"task": "x", "inputs": {"trailing_": "v"}},
                     {"task": "x", "inputs": {"a": True}}, {"task": "x", "inputs": {f"k{i}": "v" for i in range(11)}}):
            self.assertIn("error", call(ctx, "tasker_run", args), args)
        self.assertEqual(ctx.asked, [])
        self.assertIn("error", call(Ctx({"task": "x"}), "tasker_run", {"task": "x"}))


class BackgroundTest(unittest.TestCase):
    def test_no_app_on_the_thread_asks_a_phone_through_the_bridge(self):
        announced = []
        waiting = phone.Waiting(announced.append)
        result = {}

        def run():
            result["out"] = call(Ctx(error="No Hermes window viewing this chat answered", reason="unanswered"), "location", {"why": "Home?"}, waiting=waiting)

        t = threading.Thread(target=run)
        t.start()
        for _ in range(200):
            if announced:
                break
            time.sleep(0.01)
        ask = waiting.describe(announced[0])
        self.assertEqual((ask["name"], ask["payload"], ask["session_id"]), ("location", {"why": "Home?"}, "s1"))
        self.assertFalse(waiting.answer(announced[0], {"ok": True}))  # no value
        self.assertTrue(waiting.answer(announced[0], {"ok": True, "value": {"latitude": 1, "longitude": 2, "place": "Home"}}))
        t.join(5)
        self.assertEqual(result["out"], {"latitude": 1.0, "longitude": 2.0, "place": "Home"})
        self.assertIsNone(waiting.describe(announced[0]))
        self.assertFalse(waiting.answer(announced[0], {"ok": False, "error": "late"}))

    def test_a_refusal_and_no_answer(self):
        now = [0.0]
        waiting = phone.Waiting(lambda i: waiting.answer(i, {"ok": False, "error": "Not now"}), clock=lambda: now[0])
        out = call(Ctx(error="none", reason="unanswered"), "alarm", {"hour": 7, "minute": 0, "label": "x"}, waiting=waiting)
        self.assertEqual(out, {"error": "Not now"})
        quiet = phone.Waiting(lambda i: None)
        self.assertIsNone(quiet.ask("location", {}, "s1", timeout=0.05))

    def test_a_photo_needs_the_app_open(self):
        waiting = phone.Waiting(lambda i: self.fail("asked in the background"))
        out = call(Ctx(error="none", reason="unanswered"), "photo", {"why": "x"}, waiting=waiting)
        self.assertIn("isn't open", out["error"])

    def test_ids_are_checked(self):
        waiting = phone.Waiting(lambda i: None)
        self.assertIsNone(waiting.describe("../etc"))
        self.assertFalse(waiting.answer("../etc", {"ok": True, "value": {}}))


if __name__ == "__main__":
    unittest.main()
