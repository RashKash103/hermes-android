"""Temporary threads (docs/temporary.md): threads the user keeps nothing from.

Hermes v1.0.8 has no such thread of its own: memory can only be switched off for the whole server
(``memory.memory_enabled``), and the per-session ``ignore_rules`` (agent_factory.py) also drops the
user's SOUL.md and context files. So the app marks a thread temporary here as it starts, and this:

- blocks the tools that keep something past the thread, ``memory`` (tools/memory_tool.py) and
  ``skill_manage`` (tools/skill_manager_tool.py), in a ``pre_tool_call`` hook. That covers the
  background review too, which runs as a fork sharing the thread's session_id
  (agent/background_review.py) and writes through the same tools;
- deletes the thread when the app says the user left it, retrying while a turn still holds it, and
  any temporary thread left idle for a day, in case the phone never got to say.

Deleting it takes it out of session_search, Hermes' search of past threads.
"""

from __future__ import annotations

import json
import os
import threading
import time
from typing import Callable

#: Hermes' tools that keep something after the thread: saved memories and skills.
BLOCKED_TOOLS = frozenset({"memory", "skill_manage"})

BLOCK_MESSAGE = (
    "Not saved: this is a temporary thread, and the user asked that nothing from it be kept, so "
    "memories and skills can't be saved here. Carry on without saving; don't try again."
)

#: A temporary thread nobody said was left, deleted after this long without a turn.
IDLE_S = 24 * 3600

#: How many temporary threads are kept track of at once.
MAX_THREADS = 200


class Temporary:
    """The temporary threads, kept in a JSON file at ``path``: ``{session_id: {since, last, ending}}``.

    ``delete(session_id)`` deletes a thread as delete_session does: ``{"deleted": id}``, or an error
    with ``reason`` ``not_found`` (already gone), ``still_open`` (a turn holds it) or none."""

    def __init__(self, path: str, delete: Callable[[str], dict], clock: Callable[[], float] = time.time):
        self._path = path
        self._delete = delete
        self._clock = clock
        self._lock = threading.Lock()
        self._threads: dict[str, dict] | None = None

    def _all(self) -> dict[str, dict]:
        """The threads, read once: a pre_tool_call hook runs on every tool call."""
        if self._threads is None:
            try:
                with open(self._path, encoding="utf-8") as f:
                    raw = json.load(f)
                self._threads = {k: v for k, v in raw.items() if isinstance(k, str) and isinstance(v, dict)}
            except (OSError, ValueError, AttributeError):
                self._threads = {}
        return self._threads

    def _save(self) -> None:
        os.makedirs(os.path.dirname(self._path), exist_ok=True)
        tmp = self._path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(self._threads or {}, f)
        os.replace(tmp, self._path)

    def is_temporary(self, *session_ids) -> bool:
        with self._lock:
            threads = self._all()
            return any(isinstance(s, str) and s in threads for s in session_ids)

    def mark(self, session_id: str) -> dict:
        with self._lock:
            threads = self._all()
            if session_id not in threads and len(threads) >= MAX_THREADS:
                return {"error": "Too many temporary threads are open. Leave some first."}
            now = self._clock()
            threads.setdefault(session_id, {"since": now, "ending": False})["last"] = now
            self._save()
        return {"temporary": session_id}

    def touch(self, session_id) -> None:
        """A turn ended in it: the day's wait starts again."""
        with self._lock:
            entry = self._all().get(session_id) if isinstance(session_id, str) else None
            if entry is not None:
                entry["last"] = self._clock()
                self._save()

    def end(self, session_id: str) -> dict:
        """The user left it: deleted now, or as soon as Hermes lets go of it."""
        with self._lock:
            entry = self._all().get(session_id)
            if entry is None:
                return {"error": "That isn't a temporary thread.", "reason": "not_temporary"}
            entry["ending"] = True
            self._save()
        return {"deleted": session_id} if self._try(session_id) else {"pending": session_id}

    def _try(self, session_id: str) -> bool:
        """Deletes it; True once it's gone, when it's forgotten here too."""
        result = self._delete(session_id)
        gone = "deleted" in result or result.get("reason") == "not_found"
        if gone:
            with self._lock:
                if self._all().pop(session_id, None) is not None:
                    self._save()
        return gone

    def sweep(self) -> None:
        """Deletes the threads the user left, and those idle for a day."""
        now = self._clock()
        with self._lock:
            due = [sid for sid, e in self._all().items()
                   if e.get("ending") or now - float(e.get("last") or e.get("since") or 0) > IDLE_S]
        for sid in due:
            try:
                self._try(sid)
            except Exception:  # One that fails waits for the next sweep.
                pass

    def pre_tool_call(self, tool_name=None, session_id=None, conversation_id=None, **_ignored):
        """Hermes' pre_tool_call hook: blocks saving a memory or skill in a temporary thread."""
        if tool_name in BLOCKED_TOOLS and self.is_temporary(session_id, conversation_id):
            return {"action": "block", "message": BLOCK_MESSAGE}
        return None


def start_sweeping(temporary: Temporary, every_s: float = 120.0) -> threading.Thread:
    """Sweeps every ``every_s`` seconds, on a daemon thread, for as long as Hermes runs."""
    def loop():
        while True:
            time.sleep(every_s)
            try:
                temporary.sweep()
            except Exception:
                pass

    t = threading.Thread(target=loop, name="hermes-android-temporary", daemon=True)
    t.start()
    return t
