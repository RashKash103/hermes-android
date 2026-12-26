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

The ``show_artifact`` tool lets the agent hand the user something to look at: a document, web
page, diagram, chart, image or table. The app draws the call itself as a card that opens full
screen (from the call's arguments, live and in the stored transcript). The tool checks the input,
names the artifact and keeps its newest version under ``$HERMES_HOME/hermes-android/artifacts``;
it sends nothing anywhere.

``plugin.hermes-android.artifact`` returns that newest version, by id or by the hash the app pins
it with, so a pinned or open artifact follows revisions made in any thread (a scheduled job
refreshing a dashboard, say) without a model call. It only reads those files.

``plugin.hermes-android.artifacts`` lists the artifacts it keeps, newest first, without their
content, for the app's Library; each opens with ``plugin.hermes-android.artifact``.

``plugin.hermes-android.cron_runs`` lists one scheduled job's runs, newest first, as session IDs and
start times from Hermes' own state database, read-only, so the app can show a routine's runs as one
timeline. Their messages come the usual way (``session.transcript``).

``plugin.hermes-android.usage``, ``.memory_status``, ``.learning`` and ``.soul`` read what Hermes'
dashboard shows on its usage, memory, curator, learning and profile panels (admin.py), for the app's screens of them.

``plugin.hermes-android.about`` says which Hermes is running, for the app's About section.

``plugin.hermes-android.memory_verdict`` approves or rejects one staged memory write, by id, with
Hermes' own ``/memory approve|reject`` handler and an on-disk memory store, as the gateway's
sessionless review does. Since v1.0.7 that slash command runs only inside a live session; this
needs none. Only the bridge calls it, after the person signed the verdict with the approval key
and biometrics; the bridge's WebSocket proxy never passes it from the phone.
"""
from __future__ import annotations

import base64
import contextlib
import binascii
import hashlib
import json
import logging
import os
import re
import tempfile
import threading
import time

logger = logging.getLogger(__name__)

PLUGIN_ID = "hermes-android"
#: A prompt open longer than this is dropped from the list even if no settle arrived.
MAX_AGE_S = 7 * 24 * 3600
MAX_OPEN = 512

_lock = threading.Lock()
_archive_lock = threading.Lock()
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
    if sid:
        _temporary().touch(sid)
    if not sid or interrupted:
        return
    outcome = "error" if failed else "done"
    # A scheduled or webhook run that answered with Hermes' "nothing to say" marker ([SILENT] and the
    # like) is delivered nowhere by Hermes, so the phone shouldn't announce it either.
    if outcome == "done" and platform in AUTOMATED_PLATFORMS and _silent_reply(sid):
        outcome = "silent"
    _broadcast("turn.ended", {
        "session_id": sid,
        "turn_id": _ident(turn_id),
        "outcome": outcome,
        "platform": _ident(platform),
    })


#: Platforms whose runs no person started: Hermes' scheduler (cron/scheduler.py) and webhook routes.
AUTOMATED_PLATFORMS = frozenset({"cron", "webhook"})


def _silent_reply(session_id: str) -> bool:
    """Whether the session's newest reply is Hermes' own intentional-silence marker, judged by Hermes'
    gateway filter (gateway/response_filters.py). Any failure reads as not silent: better a notice
    too many than one lost."""
    try:
        from gateway.response_filters import is_intentional_silence_response
        from hermes_constants import get_hermes_home
        from persistence_assembly import open_persistence_reader
        with open_persistence_reader(get_hermes_home()) as reader:
            facts = reader.sessions.picker_session_facts((), (), (session_id,))
        return bool(is_intentional_silence_response(facts.last_replies.get(session_id) or ""))
    except Exception as exc:
        logger.debug("hermes-android: silence check for %s failed: %s", session_id, exc)
        return False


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


ARTIFACT_KINDS = ("dashboard", "markdown", "html", "mermaid", "vega-lite", "svg", "csv")
DASHBOARD_SECTIONS = ("stats", "chart", "table", "text", "callout", "list", "progress", "timeline", "gallery", "calendar", "form")
MAX_ARTIFACT_CHARS = 200_000
MAX_TITLE_CHARS = 120

# The app opens its threads as Hermes' desktop app does (source gui), so Hermes' prompt sends pages to a
# preview pane, which on the phone is only a card to tap, and lists show_artifact by its first sentence alone (plugin tools
# are deferred: tools/deferral.py). This says otherwise, in threads the app opened.
PROMPT_SECTION = (
    "The user is in the Hermes Android app, on a phone. This section wins over the desktop app's instructions. "
    "To show a dashboard, app, mockup, chart, diagram, table or document, call show_artifact, reading its schema "
    "first with tool_describe if it isn't loaded. desktop_preview is for a web link, or when the user asks for the "
    "preview pane, a web page or an HTML file: on the phone it leaves a card that opens the page, which must be one "
    "file (styles, scripts and pictures inlined) and has no network until the user allows each site it loads from.\n"
    "\"Dashboard\" alone means show_artifact's. If what they want could as well be a web page in the preview pane or "
    "a live dashboard, ask which in one short question, saying a dashboard refreshes by itself and fits the "
    "home-screen widget, and a page can look and work any way they like. Don't ask when their words settle it.\n"
    "A dashboard is show_artifact's kind dashboard: JSON the app draws as native UI, never an HTML page unless "
    "the user asks for HTML. If its figures change (weather, prices, a status) or the user says live, give it "
    "refresh: a script that fetches the data and prints that JSON. The app then runs the script whenever the "
    "dashboard is opened or refreshed, on the home-screen widget too, with no message to you. "
    "An html artifact has no network access, so a page that fetches its own data stays empty."
)


def prompt_section(info) -> str:
    """PROMPT_SECTION for a thread the app opened; empty (Hermes skips it) for any other."""
    if info.get("client") != "hermes-android":
        return ""
    return f"{PROMPT_SECTION}\nDashboard scripts go in {os.path.join(_home(), 'scripts')}/."


SHOW_ARTIFACT_SCHEMA = {
    "name": "show_artifact",
    "description": (
        "Show a live dashboard, page, chart or document in the app. "
        "It opens full screen in the user's Hermes Android app, to look at or keep: a document (markdown), a self-contained web page (html), a diagram (mermaid), a chart "
        "(vega-lite JSON spec with inline data), an image (svg), a table (csv) or a dashboard. Use it for a finished "
        "piece of work the user will read, view or share, not for short answers. Web pages run with no "
        "network access, so inline every script, style and piece of data. The app styles plain HTML, "
        "charts and diagrams in its Material 3 theme: prefer plain semantic HTML (h1-h3, p, section, "
        "table, button, input) and, for any colour you set, the CSS variables --md-sys-color-primary, "
        "-on-primary, -primary-container, -surface, -surface-container, -on-surface, -on-surface-variant, "
        "-outline and -error, so it matches light and dark. "
        "Prefer kind dashboard for figures, status and reports: the app draws it as native UI. Its "
        "content is JSON: {\"title\", \"subtitle\", \"preview\"?, \"sections\": [...]}, each section an object with "
        "a \"type\" and an optional \"title\": "
        "stats {items: [{label, value, delta?, trend?: up|down|flat, good?: bool, tone?, caption?}]}; "
        "chart {chart: bar|stacked|line|area, x: [labels], series: [{name, values: [numbers], tone?}], unit?, caption?}; "
        "table {columns: [{key, label, format?: text|number|percent|status|bar|delta|mono, max?}], rows: [{key: value}], caption?}; "
        "text {markdown}; callout {text, tone}; list {items: [{title, subtitle?, meta?, tone?}]}; "
        "progress {items: [{label, value, max?, caption?, tone?}]}; timeline {items: [{time?, title, text?, tone?}]}; "
        "gallery {shape?: poster|square|wide, order?: given, items: [{title, subtitle?, image?, date?: YYYY-MM-DD, badge?, tone?, url?, details?, links?}]} "
        "(a dated item counts down to its date; items sort by date, or by a badge like 'Q2 2027' or 'Summer 2027', TBA last, "
        "unless order is given); calendar {month?: YYYY-MM, events: [{date: YYYY-MM-DD, title, subtitle?, time?, tone?, image?, url?, details?, links?}]}. "
        "An image is an https URL of a PNG, JPEG, GIF or WebP under 1.5 MB: for a film or show use TMDB's poster "
        "(https://image.tmdb.org/t/p/w342 + poster_path), for a Steam game "
        "https://cdn.cloudflare.steamstatic.com/steam/apps/<appid>/library_600x900.jpg. "
        "A tap on an item with details or links opens a sheet: details is markdown (what it is, where to watch or buy), "
        "links is [{label, url}] (https), url its main page. "
        "preview is what the dashboard's pinned card lists, at most 5: [{title, meta?}] or strings; without it the card "
        "lists the next dated items. "
        "Section form {submit?: button label, fields: [{key, label, type?: text|longtext|date|number|select, options?: [..], required?, placeholder?}]} "
        "(at most 8 fields): the user fills it in and the app sends it to this thread as their message, "
        "'Form \"<title>\" on the dashboard \"<title>\":' then '- <label>: <answer>' lines. Act on it, then show the "
        "dashboard again under the same id so it reflects the change. "
        "To keep a dashboard current, show it again under the same id: an open or pinned copy updates. "
        "A dashboard of figures that change (weather, prices, a status) can be live: pass refresh with a "
        "script, and the app runs it each time the user opens the dashboard and on its refresh button, "
        "with no model turn and no message to you. Write the script first, in the scripts folder of the "
        "Hermes home: Python, or bash for .sh. It prints the dashboard's JSON and nothing else within 20 seconds, and reads "
        "the filters the user picked from the environment variable HERMES_DASHBOARD_INPUTS, a JSON object "
        "of strings by key (unset or missing keys: use your own default). Name the API keys it needs in "
        "refresh.keys: the user is asked for any that isn't saved yet, and the script reads each from the environment "
        "variable of that name. Never ask for a key in the chat. Leave content out to have the script draw the first version; its error comes back to you. "
        "Declare as inputs the few things the user may want to change, such as a city or a date range. "
        "Some artifacts are kept by a script or skill that writes them itself (its instructions say so): "
        "show one with just its id, no content, and never write its content yourself. "
        "A tone is good, bad, warning or neutral. "
        "To revise an artifact, call again with the id the first call returned: the app shows it as a new version."
    ),
    "parameters": {
        "type": "object",
        "properties": {
            "title": {"type": "string", "description": "A short title for the card."},
            "kind": {"type": "string", "enum": list(ARTIFACT_KINDS)},
            "content": {"type": "string", "description": "The artifact itself, complete. Leave it out to show a kept artifact by id."},
            "id": {"type": "string", "description": "The id of an earlier artifact this revises, or of a kept one to show."},
            "refresh": {
                "type": "object",
                "description": "Dashboards only: the script that redraws it. Kept across revisions; an empty script removes it.",
                "properties": {
                    "script": {"type": "string", "description": "Its file, relative to the Hermes home's scripts folder."},
                    "every": {"type": "integer", "description": "Seconds a copy stays fresh: 30 to 86400, default 300. Mind the API's rate limit."},
                    "keys": {
                        "type": "array",
                        "description": "Environment variables holding the API keys it needs, at most 4, such as OPENWEATHER_API_KEY.",
                        "items": {
                            "type": "object",
                            "properties": {
                                "name": {"type": "string"},
                                "prompt": {"type": "string", "description": "What to ask the user: what it's for and where to get one."},
                            },
                            "required": ["name"],
                        },
                    },
                    "inputs": {
                        "type": "array",
                        "description": "Filters shown on the dashboard, at most 8.",
                        "items": {
                            "type": "object",
                            "properties": {
                                "key": {"type": "string"},
                                "label": {"type": "string"},
                                "type": {"type": "string", "enum": ["text", "date", "number", "select"]},
                                "options": {"type": "array", "items": {"type": "string"}},
                                "default": {"type": "string"},
                            },
                            "required": ["key", "label"],
                        },
                    },
                },
                "required": ["script"],
            },
        },
        "required": [],
    },
}


def _artifact_id(value, title: str) -> str:
    if isinstance(value, str):
        clean = "".join(c for c in value.strip() if c.isalnum() or c in "-_")[:64]
        if clean:
            return clean
    # From the title alone, so the app can work it out from the call's arguments: Hermes' stored
    # transcript keeps a tool's arguments but not its result (tui_gateway/session_history.py).
    slug = "-".join("".join(c if c.isalnum() else " " for c in title.lower()).split())[:40].strip("-")
    return slug or "artifact"


def _dashboard_error(content: str):
    """Why a dashboard's JSON won't show, or None. Unknown section types are left for the app to skip."""
    try:
        board = json.loads(content)
    except ValueError:
        return "a dashboard must be JSON"
    if not isinstance(board, dict):
        return "a dashboard must be a JSON object"
    sections = board.get("sections")
    if not isinstance(sections, list) or not sections:
        return "a dashboard needs a non-empty sections list"
    known = [s for s in sections if isinstance(s, dict) and s.get("type") in DASHBOARD_SECTIONS]
    if not known:
        return "no section has a known type; use: " + ", ".join(DASHBOARD_SECTIONS)
    return None


MAX_STORED_ARTIFACTS = 200


def _home() -> str:
    try:
        from hermes_constants import get_hermes_home
        return str(get_hermes_home())
    except Exception:
        return os.environ.get("HERMES_HOME") or os.path.expanduser("~/.hermes")


def _artifacts_dir():
    return os.path.join(_home(), PLUGIN_ID, "artifacts")


def artifact_ref(artifact_id: str) -> str:
    """The hash the app pins an artifact by (PinRepository.refOf of "tool:<id>")."""
    return hashlib.sha256(("tool:" + artifact_id).encode()).hexdigest()[:16]


def _store_artifact(artifact_id: str, title: str, kind: str, content: str, refresh=None) -> int:
    """Keeps the newest version of the artifact and returns its version; 0 if it couldn't."""
    try:
        folder = _artifacts_dir()
        os.makedirs(folder, mode=0o700, exist_ok=True)
        path = os.path.join(folder, artifact_id + ".json")
        version = 1
        with contextlib.suppress(Exception):
            with open(path, encoding="utf-8") as f:
                version = int(json.load(f).get("version", 0)) + 1
        record = {"id": artifact_id, "ref": artifact_ref(artifact_id), "title": title, "kind": kind,
                  "content": content, "version": version, "updated_at": time.time()}
        if refresh:
            record["refresh"] = refresh
        # Hermes showing it again is a reason to see it again.
        with contextlib.suppress(OSError):
            _set_archived(artifact_id, False)
        fd, tmp = tempfile.mkstemp(dir=folder, suffix=".tmp")
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(record, f)
        os.replace(tmp, path)
        stored = sorted((os.path.join(folder, n) for n in os.listdir(folder) if n.endswith(".json")), key=os.path.getmtime)
        # A skill's own artifact stays however old it is: only the agent's are dropped.
        over = len(stored) - MAX_STORED_ARTIFACTS
        for old in stored:
            if over <= 0:
                break
            if _owned(old):
                continue
            with contextlib.suppress(OSError):
                os.remove(old)
                over -= 1
        return version
    except Exception:
        logger.warning("hermes-android: couldn't keep artifact %s", artifact_id, exc_info=True)
        return 0


def _owned(path: str) -> bool:
    try:
        with open(path, encoding="utf-8") as f:
            return bool(json.load(f).get("owner"))
    except Exception:
        return False


def get_image(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.image``: a dashboard's picture, fetched safely (images.py)."""
    try:
        from . import images
    except ImportError:  # loaded as a lone module in tests
        import images  # type: ignore[no-redef]
    folder = os.path.join(os.path.dirname(_artifacts_dir()), "images")
    return images.get_image(params, folder)


def get_artifact(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.artifact``: an artifact's newest version, by ``id`` or ``ref``."""
    params = params if isinstance(params, dict) else {}
    folder = _artifacts_dir()
    wanted_id, ref = params.get("id"), params.get("ref")
    path = None
    if isinstance(wanted_id, str) and wanted_id and all(c.isalnum() or c in "-_" for c in wanted_id) and len(wanted_id) <= 64:
        path = os.path.join(folder, wanted_id + ".json")
    elif isinstance(ref, str) and len(ref) == 16 and all(c in "0123456789abcdef" for c in ref):
        with contextlib.suppress(OSError):
            for name in os.listdir(folder):
                if name.endswith(".json") and artifact_ref(name[:-5]) == ref:
                    path = os.path.join(folder, name)
                    break
    else:
        return {"error": "pass an id or a ref"}
    try:
        with open(path or "", encoding="utf-8") as f:
            record = json.load(f)
    except (OSError, ValueError):
        return {"error": "not_found"}
    return _artifact_view(record)


def _artifact_view(record: dict) -> dict:
    """What the app is sent of a record."""
    out = {k: record.get(k) for k in ("id", "title", "kind", "content", "version", "updated_at")}
    if (thread := _artifact_threads().get(str(record.get("id") or ""))) and _thread_exists(thread):
        out["thread"] = thread
    # A script that publishes an artifact needn't work out its ref.
    out["ref"] = artifact_ref(str(record.get("id") or ""))
    if live := _submodule("refresh").public(record):
        out["refresh"] = live
        out["refreshed_at"] = record.get("refreshed_at")
    return out


def refresh_artifact(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.refresh_artifact``: refresh.refresh_artifact, a live dashboard's own
    script run again. The phone names the artifact and its filters' values, never the script."""
    return _submodule("refresh").refresh_artifact(params, _artifacts_dir(), _dashboard_error, _artifact_view)


#: The most rows ``artifacts`` returns: everything kept, as MAX_STORED_ARTIFACTS bounds the agent's.
MAX_LISTED_ARTIFACTS = 500


def list_artifacts(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.artifacts``: every kept artifact, newest first, without content."""
    folder = _artifacts_dir()
    archived = _archived_ids()
    rows = []
    with contextlib.suppress(OSError):
        for name in os.listdir(folder):
            if not name.endswith(".json"):
                continue
            try:
                with open(os.path.join(folder, name), encoding="utf-8") as f:
                    record = json.load(f)
            except (OSError, ValueError):
                continue
            if not isinstance(record, dict) or record.get("id") != name[:-5]:
                continue
            row = {k: record.get(k) for k in ("id", "title", "kind", "version", "updated_at")}
            row["ref"] = artifact_ref(name[:-5])
            if isinstance(record.get("owner"), str):
                row["owner"] = record["owner"]
            if name[:-5] in archived:
                row["archived"] = True
            rows.append(row)
    rows.sort(key=lambda r: r.get("updated_at") or 0, reverse=True)
    return {"artifacts": rows[:MAX_LISTED_ARTIFACTS]}


def _archived_file() -> str:
    # Beside the records, not in them: a skill's script rewrites its own record on every run.
    return os.path.join(os.path.dirname(_artifacts_dir()), "archived-artifacts.json")


def _archived_ids() -> set:
    with contextlib.suppress(OSError, ValueError):
        with open(_archived_file(), encoding="utf-8") as f:
            ids = json.load(f)
        if isinstance(ids, list):
            return {i for i in ids if isinstance(i, str)}
    return set()


def _set_archived(artifact_id: str, archived: bool) -> None:
    with _archive_lock:
        ids = _archived_ids()
        if (artifact_id in ids) == archived:
            return
        ids = ids | {artifact_id} if archived else ids - {artifact_id}
        path = _archived_file()
        fd, tmp = tempfile.mkstemp(dir=os.path.dirname(path), suffix=".tmp")
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                json.dump(sorted(ids), f)
            os.replace(tmp, path)
        except BaseException:
            with contextlib.suppress(OSError):
                os.remove(tmp)
            raise


def _threads_file() -> str:
    # Beside the records, as the archived list is: a skill's script rewrites its record on every run.
    return os.path.join(os.path.dirname(_artifacts_dir()), "artifact-threads.json")


def _thread_id(value) -> bool:
    """Whether ``value`` has a session id's shape, safe to keep and to send the phone."""
    return isinstance(value, str) and _SESSION_ID.match(value) is not None


def _artifact_threads() -> dict:
    """Each artifact's id → the thread Hermes last showed it in, where its forms send from wherever
    the phone opens it."""
    with contextlib.suppress(OSError, ValueError):
        with open(_threads_file(), encoding="utf-8") as f:
            threads = json.load(f)
        if isinstance(threads, dict):
            return {k: v for k, v in threads.items() if isinstance(k, str) and _thread_id(v)}
    return {}


def _thread_exists(session_id: str) -> bool:
    """Whether Hermes still has the thread: a deleted one isn't sent the phone, whose forms would fail
    there. Any failure to read says it does: the phone copes with one that's gone."""
    try:
        from hermes_constants import get_hermes_home
        from persistence_assembly import open_persistence_reader
        with open_persistence_reader(get_hermes_home()) as reader:
            try:
                tip = reader.lineage.tip(session_id) or session_id
            except Exception:
                tip = session_id
            return reader.sessions.summary(tip, compact_rows=True) is not None
    except Exception as exc:
        logger.debug("hermes-android: couldn't check thread %s: %s", session_id, exc)
        return True


def _remember_thread(artifact_id: str, session_id) -> None:
    if not _thread_id(session_id):
        return
    try:
        with _archive_lock:
            threads = _artifact_threads()
            if threads.get(artifact_id) == session_id:
                return
            threads[artifact_id] = session_id
            # Only artifacts still kept: a deleted one's thread goes with it.
            folder = _artifacts_dir()
            threads = {k: v for k, v in threads.items() if os.path.isfile(os.path.join(folder, k + ".json"))}
            path = _threads_file()
            fd, tmp = tempfile.mkstemp(dir=os.path.dirname(path), suffix=".tmp")
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    json.dump(threads, f)
                os.replace(tmp, path)
            except BaseException:
                with contextlib.suppress(OSError):
                    os.remove(tmp)
                raise
    except OSError:
        logger.warning("hermes-android: couldn't note artifact %s's thread", artifact_id, exc_info=True)


def _kept_path(params):
    """The file of the artifact ``id`` names, or None."""
    wanted = params.get("id") if isinstance(params, dict) else None
    if not isinstance(wanted, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", wanted):
        return None
    return os.path.join(_artifacts_dir(), wanted + ".json")


def archive_artifact(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.archive_artifact``: ``{id, archived}`` puts an artifact away in the
    app's Library, or back. It is still kept, and still refreshes wherever it is open or pinned."""
    path = _kept_path(params)
    if path is None or not isinstance(params.get("archived"), bool):
        return {"error": "archive_artifact takes an id and archived"}
    if not os.path.isfile(path):
        return {"error": "It's already gone.", "reason": "not_found"}
    try:
        _set_archived(params["id"], params["archived"])
    except OSError:
        logger.warning("hermes-android: couldn't archive artifact %s", params["id"], exc_info=True)
        return {"error": "Hermes couldn't save that."}
    return {"ok": True}


def delete_artifact(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.delete_artifact``: ``{id}`` removes the kept artifact. Only its own
    record goes: a refresh script stays in Hermes' scripts folder, where other things may use it."""
    path = _kept_path(params)
    if path is None:
        return {"error": "delete_artifact takes an id"}
    try:
        os.remove(path)
    except FileNotFoundError:
        pass  # already gone, from another phone say
    except OSError:
        logger.warning("hermes-android: couldn't delete artifact %s", params["id"], exc_info=True)
        return {"error": "Hermes couldn't delete that."}
    with contextlib.suppress(OSError):
        _set_archived(params["id"], False)
    return {"ok": True}


def _stored(artifact_id: str):
    with contextlib.suppress(OSError, ValueError):
        with open(os.path.join(_artifacts_dir(), artifact_id + ".json"), encoding="utf-8") as f:
            record = json.load(f)
        if isinstance(record, dict):
            return record
    return None


def _refresh_spec(args: dict):
    """``(spec, error)`` of show_artifact's ``refresh``: None when not given, {} to remove it."""
    raw = args.get("refresh")
    if raw is None:
        return None, None
    if isinstance(raw, dict) and raw.get("script") == "":
        return {}, None
    if args.get("kind") not in (None, "dashboard"):
        return None, "only a dashboard can have a refresh script"
    live = _submodule("refresh")
    spec, error = live.parse_spec(raw)
    error = error or live.check_script(spec["script"]) or (live.hermes_own(spec["keys"]) if spec["keys"] else None)
    if error:
        return None, error
    if missing := live.ask_for_keys(spec, str(args.get("title") or args.get("id") or spec["script"])[:MAX_TITLE_CHARS]):
        return None, (f"{', '.join(missing)} isn't set: the user skipped it or can't be asked here. Tell them what it's "
                      "for and where to get it, and call again when they're ready to enter it in the app's prompt")
    return spec, None


def show_artifact(args=None, session_id=None, **_ignored) -> str:
    """The ``show_artifact`` tool: checks the artifact and answers with its id, or an error."""
    args = args if isinstance(args, dict) else {}
    title, kind, content = args.get("title"), args.get("kind"), args.get("content")
    refresh, error = _refresh_spec(args)
    if error:
        return json.dumps({"error": error})
    if refresh is not None and content in (None, "") and isinstance(args.get("id"), str):
        kept = _stored(_artifact_id(args["id"], "")) or {}
        title = title or kept.get("title")
        if not refresh:  # Only taking its script away: the rest stays as it is.
            kind, content = kept.get("kind"), kept.get("content")
    if refresh and content in (None, ""):
        # The script draws the first version, so the model needn't write it out.
        live = _submodule("refresh")
        try:
            content = live.run_script(refresh["script"], live.defaults(refresh), refresh["keys"])
        except live.ScriptError as exc:
            return json.dumps({"error": str(exc)})
        except Exception:
            logger.warning("hermes-android: a dashboard's script couldn't run", exc_info=True)
            return json.dumps({"error": "Hermes couldn't run that script"})
        if not content:
            return json.dumps({"error": "the script printed nothing; it must print the dashboard's JSON"})
        kind = kind or "dashboard"
        if not title:
            with contextlib.suppress(ValueError, AttributeError):
                title = json.loads(content).get("title")
    if content in (None, "") and isinstance(args.get("id"), str) and "refresh" not in args:
        # Showing a kept artifact: whatever wrote it last is what the app shows.
        artifact_id = _artifact_id(args["id"], "")
        record = _stored(artifact_id)
        if not record or record.get("kind") not in ARTIFACT_KINDS:
            return json.dumps({"error": f"no artifact is kept with id {artifact_id!r}; pass content to make one"})
        _remember_thread(artifact_id, session_id)
        return json.dumps({
            "artifact": {"id": artifact_id, "title": record.get("title") or artifact_id, "kind": record["kind"],
                         **({"version": record["version"]} if isinstance(record.get("version"), int) else {})},
            "shown": "The user can open it in the app. It stays current as it's kept.",
        })
    if kind not in ARTIFACT_KINDS:
        return json.dumps({"error": "kind must be one of: " + ", ".join(ARTIFACT_KINDS)})
    if not isinstance(title, str) or not title.strip():
        return json.dumps({"error": "title is required"})
    if not isinstance(content, str) or not content.strip():
        return json.dumps({"error": "content is required"})
    if len(content) > MAX_ARTIFACT_CHARS:
        return json.dumps({"error": f"content is over {MAX_ARTIFACT_CHARS} characters; split it or summarise"})
    if kind == "vega-lite":
        try:
            spec = json.loads(content)
        except ValueError:
            return json.dumps({"error": "a vega-lite chart must be a JSON spec"})
        if not isinstance(spec, dict):
            return json.dumps({"error": "a vega-lite chart must be a JSON object"})
    if kind == "dashboard":
        error = _dashboard_error(content)
        if error:
            return json.dumps({"error": error})
    title = title.strip()[:MAX_TITLE_CHARS]
    artifact_id = _artifact_id(args.get("id"), title)
    before = _stored(artifact_id) or {}
    owner = before.get("owner")
    if owner:
        return json.dumps({"error": f"{owner} keeps the artifact {artifact_id!r}: change it through {owner}, "
                                    "and show it with just its id"})
    if refresh is None and kind == "dashboard":
        refresh = before.get("refresh")
    version = _store_artifact(artifact_id, title, kind, content, refresh)
    if version:
        _remember_thread(artifact_id, session_id)
    return json.dumps({
        "artifact_id": artifact_id,
        "title": title,
        "kind": kind,
        **({"version": version} if version else {}),
        "shown": "The user can open it in the app. Pass this artifact_id to revise it.",
    })


def _progress():
    try:
        from . import progress
    except ImportError:  # loaded as a lone module in tests
        import progress  # type: ignore[no-redef]
    return progress


def _admin():
    try:
        from . import admin
    except ImportError:  # loaded as a lone module in tests
        import admin  # type: ignore[no-redef]
    return admin


def _submodule(name: str):
    """This plugin's module ``name``. Imported by its full name: ``from . import catalog`` would
    find this package's own ``catalog`` function (the RPC below) instead of catalog.py."""
    import importlib
    if __package__:
        return importlib.import_module(f"{__package__}.{name}")
    return importlib.import_module(name)  # loaded as a lone module in tests


def _pictures_dir():
    return os.path.join(_home(), PLUGIN_ID, "pictures")


def make_image(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.make_image``: pictures.make_image, a picture by Hermes' image tool."""
    return _submodule("pictures").make_image(params, _pictures_dir())


def list_pictures(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.pictures``: the pictures made from the phone, newest first."""
    return _submodule("pictures").pictures(params, _pictures_dir())


def get_picture(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.picture``: one picture's bytes."""
    return _submodule("pictures").picture(params, _pictures_dir())


def delete_picture(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.delete_picture``."""
    return _submodule("pictures").delete_picture(params, _pictures_dir())


def catalog(params=None, **kw) -> dict:
    """``plugin.hermes-android.catalog``: catalog.catalog, one page of Hermes' plugin catalog."""
    mod = _submodule("catalog")
    return mod.catalog(params, **kw)


def preview_file(params=None, **kw) -> dict:
    """``plugin.hermes-android.preview_file``: previews.preview_file, the page or picture a
    reply's ``::preview{file}`` names, from Hermes' working or scratch folder only."""
    return _submodule("previews").preview_file(params, **kw)


def voice_status(params=None, **kw) -> dict:
    """``plugin.hermes-android.voice_status``: voice.voice_status, how Hermes talks on a call."""
    return _submodule("voice").voice_status(params, **kw)


def voice_session(params=None, **kw) -> dict:
    """``plugin.hermes-android.voice_session``: voice.voice_session, a GPT-Live call's answer."""
    return _submodule("voice").voice_session(params, **kw)


def voice_release(params=None, **kw) -> dict:
    """``plugin.hermes-android.voice_release``: voice.voice_release, a GPT-Live call hung up."""
    return _submodule("voice").voice_release(params, **kw)


def pull_request(params=None, **kw) -> dict:
    """``plugin.hermes-android.pull_request``: pull_requests.pull_request, a GitHub pull request for a card."""
    return _submodule("pull_requests").pull_request(params, **kw)


def voice_sample(params=None, **kw) -> dict:
    """``plugin.hermes-android.voice_sample``: voice.voice_sample, a voice heard before it's saved."""
    return _submodule("voice").voice_sample(params, **kw)


def speak(params=None, **kw) -> dict:
    """``plugin.hermes-android.speak``: voice.speak, a reply in Hermes' voice for a chained call."""
    return _submodule("voice").speak(params, **kw)


def input_image(params=None, **kw) -> dict:
    """``plugin.hermes-android.input_image``: inputs.input_image, a picture the user sent, from
    Hermes' store of message inputs only."""
    return _submodule("inputs").input_image(params, **kw)


def catalog_readme(params=None, **kw) -> dict:
    """``plugin.hermes-android.catalog_readme``: catalog.catalog_readme, a catalog plugin's README."""
    return _submodule("catalog").catalog_readme(params, **kw)


def plugin_keys(params=None, **kw) -> dict:
    """``plugin.hermes-android.plugin_keys``: keys.plugin_keys, which keys a plugin asks for."""
    mod = _submodule("keys")
    return mod.plugin_keys(params, **kw)


def set_plugin_keys(params=None, **kw) -> dict:
    """``plugin.hermes-android.set_plugin_keys``: keys.set_plugin_keys, for the bridge alone."""
    mod = _submodule("keys")
    return mod.set_plugin_keys(params, **kw)


def voice_settings(params=None, **kw) -> dict:
    """``plugin.hermes-android.voice_settings``: voice_settings.voice_settings, the voice screen's settings."""
    mod = _submodule("voice_settings")
    return mod.voice_settings(params, **kw)


def set_voice_settings(params=None, **kw) -> dict:
    """``plugin.hermes-android.set_voice_settings``: voice_settings.set_voice_settings, for the bridge alone."""
    mod = _submodule("voice_settings")
    return mod.set_voice_settings(params, **kw)


def hermes_keys(params=None, **kw) -> dict:
    """``plugin.hermes-android.hermes_keys``: keys.hermes_keys, which of Hermes' own keys are set."""
    mod = _submodule("keys")
    return mod.hermes_keys(params, **kw)


def set_hermes_keys(params=None, **kw) -> dict:
    """``plugin.hermes-android.set_hermes_keys``: keys.set_hermes_keys, for the bridge alone."""
    mod = _submodule("keys")
    return mod.set_hermes_keys(params, **kw)


def endpoints(params=None, **kw) -> dict:
    """``plugin.hermes-android.endpoints``: endpoints.endpoints, Hermes' custom model endpoints."""
    mod = _submodule("endpoints")
    return mod.endpoints(params, **kw)


def set_endpoint(params=None, **kw) -> dict:
    """``plugin.hermes-android.set_endpoint``: endpoints.set_endpoint, for the bridge alone."""
    mod = _submodule("endpoints")
    return mod.set_endpoint(params, **kw)


def endpoint_prices(params=None, **kw) -> dict:
    """``plugin.hermes-android.endpoint_prices``: endpoints.endpoint_prices, the picker's prices for them."""
    mod = _submodule("endpoints")
    return mod.endpoint_prices(params, **kw)


def remove_endpoint(params=None, **kw) -> dict:
    """``plugin.hermes-android.remove_endpoint``: endpoints.remove_endpoint, for the bridge alone."""
    mod = _submodule("endpoints")
    return mod.remove_endpoint(params, **kw)


def install(params=None, **kw) -> dict:
    """``plugin.hermes-android.install``: install.install, the bridge's installer."""
    mod = _submodule("install")
    return mod.install(params, **kw)


def usage(params=None, **kw) -> dict:
    """``plugin.hermes-android.usage``: admin.usage."""
    return _admin().usage(params, **kw)


def kanban(params=None, **kw) -> dict:
    """``plugin.hermes-android.kanban``: admin.kanban."""
    return _admin().kanban(params, **kw)


def search_messages(params=None, **kw) -> dict:
    """``plugin.hermes-android.search_messages``: admin.search_messages."""
    return _admin().search_messages(params, **kw)


def learning(params=None, **kw) -> dict:
    """``plugin.hermes-android.learning``: admin.learning."""
    return _admin().learning(params, **kw)


def soul(params=None, **kw) -> dict:
    """``plugin.hermes-android.soul``: admin.soul."""
    return _admin().soul(params, **kw)


def memory_status(params=None, **kw) -> dict:
    """``plugin.hermes-android.memory_status``: admin.memory_status."""
    return _admin().memory_status(params, **kw)


def approval_rules(params=None, **kw) -> dict:
    """``plugin.hermes-android.approval_rules``: admin.approval_rules."""
    return _admin().approval_rules(params, **kw)


def soul_write(params=None, **kw) -> dict:
    return _admin().soul_write(params, **kw)


def memory_change(params=None, **kw) -> dict:
    return _admin().memory_change(params, **kw)


def curator_pause(params=None, **kw) -> dict:
    return _admin().curator_pause(params, **kw)


def _progress_dir() -> str:
    return os.path.join(os.path.dirname(_artifacts_dir()), "progress")


#: The plugin context Hermes registered this plugin with: phone tools ask through it (phone.py).
_ctx = None


_phone_waiting = None


def _waiting():
    """The asks routines made with no app showing their thread (phone.py)."""
    global _phone_waiting
    if _phone_waiting is None:
        # An id only: the bridge pushes it, and the phone reads the ask through the bridge.
        _phone_waiting = _submodule("phone").Waiting(lambda ask_id: _broadcast("phone.ask", {"id": ask_id}))
    return _phone_waiting


def _phone_tool(name: str):
    def handler(args=None, session_id=None, **_ignored) -> str:
        try:
            return _submodule("phone").call(_ctx, _waiting(), name, args, session_id,
                                            os.path.join(_home(), PLUGIN_ID, "phone-photos"))
        except Exception:
            logger.warning("hermes-android: phone tool %s failed", name, exc_info=True)
            return json.dumps({"error": "couldn't ask the phone"})
    return handler


phone_location = _phone_tool("location")


def phone_ask(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.phone_ask {id}``: a routine's waiting ask, for the bridge to hand a phone."""
    ask = _waiting().describe((params or {}).get("id") if isinstance(params, dict) else None)
    return {"ask": ask} if ask else {"error": "no such ask"}


def phone_answer(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.phone_answer {id, ok, value|error}``: a phone's answer, through the bridge."""
    if not isinstance(params, dict):
        return {"error": "bad answer"}
    answer = {k: params[k] for k in ("ok", "value", "error") if k in params}
    return {"answered": True} if _waiting().answer(params.get("id"), answer) else {"error": "no such ask, or a bad answer"}


def show_progress(args=None, session_id=None, **_ignored) -> str:
    """The ``show_progress`` tool (progress.py): makes or updates a tracker, and tells the app."""
    try:
        answer, record = _progress().show(args, session_id, _progress_dir())
    except Exception:
        logger.warning("hermes-android: show_progress failed", exc_info=True)
        return json.dumps({"error": "couldn't keep the tracker"})
    if record:
        # IDs and a status word only: phones read the rest from the plugin, pushes carry no text.
        _broadcast("progress.updated", {"ref": record["ref"], "session_id": record.get("session_id"), "status": record["status"]})
    return json.dumps(answer)


def list_progress(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.progress``: trackers by ref, by thread, or every current one."""
    return _progress().listed(params, _progress_dir())


#: A scheduled job's id as Hermes mints it (12 hex digits), or an imported one of the same alphabet.
_JOB_ID = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
MAX_RUNS = 50


def _bounded_int(value, default: int, low: int, high: int) -> int | None:
    if value is None:
        return default
    if isinstance(value, bool) or not isinstance(value, int) or not low <= value <= high:
        return None
    return value


def cron_runs(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.cron_runs``: ``{job_id, limit?, offset?}`` → the job's runs, newest
    first: ``{"runs": [{session_id, started_at, ended_at, execution_id}], "more": bool}``. Only reads."""
    p = params if isinstance(params, dict) else {}
    job_id = p.get("job_id")
    limit = _bounded_int(p.get("limit"), 20, 1, MAX_RUNS)
    offset = _bounded_int(p.get("offset"), 0, 0, 1_000_000)
    if not isinstance(job_id, str) or not _JOB_ID.match(job_id) or limit is None or offset is None:
        return {"error": "cron_runs takes a job_id and an optional limit (1-50) and offset"}
    try:
        from hermes_constants import get_hermes_home
        from persistence.conversation.sessions import SessionWindow
        from persistence_assembly import open_persistence_reader
        with open_persistence_reader(get_hermes_home()) as reader:
            found = reader.sessions.list_cron_job_runs(job_id, SessionWindow(limit=limit + 1, offset=offset))
    except Exception as exc:  # A missing or locked state.db: say so rather than fail the call.
        logger.debug("hermes-android: cron_runs for %s failed: %s", job_id, exc)
        return {"error": "Hermes' session store can't be read right now"}
    runs = [{"session_id": str(r.entry.session.session_id), "started_at": r.entry.session.started_at,
             "ended_at": r.entry.session.ended_at, "execution_id": r.cron_execution_id} for r in found[:limit]]
    return {"runs": runs, "more": len(found) > limit}


_SESSION_ID = re.compile(r"^[A-Za-z0-9_.:-]{1,128}$")


def cron_run_of(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.cron_run_of``: ``{session_id}`` → the scheduled job that session is a run
    of, ``{"job_id": str|None, "execution_id": str|None}``, so a run's notification can open the
    routine rather than the run's thread of instructions. Only reads."""
    p = params if isinstance(params, dict) else {}
    sid = p.get("session_id")
    if not isinstance(sid, str) or not _SESSION_ID.match(sid) or set(p) - {"session_id"}:
        return {"error": "cron_run_of takes a session_id"}
    try:
        from hermes_constants import get_hermes_home
        from persistence_assembly import open_persistence_reader
        with open_persistence_reader(get_hermes_home()) as reader:
            found = reader.sessions.cron_run_identity(sid)
    except Exception as exc:  # A missing or locked state.db: say so rather than fail the call.
        logger.debug("hermes-android: cron_run_of %s failed: %s", sid, exc)
        return {"error": "Hermes' session store can't be read right now"}
    if found is None:
        return {"job_id": None, "execution_id": None}
    return {"job_id": str(found.cron_job_id), "execution_id": found.cron_execution_id}


#: How many jobs cron_jobs describes at most, and how much of each instruction it sends.
MAX_JOBS = 200
MAX_PROMPT = 20_000


def cron_jobs(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.cron_jobs``: every scheduled job's whole instruction and whether it
    runs only once: ``{"jobs": {job_id: {"prompt": str, "once": bool}}}``. cron.manage's list sends
    only the first 100 characters of an instruction (``prompt_preview``) and nothing that says a
    job is a one-off. Only reads."""
    try:
        from cron.jobs import load_jobs
        jobs = load_jobs()
    except Exception as exc:  # A missing or broken jobs file: say so rather than fail the call.
        logger.debug("hermes-android: cron_jobs failed: %s", exc)
        return {"error": "Hermes' scheduled jobs can't be read right now"}
    out = {}
    for job in jobs[:MAX_JOBS]:
        if not isinstance(job, dict) or not isinstance(job.get("id"), str):
            continue
        schedule = job.get("schedule") if isinstance(job.get("schedule"), dict) else {}
        repeat = job.get("repeat") if isinstance(job.get("repeat"), dict) else {}
        out[job["id"]] = {
            "prompt": str(job.get("prompt") or "")[:MAX_PROMPT],
            "once": schedule.get("kind") == "once" or repeat.get("times") == 1,
        }
    return {"jobs": out}


#: How many archived threads one archived_sessions call returns at most.
MAX_ARCHIVED = 100


def archived_sessions(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.archived_sessions``: ``{limit?, offset?}`` → archived threads, most
    recently active first: ``{"sessions": [{session_id, title, preview, source, started_at,
    last_active_at}], "more": bool}``. session.list never lists archived sessions, so the app's
    Archived list reads them here. Only reads."""
    p = params if isinstance(params, dict) else {}
    limit = _bounded_int(p.get("limit"), 50, 1, MAX_ARCHIVED)
    offset = _bounded_int(p.get("offset"), 0, 0, 1_000_000)
    if limit is None or offset is None:
        return {"error": f"archived_sessions takes an optional limit (1-{MAX_ARCHIVED}) and offset"}
    try:
        from hermes_constants import get_hermes_home
        from persistence.conversation.sessions import SessionOrder, SessionQuery, SessionWindow
        from persistence_assembly import open_persistence_reader
        with open_persistence_reader(get_hermes_home()) as reader:
            found = reader.sessions.list_sessions(
                SessionQuery(order=SessionOrder.LAST_ACTIVE, archived_only=True),
                SessionWindow(limit=limit + 1, offset=offset), compact_rows=True)
    except Exception as exc:  # A missing or locked state.db: say so rather than fail the call.
        logger.debug("hermes-android: archived_sessions failed: %s", exc)
        return {"error": "Hermes' session store can't be read right now"}
    rows = [{"session_id": str(e.session.session_id), "title": e.session.title, "preview": e.preview,
             "source": e.session.source, "started_at": e.session.started_at,
             "last_active_at": e.last_active} for e in found[:limit]]
    return {"sessions": rows, "more": len(found) > limit}


#: How many threads one thread_flags call reads at most: a page of the thread list.
MAX_FLAGS = 200


def thread_flags(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.thread_flags``: ``{session_ids: [...]}`` → ``{"flags": {session_id:
    {"hidden": bool, "unread": bool, "reply": str}}}``, for the threads the app lists. session.list's rows carry
    neither (gateway/session_picker_fields.py), and with include_hidden they mix hidden threads in
    without saying which. Each is read at the thread's current segment (a compression moves it on), as
    the listing does: hidden is the row's flag, unread its activity after the last_read_at watermark
    (persistence/sqlite/conversation/_store/sessions.py session_unread). ``reply`` is its newest
    reply as session.list shapes it (picker_session_facts): the listing gives none for a thread open
    somewhere, nor for a hidden one, which only the live list has. A thread not found is left out.
    Only reads."""
    p = params if isinstance(params, dict) else {}
    ids = p.get("session_ids")
    if (not isinstance(ids, list) or not 1 <= len(ids) <= MAX_FLAGS
            or any(_session_id({"session_id": sid}) is None for sid in ids)):
        return {"error": f"thread_flags takes session_ids, a list of 1-{MAX_FLAGS} thread ids"}
    flags, tips = {}, {}
    try:
        from hermes_constants import get_hermes_home
        from persistence_assembly import open_persistence_reader
        with open_persistence_reader(get_hermes_home()) as reader:
            for sid in dict.fromkeys(ids):
                try:
                    tip = reader.lineage.tip(sid) or sid
                except Exception:  # No lineage for it: the row itself.
                    tip = sid
                entry = reader.sessions.summary(tip, compact_rows=True)
                if entry is not None:
                    tips[sid] = tip
                    flags[sid] = {"hidden": bool(entry.session.hidden), "unread": bool(entry.unread)}
                    # Archived, it's out of the lists: the app stops carrying a hidden one it saw.
                    if getattr(entry.session, "archived", False):
                        flags[sid]["archived"] = True
                    # Only on a temporary thread, which the app keeps out of its lists.
                    if _temporary().is_temporary(sid, tip):
                        flags[sid]["temporary"] = True
            try:
                replies = reader.sessions.picker_session_facts((), (), tuple(set(tips.values()))).last_replies
            except Exception as exc:  # The flags stand without them.
                logger.debug("hermes-android: thread_flags couldn't read replies: %s", exc)
                replies = {}
            for sid, tip in tips.items():
                reply = replies.get(tip)
                if isinstance(reply, str) and reply and not flags[sid].get("temporary"):
                    flags[sid]["reply"] = reply
    except Exception as exc:  # A missing or locked state.db: say so rather than fail the call.
        logger.debug("hermes-android: thread_flags failed: %s", exc)
        return {"error": "Hermes' session store can't be read right now"}
    return {"flags": flags}


def _session_id(p) -> str | None:
    sid = p.get("session_id") if isinstance(p, dict) else None
    return sid if isinstance(sid, str) and 0 < len(sid) <= 256 and sid.isprintable() and "/" not in sid else None


def archive_session(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.archive_session``: ``{session_id, archived: bool}`` →
    ``{archived, session_id}``. What session.archive does to a stored thread (methods_session.py):
    sets ``archived`` on it and its lineage, messages kept, and fires on_session_delete for an archive.
    Hermes v1.0.8's serve mode refuses session.archive (-32601, serve_handler_ledger.json "undecided"),
    so the app archives here instead."""
    p = params if isinstance(params, dict) else {}
    sid, archived = _session_id(p), p.get("archived")
    if sid is None or not isinstance(archived, bool):
        return {"error": "archive_session takes a session_id and archived true or false"}
    try:
        from persistence_assembly import open_persistence, profile_scope
        from session_retention import emit_session_deleted
        store = open_persistence(profile_scope())
        try:
            key = store.sessions.resolve_id(sid)
            if not key:
                return {"error": "That thread no longer exists.", "reason": "not_found"}
            change = store.sessions.set_archived(key, archived)
            emit_session_deleted(store.scope.profile_dir, change.archived_ids, reason="archive", primary=key)
        finally:
            store.close()
    except Exception as exc:
        logger.warning("hermes-android: archive_session failed: %s", exc)
        return {"error": "Hermes couldn't archive that thread right now"}
    return {"archived": archived, "session_id": str(key)}


def delete_session(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.delete_session``: ``{session_id}`` → ``{deleted}``. Deletes an archived
    thread for good, as session.delete does (methods_session.py, methods_onboarding.py
    _delete_unfinished_chat): refused while a turn holds it (SessionWriteGuarded), then the transcript
    files and retired media go. Only archived threads: the app deletes from its Archived list, and a
    thread open in a runtime is almost never archived. v1.0.8's serve mode refuses session.delete."""
    sid = _session_id(params)
    if sid is None:
        return {"error": "delete_session takes a session_id"}
    return _delete_thread(sid, archived_only=True)


_TEMPORARY = None


def _temporary():
    """The temporary threads (temporary.py), kept with this plugin's other files."""
    global _TEMPORARY
    if _TEMPORARY is None:
        _TEMPORARY = _submodule("temporary").Temporary(
            os.path.join(_home(), PLUGIN_ID, "temporary.json"), lambda sid: _delete_thread(sid, archived_only=False))
    return _TEMPORARY


def set_temporary(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.set_temporary``: ``{session_id}`` → ``{temporary}``. Marks a thread the
    app just started as temporary (temporary.py): nothing from it is saved as a memory or skill, and
    it's deleted once the user leaves it. There's no unmarking: a temporary thread stays one."""
    sid = _session_id(params)
    if sid is None:
        return {"error": "set_temporary takes a session_id"}
    return _temporary().mark(sid)


def end_temporary(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.end_temporary``: ``{session_id}`` → ``{deleted}``, or ``{pending}`` while
    Hermes still holds it (deleted later). Only a thread marked temporary: never any other."""
    sid = _session_id(params)
    if sid is None:
        return {"error": "end_temporary takes a session_id"}
    return _temporary().end(sid)


def temporary_tool_call(**kwargs):
    """Hermes' pre_tool_call hook: no saved memory or skill from a temporary thread."""
    return _temporary().pre_tool_call(**kwargs)


def _delete_thread(sid: str, archived_only: bool) -> dict:
    """Deletes thread ``sid`` as delete_session describes; ``archived_only`` refuses one not archived."""
    try:
        from hermes_constants import get_hermes_home
        from persistence.core.errors import SessionWriteGuarded
        from persistence_assembly import open_persistence, profile_scope
        from session_retention import after_sessions_removed
        from gateway.session_ingress_media import native_inputs_root
        store = open_persistence(profile_scope())
        try:
            key = store.sessions.resolve_id(sid)
            row = store.sessions.get(key) if key else None
            if not key or row is None:
                return {"error": "That thread is already gone.", "reason": "not_found"}
            if archived_only and not row.archived:
                return {"error": "Archive the thread before deleting it.", "reason": "not_archived"}
            try:
                removed = store.sessions.delete(key, refuse_guarded=True, media_root=str(native_inputs_root()))
            except SessionWriteGuarded:
                return {"error": "Hermes still has that thread open. Try again in a few minutes.", "reason": "still_open"}
            after_sessions_removed(store, store.scope.profile_dir, removed, reason="delete", primary=str(key),
                                   sessions_dir=get_hermes_home() / "sessions")
        finally:
            store.close()
    except Exception as exc:
        logger.warning("hermes-android: delete_session failed: %s", exc)
        return {"error": "Hermes couldn't delete that thread right now"}
    if not removed:
        return {"error": "That thread is already gone.", "reason": "not_found"}
    return {"deleted": sid}


#: A staged write's id (approval/write_approval.py): hex, as the bridge checks too. Never "all".
_WRITE_ID = re.compile(r"^[0-9a-f]{4,32}$")


def memory_verdict(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.memory_verdict``: ``{verdict: approve|reject, id}`` → ``{output}``,
    Hermes' own report of what it did."""
    p = params if isinstance(params, dict) else {}
    verdict, write_id = p.get("verdict"), p.get("id")
    if verdict not in ("approve", "reject") or not isinstance(write_id, str) or not _WRITE_ID.match(write_id):
        return {"error": "memory_verdict takes verdict approve or reject and one write's id"}
    try:
        from hermes_cli.write_approval_commands import handle_pending_subcommand
        store = None
        if verdict == "approve":
            from tools.memory_tool import load_on_disk_store
            store = load_on_disk_store()
        out = handle_pending_subcommand("memory", [verdict, write_id], memory_store=store)
    except Exception as exc:
        logger.warning("hermes-android: memory %s %s failed: %s", verdict, write_id, exc)
        return {"error": "Hermes couldn't apply that"}
    return {"output": out or ""}


def about(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.about``: no params → ``{"hermes": version, "commit": sha or None}``,
    the running Hermes' own version (``hermes_cli.version_info``), for the app's About section."""
    try:
        from hermes_cli.version_info import get_version_info
        info = get_version_info()
        return {"hermes": str(info.display_version), "commit": (info.commit or None) and str(info.commit)[:12]}
    except Exception as exc:  # an unknown version is not worth failing the call over
        logger.debug("hermes-android: about failed: %s", exc)
        return {"hermes": "unknown", "commit": None}


def register(ctx) -> None:
    global _ctx
    _ctx = ctx
    # Hermes' Matrix replies to a turn sent from the app are unreadable there; see matrixfix.py.
    _submodule("matrixfix").apply()
    # The turtle, as a pet Hermes' terminal and desktop can show (pet.py).
    _submodule("pet").install_in_hermes()
    ctx.register_hook("on_session_prompt", on_prompt)
    ctx.register_hook("on_session_prompt_settled", on_prompt_settled)
    ctx.register_hook("on_session_end", on_turn_end)
    ctx.register_hook("pre_tool_call", temporary_tool_call)
    ctx.register_rpc("set_temporary", set_temporary)
    ctx.register_rpc("end_temporary", end_temporary)
    _submodule("temporary").start_sweeping(_temporary())
    ctx.register_rpc("prompts", list_prompts)
    ctx.register_rpc("transcribe", transcribe)
    ctx.register_rpc("artifact", get_artifact)
    ctx.register_rpc("image", get_image)
    ctx.register_rpc("cron_runs", cron_runs)
    ctx.register_rpc("cron_jobs", cron_jobs)
    ctx.register_rpc("artifacts", list_artifacts)
    ctx.register_rpc("archive_artifact", archive_artifact)
    ctx.register_rpc("delete_artifact", delete_artifact)
    ctx.register_rpc("refresh_artifact", refresh_artifact)
    ctx.register_rpc("memory_verdict", memory_verdict)
    ctx.register_rpc("archived_sessions", archived_sessions)
    ctx.register_rpc("thread_flags", thread_flags)
    ctx.register_rpc("archive_session", archive_session)
    ctx.register_rpc("delete_session", delete_session)
    ctx.register_rpc("progress", list_progress)
    ctx.register_rpc("about", about)
    ctx.register_rpc("usage", usage)
    ctx.register_rpc("search_messages", search_messages)
    ctx.register_rpc("kanban", kanban)
    ctx.register_rpc("make_image", make_image)
    ctx.register_rpc("pictures", list_pictures)
    ctx.register_rpc("picture", get_picture)
    ctx.register_rpc("delete_picture", delete_picture)
    ctx.register_rpc("memory_status", memory_status)
    ctx.register_rpc("learning", learning)
    ctx.register_rpc("soul", soul)
    ctx.register_rpc("soul_write", soul_write)
    ctx.register_rpc("memory_change", memory_change)
    ctx.register_rpc("curator_pause", curator_pause)
    ctx.register_rpc("catalog", catalog)
    ctx.register_rpc("catalog_readme", catalog_readme)
    ctx.register_rpc("preview_file", preview_file)
    ctx.register_rpc("input_image", input_image)
    ctx.register_rpc("voice_status", voice_status)
    ctx.register_rpc("voice_session", voice_session)
    ctx.register_rpc("voice_release", voice_release)
    ctx.register_rpc("speak", speak)
    ctx.register_rpc("voice_sample", voice_sample)
    ctx.register_rpc("cron_run_of", cron_run_of)
    ctx.register_rpc("pull_request", pull_request)
    ctx.register_rpc("plugin_keys", plugin_keys)
    ctx.register_rpc("set_plugin_keys", set_plugin_keys)
    ctx.register_rpc("hermes_keys", hermes_keys)
    ctx.register_rpc("set_hermes_keys", set_hermes_keys)
    ctx.register_rpc("voice_settings", voice_settings)
    ctx.register_rpc("approval_rules", approval_rules)
    ctx.register_rpc("set_voice_settings", set_voice_settings)
    ctx.register_rpc("endpoints", endpoints)
    ctx.register_rpc("set_endpoint", set_endpoint)
    ctx.register_rpc("remove_endpoint", remove_endpoint)
    ctx.register_rpc("endpoint_prices", endpoint_prices)
    ctx.register_rpc("install", install)
    ctx.register_system_prompt_section("hermes-android", prompt_section, max_chars=2500)
    # Only where the app can show it: gateway sessions run with the CLI's toolsets.
    ctx.register_tool(
        name="show_artifact", toolset="hermes-android", schema=SHOW_ARTIFACT_SCHEMA, handler=show_artifact,
        description="Show the user a dashboard, document, page, diagram, chart, image or table in the Android app.",
        emoji="🖼️", default_platforms=("cli",),
    )
    ctx.register_tool(
        name="show_progress", toolset="hermes-android", schema=_progress().SCHEMA, handler=show_progress,
        description="Show the user a progress bar over this thread in the Android app, and keep it current.",
        emoji="📶", default_platforms=("cli",),
    )
    phone = _submodule("phone")
    for name, schema, emoji in (("location", phone.LOCATION_SCHEMA, "📍"), ("alarm", phone.ALARM_SCHEMA, "⏰"),
                                ("calendar_events", phone.CALENDAR_EVENTS_SCHEMA, "📅"),
                                ("add_calendar_event", phone.ADD_CALENDAR_EVENT_SCHEMA, "📅"), ("photo", phone.PHOTO_SCHEMA, "🖼️"),
                                ("tasker_tasks", phone.TASKER_TASKS_SCHEMA, "🤖"), ("tasker_run", phone.TASKER_RUN_SCHEMA, "🤖")):
        # Every platform: a routine's run is a cron session, and asks the phone in the background.
        ctx.register_tool(
            name=schema["name"], toolset="hermes-android-phone", schema=schema, handler=_phone_tool(name),
            description=schema["description"].split(". ")[0] + ".", emoji=emoji,
        )
    ctx.register_rpc("phone_ask", phone_ask)
    ctx.register_rpc("phone_answer", phone_answer)

