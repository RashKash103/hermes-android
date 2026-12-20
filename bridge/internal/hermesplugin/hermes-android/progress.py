"""Progress trackers: a bar a thread shows while Hermes works through something long.

The ``show_progress`` tool makes or updates one: a title, steps, an optional percentage, a status
and a note. Each call changes only what it names, so a tracker can go forward, pause while Hermes
waits on the user, or go back when feedback reopens a step. The app shows it over the thread, can
pin it to the thread list, and (pinned) keeps it on the lock screen.

A tracker is kept as ``<ref>.json`` under the plugin's folder, ``ref`` a hash of its id, so a push
carrying only the ref (never its title) is enough for the bridge to read it. This module is pure
apart from that folder: the plugin passes it in.
"""

from __future__ import annotations

import contextlib
import hashlib
import json
import os
import re
import tempfile
import time

STATUSES = ("running", "paused", "waiting", "done", "cancelled", "failed")
CONCLUDED = frozenset({"done", "cancelled", "failed"})
STEP_STATES = ("done", "active", "pending", "skipped", "failed")
MAX_STEPS = 12
MAX_LABEL = 80
MAX_TITLE = 80
MAX_NOTE = 200
MAX_KEPT = 100
#: How long a finished tracker is still listed, for a pinned card to show how it ended.
CONCLUDED_LISTED_S = 24 * 3600
#: How long a finished tracker is kept at all.
CONCLUDED_KEPT_S = 30 * 24 * 3600

_REF = re.compile(r"^[0-9a-f]{16}$")
_SESSION = re.compile(r"^[A-Za-z0-9_.:-]{1,128}$")

SCHEMA = {
    "name": "show_progress",
    "description": (
        "Show the user a progress tracker in their Hermes Android app: a bar that stays over this thread "
        "while you work through something long (a code change, a migration, a research task), and that "
        "they can pin to watch it from the thread list or their lock screen. Make one with a title and "
        "steps when you start; then call it again with its progress_id as you go, passing only what "
        "changed. 'current' (a step's index from 0) marks the steps before it done, it active, and the "
        "rest pending, so after feedback you can move back. Use status 'waiting' while you need the "
        "user's answer and 'paused' when the work is on hold; 'running' again when you resume. Finish "
        "with status 'done', 'cancelled' or 'failed' and a short note: the bar then folds into a summary. "
        "'hidden': true takes it off the thread without finishing it. Keep labels short; one tracker per "
        "piece of work."
    ),
    "parameters": {
        "type": "object",
        "properties": {
            "progress_id": {"type": "string", "description": "The tracker to update, from an earlier call. Omit to make one."},
            "title": {"type": "string", "description": "What's being done, a few words. Needed to make one."},
            "steps": {
                "type": "array",
                "description": f"The steps, at most {MAX_STEPS}: labels, or objects {{label, state}} with state one of "
                               + ", ".join(STEP_STATES) + ". Replaces the list.",
                "items": {"anyOf": [{"type": "string"}, {"type": "object"}]},
            },
            "current": {"type": "integer", "description": "The index (from 0) of the step under way now."},
            "percent": {"type": "number", "description": "0 to 100, when you can say; otherwise the steps tell."},
            "status": {"type": "string", "enum": list(STATUSES)},
            "note": {"type": "string", "description": "One line on what's happening, or how it ended."},
            "hidden": {"type": "boolean", "description": "True to take it off the thread for now."},
        },
    },
}


def ref_of(progress_id: str) -> str:
    """The hash the app, the bridge and pushes know a tracker by: never its title."""
    return hashlib.sha256(("progress:" + progress_id).encode()).hexdigest()[:16]


def _slug(text: str) -> str:
    slug = "-".join("".join(c if c.isalnum() else " " for c in text.lower()).split())[:40].strip("-")
    return slug or "progress"


def _clean_id(value) -> str | None:
    if not isinstance(value, str):
        return None
    clean = "".join(c for c in value.strip() if c.isalnum() or c in "-_")[:64]
    return clean or None


def _text(value, limit: int) -> str | None:
    if not isinstance(value, str):
        return None
    one = " ".join(value.split())[:limit]
    return one or None


def _steps(value):
    """The steps as [{label, state}], or an error string."""
    if not isinstance(value, list) or not value:
        return "steps must be a non-empty list"
    if len(value) > MAX_STEPS:
        return f"at most {MAX_STEPS} steps"
    out = []
    for s in value:
        if isinstance(s, str):
            label, state = _text(s, MAX_LABEL), "pending"
        elif isinstance(s, dict):
            label, state = _text(s.get("label"), MAX_LABEL), s.get("state", "pending")
        else:
            return "each step is a label or {label, state}"
        if not label:
            return "each step needs a label"
        if state not in STEP_STATES:
            return "a step's state is one of: " + ", ".join(STEP_STATES)
        out.append({"label": label, "state": state})
    return out


def _path(folder: str, ref: str) -> str:
    return os.path.join(folder, ref + ".json")


def read(folder: str, ref: str):
    if not _REF.match(ref or ""):
        return None
    with contextlib.suppress(OSError, ValueError):
        with open(_path(folder, ref), encoding="utf-8") as f:
            record = json.load(f)
        if isinstance(record, dict) and record.get("ref") == ref:
            return record
    return None


def _write(folder: str, record: dict) -> None:
    os.makedirs(folder, mode=0o700, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=folder, suffix=".tmp")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(record, f)
    os.replace(tmp, _path(folder, record["ref"]))


def _all(folder: str) -> list[dict]:
    out = []
    with contextlib.suppress(OSError):
        for name in os.listdir(folder):
            if name.endswith(".json"):
                record = read(folder, name[:-5])
                if record:
                    out.append(record)
    return out


def _prune(folder: str, now: float) -> None:
    records = sorted(_all(folder), key=lambda r: r.get("updated_at") or 0)
    for r in records:
        if r.get("status") in CONCLUDED and now - (r.get("updated_at") or 0) > CONCLUDED_KEPT_S:
            with contextlib.suppress(OSError):
                os.remove(_path(folder, r["ref"]))
    records = sorted(_all(folder), key=lambda r: r.get("updated_at") or 0)
    for r in records[: max(0, len(records) - MAX_KEPT)]:
        with contextlib.suppress(OSError):
            os.remove(_path(folder, r["ref"]))


def show(args, session_id, folder: str, now: float | None = None):
    """The tool: (answer for the model, the record kept or None)."""
    now = time.time() if now is None else now
    args = args if isinstance(args, dict) else {}
    pid = _clean_id(args.get("progress_id"))
    title = _text(args.get("title"), MAX_TITLE)
    if pid is None:
        if not title:
            return {"error": "pass a title to make a tracker, or progress_id to update one"}, None
        pid = _slug(title)
    ref = ref_of(pid)
    record = read(folder, ref)
    if record is None:
        if not title:
            return {"error": f"no tracker {pid!r}; pass a title to make it"}, None
        record = {"id": pid, "ref": ref, "session_id": session_id if isinstance(session_id, str) and _SESSION.match(session_id) else None,
                  "title": title, "status": "running", "steps": [], "percent": None, "note": None, "hidden": False,
                  "version": 0, "started_at": now}
    elif record.get("status") in CONCLUDED and "status" not in args:
        # Starting over under the same id: a finished tracker is made new by a call that sets its status.
        return {"error": f"tracker {pid!r} has finished; pass status 'running' to start it again"}, None
    if title:
        record["title"] = title
    if "steps" in args:
        steps = _steps(args["steps"])
        if isinstance(steps, str):
            return {"error": steps}, None
        record["steps"] = steps
    if "current" in args:
        current = args["current"]
        steps = record["steps"]
        if not isinstance(current, int) or isinstance(current, bool) or not 0 <= current < len(steps):
            return {"error": f"current must be a step's index, 0 to {len(steps) - 1}" if steps else "set steps before current"}, None
        for i, s in enumerate(steps):
            if s["state"] == "skipped":
                continue
            s["state"] = "done" if i < current else "active" if i == current else "pending"
    if "percent" in args:
        p = args["percent"]
        if p is None:
            record["percent"] = None
        elif isinstance(p, (int, float)) and not isinstance(p, bool) and 0 <= p <= 100:
            record["percent"] = round(float(p), 1)
        else:
            return {"error": "percent is a number from 0 to 100"}, None
    if "status" in args:
        status = args["status"]
        if status not in STATUSES:
            return {"error": "status is one of: " + ", ".join(STATUSES)}, None
        record["status"] = status
        if status == "done":
            for s in record["steps"]:
                if s["state"] in ("active", "pending"):
                    s["state"] = "done"
            if record.get("percent") is not None:
                record["percent"] = 100.0
    if "note" in args:
        record["note"] = _text(args["note"], MAX_NOTE)
    if "hidden" in args:
        record["hidden"] = args["hidden"] is True
    if not record["steps"] and record.get("percent") is None and record["status"] not in CONCLUDED:
        return {"error": "give it steps or a percent, so there's something to show"}, None
    record["version"] = int(record.get("version") or 0) + 1
    record["updated_at"] = now
    _write(folder, record)
    _prune(folder, now)
    counted = [st for st in record["steps"] if st["state"] != "skipped"]
    # What the app's card in the transcript shows; the title and counts are the model's own words back.
    answer = {"progress_id": pid, "ref": record["ref"], "title": record["title"], "status": record["status"],
              "steps_done": sum(1 for st in counted if st["state"] == "done"), "steps_total": len(counted),
              "shown": "The user sees it over this thread. Pass progress_id to update it." if record["status"] not in CONCLUDED
              else "It's folded into a summary."}
    return answer, record


def listed(params, folder: str, now: float | None = None) -> dict:
    """``plugin.hermes-android.progress``: one tracker by ref, a thread's, or every current one."""
    now = time.time() if now is None else now
    params = params if isinstance(params, dict) else {}
    ref, session = params.get("ref"), params.get("session_id")
    if ref is not None:
        record = read(folder, ref) if isinstance(ref, str) else None
        return {"trackers": [record] if record else []}
    if session is not None:
        if not isinstance(session, str) or not _SESSION.match(session):
            return {"error": "session_id is a session's id"}
        rows = [r for r in _all(folder) if r.get("session_id") == session]
    else:
        rows = [r for r in _all(folder)
                if r.get("status") not in CONCLUDED or now - (r.get("updated_at") or 0) <= CONCLUDED_LISTED_S]
    rows.sort(key=lambda r: r.get("updated_at") or 0, reverse=True)
    return {"trackers": rows[:MAX_KEPT]}
