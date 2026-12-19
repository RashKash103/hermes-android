"""Hermes Android: tells the bridge what needs the phone, by ID only.

The bridge is a client of this gateway. When a thread opens a prompt a person answers (approval,
question, sudo, secret), when that prompt settles, and when a turn ends, this plugin broadcasts
``plugin.hermes-android.<event>`` with session and prompt IDs. It never sends a command, a question,
an answer or any message text: the bridge fetches what a notification shows over its own
authenticated connection, and push payloads carry IDs only.

``plugin.hermes-android.prompts`` lists the prompts open now, so a bridge that (re)connects starts
from the right state. Nothing here can answer or change a prompt.
"""
from __future__ import annotations

import logging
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


def register(ctx) -> None:
    ctx.register_hook("on_session_prompt", on_prompt)
    ctx.register_hook("on_session_prompt_settled", on_prompt_settled)
    ctx.register_hook("on_session_end", on_turn_end)
    ctx.register_rpc("prompts", list_prompts)
