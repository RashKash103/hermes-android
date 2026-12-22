import json
import unittest


import phone


class Ctx:
    def __init__(self, answer=None, error=None):
        self.answer, self.error, self.asked = answer, error, []

    def request_client(self, session_id, name, payload=None, *, timeout=60.0):
        self.asked.append((session_id, name, payload, timeout))
        if self.error:
            raise RuntimeError(self.error)
        return self.answer


class PhoneLocationTest(unittest.TestCase):
    def test_asks_the_threads_phone_and_gives_its_fix(self):
        ctx = Ctx({"latitude": 40.7127531, "longitude": -74.0059727, "accuracy_m": 12.4, "age_s": 3, "address": " 1 Main St "})
        out = json.loads(phone.location(ctx, {"why": "  the weather there "}, "s1"))
        self.assertEqual(out, {"latitude": 40.712753, "longitude": -74.005973, "accuracy_m": 12, "age_s": 3, "address": "1 Main St"})
        self.assertEqual(ctx.asked, [("s1", "location", {"why": "the weather there"}, phone.TIMEOUT_S)])

    def test_a_refusal_or_no_phone_is_an_error_for_the_model(self):
        out = json.loads(phone.location(Ctx(error="Declined on the phone."), {"why": "x"}, "s1"))
        self.assertEqual(out, {"error": "Declined on the phone."})
        out = json.loads(phone.location(Ctx(error="No Hermes window viewing this chat answered 'location' (...)"), {}, "s1"))
        self.assertIn("Ask the user where they are", out["error"])

    def test_no_thread_asks_nobody(self):
        ctx = Ctx({"latitude": 1, "longitude": 2})
        self.assertIn("error", json.loads(phone.location(ctx, {"why": "x"}, None)))
        self.assertIn("error", json.loads(phone.location(None, {"why": "x"}, "s1")))
        self.assertEqual(ctx.asked, [])

    def test_only_a_location_comes_back(self):
        for answer in ({"latitude": 91, "longitude": 0}, {"latitude": True, "longitude": 0}, "40,-74", None, {"latitude": 1}):
            self.assertIn("error", json.loads(phone.location(Ctx(answer), {"why": "x"}, "s1")), answer)
        out = json.loads(phone.location(Ctx({"latitude": 1, "longitude": 2, "accuracy_m": -1, "note": "x"}), {}, "s1"))
        self.assertEqual(out, {"latitude": 1.0, "longitude": 2.0})


if __name__ == "__main__":
    unittest.main()
