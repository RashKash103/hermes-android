"""The phone's own abilities as Hermes tools (docs/device.md, "Phone tools").

A tool here asks this plugin's "desktop half" with ``ctx.request_client``: Hermes sends the thread's
viewers ``plugin.request {plugin, name, payload}`` one at a time (gateway/session_plugin_rpc.py), and
the Android app showing the thread answers it, after asking its user. Desktop and terminal viewers
have no such half and pass it on. The answer is data for the model, never an approval: the bridge
lets the app answer only these names, in their shape (bridge/internal/proxy/phonetools.go).

With no app showing the thread (a routine runs on its own), the ask waits here instead: the plugin
tells the bridge its id (``phone.ask``, an id only), the bridge pushes that id to the phones, and a
phone reads the ask and answers it through the bridge (``phone_ask`` / ``phone_answer``), after the
user's Allow on a notification, or at once for an ability it doesn't ask about.
"""

from __future__ import annotations

import base64
import binascii
import json
import os
import re
import secrets
import threading
import time
from datetime import datetime

# The phone asks its user and may wait on biometrics, so give it time; Hermes allows up to 600 s.
TIMEOUT_S = 180.0
# A routine's ask waits this long for a phone in the background; the notification goes then too.
BACKGROUND_TIMEOUT_S = 600.0
# request_client fails at once when no app shows the thread; one that took longer was the user's.
_NO_VIEWER_S = 5.0
MAX_WAITING = 32
MAX_PHOTO_BYTES = 12 << 20
_PHOTO_MIME = {"image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp"}
_ASK_ID = re.compile(r"^[a-f0-9]{16}$")

_WHY = {"type": "string", "description": "One short line the phone shows the user: what this is for."}

LOCATION_SCHEMA = {
    "name": "phone_location",
    "description": (
        "Ask the user's phone, the Hermes Android app, where it is now. The phone asks the user first "
        "unless they chose otherwise, and they may say no. Call it only when where they are matters to what "
        "they asked (what's nearby, the weather there, how to get somewhere, whether they're home), never "
        "just in case. Works from routines too: the phone is woken in the background. Returns latitude, "
        "longitude, accuracy_m (the fix's radius in metres), age_s (how old the fix is), a street address "
        "when the phone can tell, and place: the name of the user's own saved place it's in (such as "
        "\"Home\"), if any."
    ),
    "parameters": {"type": "object", "properties": {"why": _WHY}, "required": ["why"]},
}

ALARM_SCHEMA = {
    "name": "phone_set_alarm",
    "description": (
        "Set an alarm in the Clock app on the user's phone, at the next time the clock shows hour:minute "
        "(today if that's still ahead, else tomorrow). The phone may ask the user first. Works from routines "
        "too. Returns the time set and whether it went into the Clock app or, when Android didn't allow "
        "that in the background, into a notification the user taps to set it."
    ),
    "parameters": {
        "type": "object",
        "properties": {
            "hour": {"type": "integer", "minimum": 0, "maximum": 23, "description": "0-23, the phone's local time."},
            "minute": {"type": "integer", "minimum": 0, "maximum": 59},
            "label": {"type": "string", "description": "What the alarm is for, a few words."},
            "why": _WHY,
        },
        "required": ["hour", "minute", "label"],
    },
}

CALENDAR_EVENTS_SCHEMA = {
    "name": "phone_calendar_events",
    "description": (
        "Read the events in the calendars on the user's phone (every account synced to it) between two "
        "times. The phone may ask the user first. Times are ISO 8601; without an offset they're the "
        "phone's local time. Returns events with title, start, end, all_day, location and calendar."
    ),
    "parameters": {
        "type": "object",
        "properties": {
            "start": {"type": "string", "description": "From, e.g. 2026-12-23T00:00."},
            "end": {"type": "string", "description": "To, e.g. 2026-12-24T00:00. At most 62 days after start."},
            "why": _WHY,
        },
        "required": ["start", "end"],
    },
}

ADD_CALENDAR_EVENT_SCHEMA = {
    "name": "phone_add_calendar_event",
    "description": (
        "Add an event to the user's main calendar on their phone. The phone may ask the user first. Times are "
        "ISO 8601 (local time without an offset); for an all-day event give dates and all_day true."
    ),
    "parameters": {
        "type": "object",
        "properties": {
            "title": {"type": "string"},
            "start": {"type": "string"},
            "end": {"type": "string"},
            "all_day": {"type": "boolean"},
            "location": {"type": "string"},
            "notes": {"type": "string"},
            "why": _WHY,
        },
        "required": ["title", "start", "end"],
    },
}

PHOTO_SCHEMA = {
    "name": "phone_photo",
    "description": (
        "Ask the user to pick a photo from their phone's gallery and send it to you. Only while the Hermes "
        "app is open on this thread, since they choose it there. Returns the picture's path; then load it "
        "with vision_analyze to see it."
    ),
    "parameters": {"type": "object", "properties": {"why": _WHY}, "required": ["why"]},
}

TASKER_TASKS_SCHEMA = {
    "name": "phone_tasker_tasks",
    "description": (
        "List the Tasker tasks the user lets you run on their phone, each with what it does and the inputs it "
        "takes, in the user's own words. Tasker automates the phone (settings, apps, smart home, texts...), "
        "so these can do what no other tool here can. Call it before phone_tasker_run when you don't "
        "know the names. Works from routines too."
    ),
    "parameters": {"type": "object", "properties": {"why": _WHY}, "required": []},
}

TASKER_RUN_SCHEMA = {
    "name": "phone_tasker_run",
    "description": (
        "Run one of the Tasker tasks the user allowed (see phone_tasker_tasks) on their phone, with inputs "
        "if it takes any. The phone may ask the user first. Returns whether the task answered (it can end by "
        "sending you its result as output) and that output. Works from routines too."
    ),
    "parameters": {
        "type": "object",
        "properties": {
            "task": {"type": "string", "description": "The task's name, exactly as phone_tasker_tasks gives it."},
            "inputs": {
                "type": "object",
                "description": "The task's inputs by name, as text: at most 10, the names it lists.",
                "additionalProperties": {"type": "string"},
            },
            "why": _WHY,
        },
        "required": ["task"],
    },
}

SCHEMAS = {
    "location": LOCATION_SCHEMA,
    "alarm": ALARM_SCHEMA,
    "calendar_events": CALENDAR_EVENTS_SCHEMA,
    "add_calendar_event": ADD_CALENDAR_EVENT_SCHEMA,
    "photo": PHOTO_SCHEMA,
    "tasker_tasks": TASKER_TASKS_SCHEMA,
    "tasker_run": TASKER_RUN_SCHEMA,
}

# Abilities a phone can do with nobody looking at it: a photo needs the user to choose it.
BACKGROUND = {"location", "alarm", "calendar_events", "add_calendar_event", "tasker_tasks", "tasker_run"}

MAX_TASKER_INPUTS = 10
_INPUT_NAME = re.compile(r"^[a-z](?:[a-z0-9_]{0,30}[a-z0-9])?$")


def _text(args, key, limit):
    v = args.get(key) if isinstance(args, dict) else None
    return v.strip()[:limit] if isinstance(v, str) else ""


def _int(args, key, lo, hi):
    v = args.get(key) if isinstance(args, dict) else None
    if isinstance(v, bool) or not isinstance(v, int) or not lo <= v <= hi:
        return None
    return v


def _when(s):
    """An ISO 8601 time or date the phone can read, or None."""
    if not isinstance(s, str) or not s or len(s) > 40:
        return None
    try:
        datetime.fromisoformat(s)
    except ValueError:
        return None
    return s


def payload(name: str, args) -> tuple[dict | None, str]:
    """What the phone is asked for ``name``, or None and why the call is wrong."""
    why = _text(args, "why", 200)
    if name in ("location", "photo"):
        return {"why": why}, ""
    if name == "alarm":
        hour, minute = _int(args, "hour", 0, 23), _int(args, "minute", 0, 59)
        if hour is None or minute is None:
            return None, "hour must be 0-23 and minute 0-59"
        return {"hour": hour, "minute": minute, "label": _text(args, "label", 80) or "Hermes", "why": why}, ""
    if name == "calendar_events":
        start, end = _when(args.get("start") if isinstance(args, dict) else None), _when(args.get("end") if isinstance(args, dict) else None)
        if start is None or end is None:
            return None, "start and end must be ISO 8601 times"
        return {"start": start, "end": end, "why": why}, ""
    if name == "add_calendar_event":
        title = _text(args, "title", 200)
        start, end = _when(args.get("start") if isinstance(args, dict) else None), _when(args.get("end") if isinstance(args, dict) else None)
        if not title or start is None or end is None:
            return None, "an event needs a title, and start and end as ISO 8601 times"
        out = {"title": title, "start": start, "end": end, "all_day": bool(args.get("all_day") is True), "why": why}
        for key, limit in (("location", 200), ("notes", 2000)):
            if (v := _text(args, key, limit)):
                out[key] = v
        return out, ""
    if name == "tasker_tasks":
        return {"why": why}, ""
    if name == "tasker_run":
        task = _text(args, "task", 100)
        if not task:
            return None, "name the task, as phone_tasker_tasks gives it"
        raw = args.get("inputs") if isinstance(args, dict) else None
        inputs = {}
        if raw is not None:
            if not isinstance(raw, dict) or len(raw) > MAX_TASKER_INPUTS:
                return None, f"inputs is an object of at most {MAX_TASKER_INPUTS} texts"
            for k, v in raw.items():
                if not isinstance(k, str) or not _INPUT_NAME.match(k.lower()) or not isinstance(v, (str, int, float)) or isinstance(v, bool):
                    return None, "each input is a name (letters, digits, _) and a text"
                inputs[k.lower()] = str(v)[:1000]
        return {"task": task, "inputs": inputs, "why": why}, ""
    return None, "no such phone ability"


def _num(v):
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def _str(v, limit):
    return v.strip()[:limit] if isinstance(v, str) and v.strip() else None


def result(name: str, value, photos_dir: str | None = None) -> dict | None:
    """The phone's answer as the tool gives it to the model, or None for one not in its shape."""
    if not isinstance(value, dict):
        return None
    if name == "location":
        lat, lon = value.get("latitude"), value.get("longitude")
        if not _num(lat) or not _num(lon) or not (-90 <= lat <= 90 and -180 <= lon <= 180):
            return None
        out = {"latitude": round(float(lat), 6), "longitude": round(float(lon), 6)}
        for key in ("accuracy_m", "age_s"):
            if _num(v := value.get(key)) and v >= 0:
                out[key] = round(float(v))
        for key, limit in (("address", 300), ("place", 80)):
            if (s := _str(value.get(key), limit)):
                out[key] = s
        return out
    if name == "alarm":
        t, where = _str(value.get("time"), 10), value.get("set_in")
        if not t or where not in ("clock", "notification"):
            return None
        out = {"time": t, "label": _str(value.get("label"), 80) or "", "set_in": where}
        if where == "notification":
            out["note"] = "Android didn't let the app set it in the background: the user has a notification to tap to set it."
        return out
    if name == "calendar_events":
        events = value.get("events")
        if not isinstance(events, list):
            return None
        out = []
        for e in events[:200]:
            if not isinstance(e, dict) or not (title := _str(e.get("title"), 200)) and not _str(e.get("start"), 40):
                continue
            row = {"title": title or "(no title)", "start": _str(e.get("start"), 40), "end": _str(e.get("end"), 40),
                   "all_day": e.get("all_day") is True}
            for key in ("location", "calendar"):
                if (s := _str(e.get(key), 200)):
                    row[key] = s
            out.append(row)
        return {"events": out}
    if name == "add_calendar_event":
        if not (title := _str(value.get("title"), 200)):
            return None
        return {"added": True, "title": title, "start": _str(value.get("start"), 40), "end": _str(value.get("end"), 40),
                "calendar": _str(value.get("calendar"), 200)}
    if name == "photo":
        mime, data = value.get("mime"), value.get("data_base64")
        if mime not in _PHOTO_MIME or not isinstance(data, str) or not photos_dir:
            return None
        try:
            raw = base64.b64decode(data, validate=True)
        except (binascii.Error, ValueError):
            return None
        if not raw or len(raw) > MAX_PHOTO_BYTES:
            return None
        os.makedirs(photos_dir, exist_ok=True)
        path = os.path.join(photos_dir, f"{time.strftime('%Y%m%d-%H%M%S')}-{secrets.token_hex(3)}{_PHOTO_MIME[mime]}")
        with open(path, "wb") as f:
            f.write(raw)
        return {"path": path, "mime": mime, "bytes": len(raw), "next": "Call vision_analyze on path to see it."}
    if name == "tasker_tasks":
        tasks = value.get("tasks")
        if not isinstance(tasks, list):
            return None
        out = []
        for t in tasks[:100]:
            if isinstance(t, dict) and (n := _str(t.get("name"), 100)):
                out.append({"name": n, "about": _str(t.get("about"), 500) or ""})
        if not out:
            return {"tasks": [], "note": "The user hasn't allowed any Tasker tasks yet (Settings > Hermes on this phone > Tasker)."}
        return {"tasks": out}
    if name == "tasker_run":
        if not (task := _str(value.get("task"), 100)) or not isinstance(value.get("finished"), bool):
            return None
        out = {"task": task, "finished": value["finished"]}
        if (o := _str(value.get("output"), 4000)):
            out["output"] = o
        if not value["finished"]:
            out["note"] = "Tasker started the task; it didn't send a result back (it has no Answer Hermes action, or it took over a minute)."
        return out
    return None


class Waiting:
    """Asks a routine made with no app showing its thread, until a phone answers or time runs out."""

    def __init__(self, announce, clock=time.monotonic):
        self._announce, self._clock = announce, clock
        self._lock = threading.Lock()
        self._asks: dict[str, dict] = {}

    def ask(self, name: str, body: dict, session_id: str, timeout: float = BACKGROUND_TIMEOUT_S):
        """Blocks until an answer ({"ok", "value"|"error"}), or None on no answer."""
        ask_id = secrets.token_hex(8)
        record = {"id": ask_id, "name": name, "payload": body, "session_id": session_id,
                  "expires_in_s": int(timeout), "_deadline": self._clock() + timeout,
                  "_done": threading.Event(), "_answer": None}
        with self._lock:
            self._drop_expired()
            if len(self._asks) >= MAX_WAITING:
                return {"ok": False, "error": "Too many asks are waiting on the phone."}
            self._asks[ask_id] = record
        try:
            self._announce(ask_id)
            record["_done"].wait(timeout)
        finally:
            with self._lock:
                self._asks.pop(ask_id, None)
        return record["_answer"]

    def describe(self, ask_id) -> dict | None:
        """``phone_ask``: one waiting ask, as the phone reads it."""
        if not isinstance(ask_id, str) or not _ASK_ID.match(ask_id):
            return None
        with self._lock:
            r = self._asks.get(ask_id)
            if r is None or r["_deadline"] <= self._clock():
                return None
            return {"id": r["id"], "name": r["name"], "payload": r["payload"], "session_id": r["session_id"],
                    "expires_in_s": max(1, int(r["_deadline"] - self._clock()))}

    def answer(self, ask_id, answer) -> bool:
        """``phone_answer``: settles a waiting ask once; False if it's gone or the answer is no answer."""
        if not isinstance(ask_id, str) or not _ASK_ID.match(ask_id) or not isinstance(answer, dict):
            return False
        ok = answer.get("ok")
        if ok is True:
            if "value" not in answer:
                return False
            settled = {"ok": True, "value": answer["value"]}
        elif ok is False:
            err = answer.get("error")
            if not isinstance(err, str) or not err.strip():
                return False
            settled = {"ok": False, "error": err.strip()[:500]}
        else:
            return False
        with self._lock:
            r = self._asks.pop(ask_id, None)
        if r is None:
            return False
        r["_answer"] = settled
        r["_done"].set()
        return True

    def _drop_expired(self):
        now = self._clock()
        for k in [k for k, r in self._asks.items() if r["_deadline"] <= now]:
            self._asks.pop(k)["_done"].set()


def call(ctx, waiting: Waiting | None, name: str, args, session_id, photos_dir: str | None = None) -> str:
    """A phone tool: asks the phone showing the thread, or, with none, a phone in the background."""
    body, wrong = payload(name, args)
    if body is None:
        return json.dumps({"error": wrong})
    if not isinstance(session_id, str) or not session_id:
        return json.dumps({"error": "This call isn't in a thread the phone can see."})
    started = time.monotonic()
    try:
        if ctx is None:
            raise LookupError("no plugin context")
        value = ctx.request_client(session_id, name, body, timeout=TIMEOUT_S)
    except Exception as e:  # PluginClientRequestError: declined, no app open on it, or out of time
        unanswered = getattr(e, "reason", None) == "unanswered" or isinstance(e, LookupError)
        if not unanswered or time.monotonic() - started > _NO_VIEWER_S:
            return json.dumps({"error": _why_not(str(e))})
        if waiting is None or name not in BACKGROUND:
            return json.dumps({"error": "The Hermes app isn't open on this thread, and this needs the user there. Ask them to open it."})
        answer = waiting.ask(name, body, session_id)
        if answer is None:
            return json.dumps({"error": "No phone answered in time: it may be off or offline, or the user didn't answer its notification."})
        if not answer.get("ok"):
            return json.dumps({"error": answer.get("error") or "The phone said no."})
        value = answer.get("value")
    out = result(name, value, photos_dir)
    if out is None:
        return json.dumps({"error": "The phone's answer wasn't in the expected shape."})
    return json.dumps(out)


def location(ctx, args, session_id) -> str:
    """Kept for callers of the first version: ``call`` for location, with no background route."""
    return call(ctx, None, "location", args, session_id)


def _why_not(message: str) -> str:
    if message.startswith("No Hermes window"):
        return ("No phone answered: the Hermes app isn't open on this thread, or the user didn't answer in time. "
                "Ask the user instead.")
    return (message or "The phone said no.")[:300]
