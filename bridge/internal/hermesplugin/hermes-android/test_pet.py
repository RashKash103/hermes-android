import json
import tempfile
import unittest
from pathlib import Path

import pet


class PetTest(unittest.TestCase):
    def test_installs_once_and_mends_a_changed_copy(self):
        pets = Path(tempfile.mkdtemp())
        self.assertTrue(pet.install(pets))
        folder = pets / "hermes-turtle"
        self.assertEqual(pet.SHEET.read_bytes(), (folder / "spritesheet.png").read_bytes())
        self.assertEqual("spritesheet.png", json.loads((folder / "pet.json").read_text())["spritesheetPath"])
        self.assertFalse(pet.install(pets))
        (folder / "spritesheet.png").write_bytes(b"old")
        self.assertTrue(pet.install(pets))

    def test_the_sheet_is_a_codex_atlas(self):
        data = pet.SHEET.read_bytes()
        self.assertEqual(b"\x89PNG\r\n\x1a\n", data[:8])
        width, height = int.from_bytes(data[16:20], "big"), int.from_bytes(data[20:24], "big")
        self.assertEqual((8 * 192, 9 * 208), (width, height))


if __name__ == "__main__":
    unittest.main()
