import base64
import os
import tempfile
import unittest

import pictures

PNG = b"\x89PNG\r\n\x1a\n" + b"\x00" * 32


class PicturesTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()

    def make(self, **p):
        return pictures.make_image({"prompt": "a turtle", **p}, self.dir, available=lambda: True, generate=lambda prompt, shape: (PNG, None))

    def test_made_kept_listed_read_and_deleted(self):
        made = self.make(shape="portrait")["picture"]
        self.assertEqual(("a turtle", "portrait", "image/png"), (made["prompt"], made["shape"], made["mime"]))
        listed = pictures.pictures({}, self.dir, available=lambda: True)
        self.assertEqual([made["id"]], [p["id"] for p in listed["pictures"]])
        self.assertTrue(listed["available"])
        got = pictures.picture({"id": made["id"]}, self.dir)
        self.assertEqual(PNG, base64.b64decode(got["data"]))
        self.assertEqual({"deleted": True}, pictures.delete_picture({"id": made["id"]}, self.dir))
        self.assertEqual([], os.listdir(self.dir))

    def test_refuses_bad_input_and_what_isnt_a_picture(self):
        self.assertIn("error", self.make(shape="wide"))
        self.assertIn("error", pictures.make_image({"prompt": " "}, self.dir, available=lambda: True))
        self.assertIn("error", pictures.make_image({"prompt": "x", "model": "y"}, self.dir, available=lambda: True))
        self.assertIn("no image backend", pictures.make_image({"prompt": "x"}, self.dir, available=lambda: False)["error"])
        html = pictures.make_image({"prompt": "x"}, self.dir, available=lambda: True, generate=lambda p, s: (b"<html>", None))
        self.assertIn("error", html)
        failed = pictures.make_image({"prompt": "x"}, self.dir, available=lambda: True, generate=lambda p, s: (None, "quota"))
        self.assertEqual({"error": "quota"}, failed)
        self.assertEqual([], os.listdir(self.dir))

    def test_ids_are_checked(self):
        self.make()
        for bad in ({"id": "../x"}, {"id": "p_zz"}, {}, {"id": "p_0123456789abcdef", "x": 1}):
            self.assertIn("error", pictures.picture(bad, self.dir))
            self.assertIn("error", pictures.delete_picture(bad, self.dir))


if __name__ == "__main__":
    unittest.main()
