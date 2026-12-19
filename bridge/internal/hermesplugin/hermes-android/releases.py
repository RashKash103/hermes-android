"""The release tracker: films, shows, books, games and albums the user follows.

The plugin keeps the list and draws the "Releases" dashboard from it, so the model only adds,
changes and removes entries (after looking up a date and a cover with its own tools) and never
rewrites the dashboard. Pure functions here; __init__.py stores the result as the artifact
"releases", which the app shows live, pinned or open.
"""

from __future__ import annotations

import contextlib
import datetime as _dt
import json
import os
import re
import tempfile

ARTIFACT_ID = "releases"
TITLE = "Releases"
KINDS = ("Film", "Show", "Book", "Game", "Album", "Other")
MAX_ENTRIES = 200
MAX_TITLE = 120
MAX_NOTE = 200
MAX_URL = 2048
RECENT_DAYS = 60

DESCRIPTION = (
    "Keep the user's release tracker: films, shows, books, games and albums they want to know the "
    "release date of. action add (or update, by title) takes title, kind (Film, Show, Book, Game, Album, "
    "Other), date (YYYY-MM-DD; leave it out while there's none announced), image (an https URL of the "
    "official poster or cover art, direct to the image file) and note (season, edition, where to watch, "
    "at most 200 characters). Before adding, look the date and the cover up with your web tools; don't "
    "guess either. action remove takes the title; action list shows what's tracked. The app draws a "
    "live \"Releases\" dashboard from this list (covers counting down, a calendar, a form): never "
    "make it with show_artifact. Its form arrives as the user's message 'Form \"Track a release\" on "
    "the dashboard \"Releases\"' with '- Title: …' lines: look the release up, then add it here."
)

SCHEMA = {"name": "releases", "description": DESCRIPTION, "parameters": {
    "type": "object",
    "properties": {
        "action": {"type": "string", "enum": ["add", "update", "remove", "list"]},
        "title": {"type": "string", "description": "What's coming out, e.g. 'Dune: Part Three'."},
        "kind": {"type": "string", "enum": list(KINDS)},
        "date": {"type": "string", "description": "Release date, YYYY-MM-DD. Leave out if not announced."},
        "image": {"type": "string", "description": "https URL of the cover or poster image."},
        "note": {"type": "string", "description": "Season, edition, platform or where to watch."},
    },
    "required": ["action"],
}}

_DATE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


def _key(title: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", title.lower()).strip()


def load(path: str) -> list[dict]:
    with contextlib.suppress(Exception):
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
        if isinstance(data, list):
            return [e for e in data if isinstance(e, dict) and isinstance(e.get("title"), str)]
    return []


def save(path: str, entries: list[dict]) -> None:
    folder = os.path.dirname(path)
    os.makedirs(folder, mode=0o700, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=folder, suffix=".tmp")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(entries, f)
    os.replace(tmp, path)


def _clean(args: dict, old: dict | None) -> tuple[dict | None, str | None]:
    """The entry args describe, on top of [old]; or why it can't be."""
    entry = dict(old or {})
    title = args.get("title")
    if not isinstance(title, str) or not title.strip():
        return None, "title is required"
    entry["title"] = title.strip()[:MAX_TITLE]
    kind = args.get("kind")
    if kind is not None:
        if not isinstance(kind, str) or kind.capitalize() not in KINDS:
            return None, "kind must be one of: " + ", ".join(KINDS)
        entry["kind"] = kind.capitalize()
    entry.setdefault("kind", "Other")
    if "date" in args:
        date = args.get("date")
        if date in (None, ""):
            entry.pop("date", None)
        elif not isinstance(date, str) or not _DATE.match(date.strip()):
            return None, "date must be YYYY-MM-DD, or left out while there's none announced"
        else:
            try:
                _dt.date.fromisoformat(date.strip())
            except ValueError:
                return None, "date isn't a real day"
            entry["date"] = date.strip()
    if "image" in args:
        image = args.get("image")
        if image in (None, ""):
            entry.pop("image", None)
        elif not isinstance(image, str) or not image.startswith("https://") or len(image) > MAX_URL:
            return None, "image must be an https URL"
        else:
            entry["image"] = image
    if "note" in args:
        note = args.get("note")
        if note in (None, ""):
            entry.pop("note", None)
        elif not isinstance(note, str):
            return None, "note must be text"
        else:
            entry["note"] = note.strip()[:MAX_NOTE]
    return entry, None


def apply(entries: list[dict], args: dict) -> tuple[list[dict], dict]:
    """Applies the tool call to [entries]: the new list and what to answer."""
    action = args.get("action")
    if action == "list":
        return entries, {"tracked": entries}
    title = args.get("title")
    key = _key(title) if isinstance(title, str) else ""
    at = next((i for i, e in enumerate(entries) if _key(e["title"]) == key), None) if key else None
    if action == "remove":
        if at is None:
            return entries, {"error": f"nothing tracked is called {title!r}"}
        return entries[:at] + entries[at + 1:], {"removed": entries[at]["title"]}
    if action not in ("add", "update"):
        return entries, {"error": "action must be add, update, remove or list"}
    if action == "update" and at is None:
        return entries, {"error": f"nothing tracked is called {title!r}; add it"}
    entry, error = _clean(args, entries[at] if at is not None else None)
    if error:
        return entries, {"error": error}
    if at is None:
        if len(entries) >= MAX_ENTRIES:
            return entries, {"error": f"at most {MAX_ENTRIES} releases; remove some first"}
        return entries + [entry], {"added": entry}
    out = list(entries)
    out[at] = entry
    return out, {"updated": entry}


def _date(e: dict) -> _dt.date | None:
    with contextlib.suppress(Exception):
        return _dt.date.fromisoformat(e["date"])
    return None


def _subtitle(e: dict) -> str:
    return " · ".join(x for x in (e.get("kind"), e.get("note")) if x)


def _tile(e: dict, badge: str | None = None) -> dict:
    tile = {"title": e["title"], "subtitle": _subtitle(e)}
    if e.get("image"):
        tile["image"] = e["image"]
    if e.get("date"):
        tile["date"] = e["date"]
    if badge:
        tile["badge"] = badge
    return tile


def render(entries: list[dict], today: _dt.date) -> dict:
    """The dashboard: what's coming (soonest first, unannounced last), what's just out, a calendar."""
    upcoming = sorted((e for e in entries if (_date(e) or today) >= today), key=lambda e: (_date(e) is None, _date(e) or today))
    recent = sorted(
        (e for e in entries if (d := _date(e)) and today - _dt.timedelta(days=RECENT_DAYS) <= d < today),
        key=lambda e: _date(e), reverse=True,
    )
    sections: list[dict] = []
    if upcoming:
        sections.append({"type": "gallery", "title": "Coming up",
                         "items": [_tile(e, None if e.get("date") else "TBA") for e in upcoming]})
    if recent:
        sections.append({"type": "gallery", "title": "Just out", "items": [_tile(e) for e in recent]})
    dated = [e for e in entries if _date(e)]
    if dated:
        sections.append({"type": "calendar", "title": "Calendar", "events": [
            {"date": e["date"], "title": e["title"], "tone": "good" if _date(e) <= today else "neutral",
             **({"time": _subtitle(e)} if _subtitle(e) else {})}
            for e in sorted(dated, key=_date)
        ]})
    if not entries:
        sections.append({"type": "text", "markdown": "Nothing tracked yet. Add something below, and Hermes looks up "
                                                     "its release date and cover."})
    sections.append({"type": "form", "title": "Track a release", "submit": "Add release", "fields": [
        {"key": "title", "label": "Title", "required": True, "placeholder": "Dune: Part Three"},
        {"key": "kind", "label": "Kind", "options": list(KINDS[:-1])},
        {"key": "note", "label": "Notes", "type": "longtext", "placeholder": "Season, edition, where to watch"},
    ]})
    return {"title": TITLE, "subtitle": "What's coming out that you follow", "sections": sections}
