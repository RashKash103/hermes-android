"""Pictures made from the phone: ``make_image``, ``pictures``, ``picture`` and ``delete_picture``.

A picture is made by Hermes' own image tool (tools/image_generation_tool._handle_image_generate,
the path the gateway's image.generate takes), with the backend the user set up in Hermes, and
fetched with Hermes' own SSRF-guarded reader (tui_gateway/methods_images._image_to_data_url). It's
kept under ``$HERMES_HOME/hermes-android/pictures`` (at most 500) for the Library's Pictures: the
bytes beside a small JSON record. Nothing here runs a turn or touches an approval.
"""
from __future__ import annotations

import base64
import contextlib
import json
import os
import re
import secrets
import tempfile
import time

MAX_PROMPT = 2000
MAX_BYTES = 8_000_000
MAX_PICTURES = 500
SHAPES = ("square", "landscape", "portrait")
_ID = re.compile(r"^p_[0-9a-f]{16}$")
_EXT = {"image/png": "png", "image/jpeg": "jpg", "image/gif": "gif", "image/webp": "webp"}


def _sniff(data: bytes) -> str | None:
    try:
        from . import images
    except ImportError:  # loaded as a lone module in tests
        import images  # type: ignore[no-redef]
    return images.sniff(data)


def _hermes_available() -> bool:
    try:
        from tools.image_generation_tool import check_image_generation_requirements
        return bool(check_image_generation_requirements())
    except Exception:
        return False


def _hermes_generate(prompt: str, shape: str) -> tuple[bytes | None, str | None]:
    """(bytes, None), or (None, why) from Hermes' image tool."""
    from tools.image_generation_tool import _handle_image_generate
    from tui_gateway.methods_images import _image_to_data_url
    result = json.loads(_handle_image_generate({"prompt": prompt, "aspect_ratio": shape}))
    if not isinstance(result, dict) or not result.get("success"):
        why = result.get("error") if isinstance(result, dict) else None
        return None, str(why or "Hermes couldn't make that picture")[:300]
    ref = str(result.get("image") or "")
    url = _image_to_data_url(ref, MAX_BYTES) if ref else None
    if not url or "," not in url:
        return None, "the picture was made, but couldn't be fetched"
    return base64.b64decode(url.split(",", 1)[1]), None


def _records(folder: str) -> list[dict]:
    out = []
    with contextlib.suppress(OSError):
        for name in os.listdir(folder):
            if not name.endswith(".json") or not _ID.match(name[:-5]):
                continue
            with contextlib.suppress(Exception):
                with open(os.path.join(folder, name), encoding="utf-8") as f:
                    r = json.load(f)
                if isinstance(r, dict) and os.path.isfile(os.path.join(folder, r["file"])):
                    out.append(r)
    return sorted(out, key=lambda r: r.get("created_at", 0), reverse=True)


def _public(r: dict) -> dict:
    return {k: r.get(k) for k in ("id", "prompt", "shape", "mime", "created_at", "bytes")}


def make_image(params, folder: str, available=_hermes_available, generate=_hermes_generate) -> dict:
    """``{prompt, shape?}`` → ``{picture}``, or ``{error}``."""
    p = params if isinstance(params, dict) else {}
    prompt, shape = p.get("prompt"), p.get("shape", "square")
    if set(p) - {"prompt", "shape"} or not isinstance(prompt, str) or not prompt.strip() or len(prompt) > MAX_PROMPT \
            or shape not in SHAPES:
        return {"error": f"make_image takes a prompt (up to {MAX_PROMPT} characters) and a shape: " + ", ".join(SHAPES)}
    if not available():
        return {"error": "Hermes has no image backend set up yet (hermes tools turns one on)"}
    try:
        data, why = generate(prompt.strip(), shape)
    except Exception:
        return {"error": "Hermes couldn't make that picture"}
    if data is None:
        return {"error": why or "Hermes couldn't make that picture"}
    mime = _sniff(data)
    if mime is None or len(data) > MAX_BYTES:
        return {"error": "the picture Hermes made isn't one the phone can show"}
    os.makedirs(folder, mode=0o700, exist_ok=True)
    pid = "p_" + secrets.token_hex(8)
    record = {"id": pid, "prompt": prompt.strip(), "shape": shape, "mime": mime, "created_at": time.time(),
              "bytes": len(data), "file": f"{pid}.{_EXT[mime]}"}
    with open(os.path.join(folder, record["file"]), "wb") as f:
        f.write(data)
    fd, tmp = tempfile.mkstemp(dir=folder, suffix=".tmp")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(record, f)
    os.replace(tmp, os.path.join(folder, pid + ".json"))
    for old in _records(folder)[MAX_PICTURES:]:
        _remove(folder, old)
    return {"picture": _public(record)}


def pictures(params, folder: str, available=_hermes_available) -> dict:
    """``{}`` → ``{available, pictures}``, newest first."""
    if params not in (None, {}):
        return {"error": "pictures takes no parameters"}
    return {"available": available(), "pictures": [_public(r) for r in _records(folder)]}


def _find(params, folder: str) -> dict | None:
    p = params if isinstance(params, dict) else {}
    pid = p.get("id")
    if set(p) != {"id"} or not isinstance(pid, str) or not _ID.match(pid):
        return None
    return next((r for r in _records(folder) if r.get("id") == pid), None)


def picture(params, folder: str) -> dict:
    """``{id}`` → ``{picture, data}`` (base64)."""
    r = _find(params, folder)
    if r is None:
        return {"error": "there's no such picture"}
    with open(os.path.join(folder, r["file"]), "rb") as f:
        return {"picture": _public(r), "data": base64.b64encode(f.read()).decode("ascii")}


def _remove(folder: str, r: dict) -> None:
    for name in (r["id"] + ".json", r.get("file") or ""):
        if name:
            with contextlib.suppress(OSError):
                os.remove(os.path.join(folder, name))


def delete_picture(params, folder: str) -> dict:
    """``{id}`` → ``{deleted: true}``."""
    r = _find(params, folder)
    if r is None:
        return {"error": "there's no such picture"}
    _remove(folder, r)
    return {"deleted": True}
