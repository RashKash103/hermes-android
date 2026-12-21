"""``plugin.hermes-android.input_image``: a picture the user sent, for the app to draw in their message.

Hermes keeps each picture a message carries in its content-addressed store of inputs,
``<documents cache>/native-inputs/<sha256>/<name>``, and saves the message with an ``@image:<path>``
line per picture, which Desktop draws as the picture. The app is on a phone, so it asks for it here.
What this reads is narrow:

- only a file directly in a ``<sha256>`` folder of that store, after symlinks resolve;
- only if its bytes still hash to that folder's name, so it is the picture the message named;
- only a PNG, JPEG, GIF or WebP picture, checked by its bytes, of at most 20 MB.

Read-only. A phone keeps the pictures it sent itself, so this is for ones sent from elsewhere.
"""
from __future__ import annotations

import base64
import hashlib
import os
import re

MAX_BYTES = 20 * 1024 * 1024
_DIGEST = re.compile(r"[0-9a-f]{64}")


def store() -> str:
    """Hermes' store of inputs, resolved; empty when this Hermes has none."""
    try:
        from gateway.session_ingress_media import native_inputs_root
        return str(native_inputs_root())
    except Exception:  # noqa: BLE001 - another Hermes, or outside one (tests)
        return ""


def _picture(data: bytes) -> str | None:
    for magic, mime in ((b"\x89PNG\r\n\x1a\n", "image/png"), (b"\xff\xd8\xff", "image/jpeg"),
                        (b"GIF87a", "image/gif"), (b"GIF89a", "image/gif")):
        if data.startswith(magic):
            return mime
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    return None


def input_image(params=None, root=None, **_ignored) -> dict:
    """``{path}`` to ``{mime, data_base64}``, or ``{error}`` saying why not."""
    path = params.get("path") if isinstance(params, dict) else None
    if not isinstance(path, str) or not path.startswith("/") or "\0" in path or len(path) > 4096:
        return {"error": "Say which picture, by the path its message names."}
    base = root if root is not None else store()
    if not base:
        return {"error": "This Hermes keeps no pictures from messages."}
    real = os.path.realpath(path)
    folder = os.path.dirname(real)
    digest = os.path.basename(folder)
    if os.path.dirname(folder) != os.path.realpath(base) or not _DIGEST.fullmatch(digest):
        return {"error": "That isn't a picture from a message."}
    try:
        if not os.path.isfile(real) or os.path.getsize(real) > MAX_BYTES:
            return {"error": "That picture is gone, or too large to show."}
        with open(real, "rb") as f:
            data = f.read(MAX_BYTES + 1)
    except OSError:
        return {"error": "That picture is gone."}
    if hashlib.sha256(data).hexdigest() != digest:
        return {"error": "That picture changed since it was sent."}
    mime = _picture(data)
    if mime is None:
        return {"error": "That isn't a PNG, JPEG, GIF or WebP picture."}
    return {"mime": mime, "data_base64": base64.b64encode(data).decode()}
