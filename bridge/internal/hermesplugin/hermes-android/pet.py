"""The turtle as one of Hermes' pets (agent/pet): its Petdex sheet, turtle_pet.png, drawn from the
app's own sprites (the app's TurtlePetTest keeps it in step), installed into Hermes' pets folder
when the plugin loads, so ``/pet hermes-turtle`` (or the desktop's pet picker) shows it in Hermes'
terminal and desktop. It only adds the pet: which pet Hermes shows stays the user's choice there.
"""
from __future__ import annotations

import contextlib
import json
import os
import tempfile
from pathlib import Path

SLUG = "hermes-turtle"
SHEET = Path(__file__).with_name("turtle_pet.png")
META = {"id": SLUG, "displayName": "Turtle", "description": "The hermes-android turtle.", "spritesheetPath": "spritesheet.png"}


def _write(path: Path, data: bytes) -> None:
    fd, tmp = tempfile.mkstemp(dir=path.parent, suffix=".tmp")
    with os.fdopen(fd, "wb") as f:
        f.write(data)
    os.replace(tmp, path)


def install(pets_dir: Path) -> bool:
    """Puts the turtle in [pets_dir], or brings it up to date; True if anything was written."""
    sheet = SHEET.read_bytes()
    folder = pets_dir / SLUG
    folder.mkdir(parents=True, exist_ok=True)
    wrote = False
    target = folder / META["spritesheetPath"]
    if not target.is_file() or target.read_bytes() != sheet:
        _write(target, sheet)
        wrote = True
    meta = json.dumps(META, indent=2).encode()
    pet_json = folder / "pet.json"
    if not pet_json.is_file() or pet_json.read_bytes() != meta:
        _write(pet_json, meta)
        wrote = True
    return wrote


def install_in_hermes() -> None:
    """[install] into this profile's pets folder; quietly nothing outside Hermes or on an error."""
    with contextlib.suppress(Exception):
        from hermes_constants import get_hermes_home
        install(Path(get_hermes_home()) / "pets")
