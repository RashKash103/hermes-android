import base64
import os
import tempfile
import unittest

import previews


class PreviewFileTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        base = self.tmp.name
        self.work, self.scratch, self.home = (os.path.join(base, d) for d in ("work", "scratch", "home"))
        for d in (self.work, self.scratch, self.home):
            os.makedirs(d)
        self.write(self.work, "card.html", b"<p>hi</p>")
        self.write(self.scratch, "forecast.HTML", "<p>sunny \u2600</p>".encode())
        self.write(self.work, "shot.png", b"\x89PNG\r\n\x1a\n rest")
        self.write(self.work, "fake.png", b"not a picture")
        self.write(self.work, "notes.txt", b"secret")
        self.write(self.home, ".env", b"KEY=1")
        self.write(self.home, "escape.html", b"<p>outside</p>")
        os.symlink(os.path.join(self.home, "escape.html"), os.path.join(self.work, "link.html"))
        self.allowed = [self.work, self.scratch]

    def tearDown(self):
        self.tmp.cleanup()

    def write(self, folder, name, data):
        with open(os.path.join(folder, name), "wb") as f:
            f.write(data)

    def get(self, path):
        return previews.preview_file({"path": path}, allowed=self.allowed)

    def test_pages_and_pictures_in_the_working_folder(self):
        self.assertEqual(self.get("card.html"), {"name": "card.html", "kind": "html", "text": "<p>hi</p>"})
        self.assertEqual(self.get(os.path.join(self.scratch, "forecast.HTML"))["text"], "<p>sunny \u2600</p>")
        self.assertEqual(self.get("file://" + os.path.join(self.work, "card.html"))["kind"], "html")
        pic = self.get("`shot.png`")
        self.assertEqual(pic["mime"], "image/png")
        self.assertEqual(base64.b64decode(pic["data_base64"]), b"\x89PNG\r\n\x1a\n rest")

    def test_refusals(self):
        for path, says in (
            ("../home/.env", "isn't in Hermes' working folder"),
            (os.path.join(self.home, "escape.html"), "isn't in Hermes' working folder"),
            ("link.html", "isn't in Hermes' working folder"),  # a symlink out
            ("/etc/passwd", "isn't in Hermes' working folder"),
            ("notes.txt", "neither"),
            ("fake.png", "neither"),
            ("gone.html", "isn't there"),
            ("", "Say which"),
            ("a\x00b", "Say which"),
        ):
            self.assertIn(says, self.get(path).get("error", ""), path)
        self.assertIn("Say which", previews.preview_file(None)["error"])

    def test_size_cap(self):
        self.write(self.work, "big.html", b"x" * (previews.MAX_BYTES + 1))
        self.assertIn("over 2 MB", self.get("big.html")["error"])

    def test_no_folder_no_files(self):
        self.assertIn("no working folder", previews.preview_file({"path": "a.html"}, allowed=[])["error"])


if __name__ == "__main__":
    unittest.main()
