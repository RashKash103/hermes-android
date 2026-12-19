"""Hermes Android: tells the bridge what needs the phone, by ID only.

The bridge is a client of this gateway. When a thread opens a prompt a person answers (approval,
question, sudo, secret), when that prompt settles, and when a turn ends, this plugin broadcasts
``plugin.hermes-android.<event>`` with session and prompt IDs. It never sends a command, a question,
an answer or any message text: the bridge fetches what a notification shows over its own
authenticated connection, and push payloads carry IDs only.

``plugin.hermes-android.prompts`` lists the prompts open now, so a bridge that (re)connects starts
from the right state. Nothing here can answer or change a prompt.

``plugin.hermes-android.transcribe`` turns a voice note recorded on the phone into text with
Hermes' own speech-to-text (``stt.provider``), as Matrix voice messages are. It takes the audio's
bytes, never a path, writes them to a private temporary file, deletes it after, and returns only
the text: the phone then sends that as a message the usual way.
"""
from __future__ import annotations

import base64
import binascii
import logging
import os
import tempfile
import threading
import time

logger = logging.getLogger(__name__)

PLUGIN_ID = "hermes-android"
#: A prompt open longer than this is dropped from the list even if no settle arrived.
MAX_AGE_S = 7 * 24 * 3600
MAX_OPEN = 512

_lock = threading.Lock()
_open: dict[str, dict] = {}


def _ident(value) -> str | None:
    return value if isinstance(value, str) and 0 < len(value) <= 256 else None


def _broadcast(event: str, payload: dict) -> None:
    try:
        from hermes_cli.plugin_events import broadcast_plugin_event
        broadcast_plugin_event(PLUGIN_ID, event, payload)
    except Exception:  # an observer never affects the prompt or the turn
        logger.warning("hermes-android: broadcast %s failed", event, exc_info=True)


def _prune(now: float) -> None:
    for key in [k for k, v in _open.items() if now - v["opened_at"] > MAX_AGE_S]:
        del _open[key]
    while len(_open) > MAX_OPEN:
        del _open[min(_open, key=lambda k: _open[k]["opened_at"])]


def on_prompt(session_id=None, kind=None, prompt_id=None, execution_generation=None, **_ignored) -> None:
    """``on_session_prompt``. Its ``params`` (redacted prompt text) is deliberately not read."""
    sid, pid, kind = _ident(session_id), _ident(prompt_id), _ident(kind)
    if not (sid and pid and kind):
        return
    entry = {
        "session_id": sid,
        "prompt_id": pid,
        "kind": kind,
        "execution_generation": execution_generation if isinstance(execution_generation, int) else 0,
        "opened_at": time.time(),
    }
    with _lock:
        _open[pid] = entry
        _prune(entry["opened_at"])
    _broadcast("prompt.opened", entry)


def on_prompt_settled(session_id=None, prompt_id=None, **_ignored) -> None:
    pid = _ident(prompt_id)
    if not pid:
        return
    with _lock:
        _open.pop(pid, None)
    _broadcast("prompt.settled", {"session_id": _ident(session_id), "prompt_id": pid})


def on_turn_end(session_id=None, turn_id=None, completed=False, failed=False, interrupted=False,
                platform=None, **_ignored) -> None:
    """``on_session_end`` fires once per turn. A stopped turn is the user's own doing: no notice."""
    sid = _ident(session_id)
    if not sid or interrupted:
        return
    _broadcast("turn.ended", {
        "session_id": sid,
        "turn_id": _ident(turn_id),
        "outcome": "error" if failed else "done",
        "platform": _ident(platform),
    })


def list_prompts(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.prompts``: the prompts open now, oldest first."""
    with _lock:
        _prune(time.time())
        items = sorted(_open.values(), key=lambda v: v["opened_at"])
    return {"prompts": [dict(v) for v in items]}


#: About ten minutes of speech at the phone's 32 kb/s AAC; Hermes' providers cap uploads near 25 MB.
MAX_AUDIO_BYTES = 8 << 20
AUDIO_EXTS = {"m4a", "mp4", "aac", "ogg", "oga", "opus", "webm", "mp3", "wav", "flac"}


def transcribe(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.transcribe`` ``{audio_base64, ext}`` -> ``{text}`` or ``{error}``."""
    params = params if isinstance(params, dict) else {}
    ext = params.get("ext")
    raw = params.get("audio_base64")
    if not isinstance(ext, str) or ext.lower().lstrip(".") not in AUDIO_EXTS:
        return {"error": "unsupported audio type"}
    if not isinstance(raw, str) or not raw or len(raw) > (MAX_AUDIO_BYTES * 4) // 3 + 4:
        return {"error": "audio is missing or too long"}
    try:
        audio = base64.b64decode(raw, validate=True)
    except (binascii.Error, ValueError):
        return {"error": "audio is not base64"}
    if not audio or len(audio) > MAX_AUDIO_BYTES:
        return {"error": "audio is missing or too long"}
    try:
        from speech.transcription.transcriber import transcribe_audio
    except Exception:
        return {"error": "this Hermes has no speech-to-text"}
    fd, path = tempfile.mkstemp(prefix="hermes-android-voice-", suffix="." + ext.lower().lstrip("."))
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(audio)
        result = transcribe_audio(path, source="hermes-android")
    except Exception:
        logger.warning("hermes-android: transcription failed", exc_info=True)
        return {"error": "transcription failed"}
    finally:
        try:
            os.unlink(path)
        except OSError:
            pass
    if not isinstance(result, dict) or not result.get("success"):
        why = result.get("error") if isinstance(result, dict) else None
        return {"error": why if isinstance(why, str) and why else "transcription failed"}
    text = result.get("transcript")
    return {"text": text.strip() if isinstance(text, str) else ""}


def register(ctx) -> None:
    ctx.register_hook("on_session_prompt", on_prompt)
    ctx.register_hook("on_session_prompt_settled", on_prompt_settled)
    ctx.register_hook("on_session_end", on_turn_end)
    ctx.register_rpc("prompts", list_prompts)
    ctx.register_rpc("transcribe", transcribe)
