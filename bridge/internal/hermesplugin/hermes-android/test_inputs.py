import base64
import hashlib
import os
import tempfile
import unittest

import inputs

PNG = b"\x89PNG\r\n\x1a\n picture"


class InputImageTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = os.path.join(tmp.name, "native-inputs")
        self.outside = os.path.join(tmp.name, "outside")
        os.makedirs(self.outside)

    def keep(self, data, name="upload_a.png", digest=None):
        folder = os.path.join(self.root, digest or hashlib.sha256(data).hexdigest())
        os.makedirs(folder, exist_ok=True)
        with open(os.path.join(folder, name), "wb") as f:
            f.write(data)
        return os.path.join(folder, name)

    def ask(self, path):
        return inputs.input_image({"path": path}, root=self.root)

    def test_gives_a_picture_its_message_names(self):
        got = self.ask(self.keep(PNG))
        self.assertEqual((got["mime"], base64.b64decode(got["data_base64"])), ("image/png", PNG))

    def test_only_from_the_store_and_only_the_picture_it_was(self):
        self.assertIn("error", self.ask(self.keep(b"\x89PNG\r\n\x1a\n other", digest="0" * 64)))
        self.assertIn("error", self.ask(self.keep(b"not a picture")))
        secret = os.path.join(self.outside, "key.png")
        with open(secret, "wb") as f:
            f.write(PNG)
        self.assertIn("error", self.ask(secret))
        # A link in the store to a file elsewhere is that file, which isn't in the store.
        folder = os.path.join(self.root, hashlib.sha256(PNG).hexdigest())
        os.makedirs(folder, exist_ok=True)
        os.symlink(secret, os.path.join(folder, "link.png"))
        self.assertIn("error", self.ask(os.path.join(folder, "link.png")))
        self.assertIn("error", self.ask(os.path.join(folder, "..", "..", "outside", "key.png")))
        for bad in (None, "", "relative.png", os.path.join(self.root, "missing")):
            self.assertIn("error", inputs.input_image({"path": bad}, root=self.root))
        self.assertIn("error", inputs.input_image({"path": self.keep(PNG)}, root=""))


if __name__ == "__main__":
    unittest.main()
