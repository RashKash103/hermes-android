"""``plugin.hermes-android.preview_file``: the file a reply's ``::preview{file="…"}`` names, for the app.

Hermes Desktop draws that directive by reading the file off its own disk; the app is on a phone,
so it asks the plugin. What it can read is narrow, the same place Desktop draws live unasked and
Hermes' own scratch folder (``TMPDIR``, where skills write their output):

- a file under the agent's working directory (``terminal.cwd``) or ``$HERMES_HOME/cache/scratch``,
  after symlinks resolve: nothing above them, so nothing of Hermes' own config or keys;
- an HTML page (``.html``/``.htm``) as text, or a PNG, JPEG, GIF or WebP picture (checked by its
  bytes) as base64: nothing else, whatever its name;
- at most 2 MB.

A relative path is taken from the working directory, as Desktop resolves it. Read-only.
"""
from __future__ import annotations

import base64
import os

MAX_BYTES = 2_000_000
_HTML = (".html", ".htm")
_PICTURES = (
    (b"\x89PNG\r\n\x1a\n", "image/png"),
    (b"\xff\xd8\xff", "image/jpeg"),
    (b"GIF87a", "image/gif"),
    (b"GIF89a", "image/gif"),
)


def _picture(data: bytes) -> str | None:
    for magic, mime in _PICTURES:
        if data.startswith(magic):
            return mime
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    return None


def roots() -> list[str]:
    """Where a preview may come from: the working directory and Hermes' scratch folder, resolved."""
    out = []
    try:
        from agent.runtime_cwd import scope_terminal_cwd
        cwd = scope_terminal_cwd()
    except Exception:  # noqa: BLE001 - outside Hermes (tests)
        cwd = os.environ.get("TERMINAL_CWD", "")
    try:
        from hermes_constants import get_hermes_home
        home = str(get_hermes_home())
    except Exception:  # noqa: BLE001
        home = os.environ.get("HERMES_HOME", "")
    for raw in (cwd, os.path.join(home, "cache", "scratch") if home else ""):
        if raw and os.path.isdir(raw):
            real = os.path.realpath(raw)
            if real != "/" and real not in out:
                out.append(real)
    return out


def preview_file(params=None, allowed=None, **_ignored) -> dict:
    """``{path}`` → ``{name, kind: "html", text}`` or ``{name, kind: "image", mime, data_base64}``,
    or ``{error}`` saying why not."""
    p = params if isinstance(params, dict) else {}
    raw = p.get("path")
    if not isinstance(raw, str) or not raw.strip() or len(raw) > 4096 or "\x00" in raw:
        return {"error": "Say which file."}
    raw = raw.strip().strip("`")
    if raw.startswith("file://"):
        raw = raw[len("file://"):]
    places = roots() if allowed is None else [os.path.realpath(a) for a in allowed]
    if not places:
        return {"error": "Hermes has no working folder to show files from."}
    path = raw if os.path.isabs(raw) else os.path.join(places[0], raw)
    real = os.path.realpath(path)
    if not any(real == r or real.startswith(r + os.sep) for r in places):
        return {"error": "That file isn't in Hermes' working folder, so the app doesn't open it."}
    name = os.path.basename(real)
    try:
        if not os.path.isfile(real):
            return {"error": f"{name} isn't there any more."}
        if os.path.getsize(real) > MAX_BYTES:
            return {"error": f"{name} is over 2 MB."}
        with open(real, "rb") as f:
            data = f.read(MAX_BYTES + 1)
    except OSError:
        return {"error": f"Couldn't read {name}."}
    if real.lower().endswith(_HTML):
        return {"name": name, "kind": "html", "text": data.decode("utf-8", "replace")}
    mime = _picture(data)
    if mime:
        return {"name": name, "kind": "image", "mime": mime, "data_base64": base64.b64encode(data).decode("ascii")}
    return {"error": f"The app shows pages and pictures; {name} is neither."}
