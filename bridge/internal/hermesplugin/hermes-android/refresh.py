"""Live dashboards: a dashboard's own script, run again without a model turn.

An artifact's record may name the script that draws it::

    "refresh": {"script": "weather.py", "every": 300, "inputs": [{"key": "city", "label": "City", ...}]}

Only this side writes that (the show_artifact tool, or a skill's script that keeps the artifact).
The phone names an artifact and gives values for the inputs it declares; it never sees or sends a
script, a path or a command. The script is held to what Hermes holds a script-only scheduled job
to, with Hermes' own checks (cron/scheduler_script.py): inside HERMES_HOME/scripts, no gateway
restarts, a scrubbed environment, output redacted. The agent can already schedule such a script, so
registering one here gives it nothing new. A key the script needs is named in the record and saved in
Hermes' own .env, asked of the user with the masked prompt Hermes uses for a skill's; never one Hermes
reads itself (keys.refusal). Inputs reach the script as JSON in an environment
variable, never as arguments or shell text.
"""
import contextlib
import json
import logging
import os
import re
import subprocess
import tempfile
import threading
import time

logger = logging.getLogger(__name__)

INPUTS_ENV = "HERMES_DASHBOARD_INPUTS"
INPUT_TYPES = ("text", "date", "number", "select")
MAX_INPUTS = 8
MAX_OPTIONS = 24
MAX_KEYS = 4
MAX_VALUE = 200
MAX_OUTPUT = 200_000  # MAX_ARTIFACT_CHARS
MIN_EVERY, DEFAULT_EVERY, MAX_EVERY = 30, 300, 86_400
#: Shorter than the app waits for an answer.
TIMEOUT_S = 20
#: However often it's asked to, a dashboard's script starts at most this often...
MIN_GAP_S = 5
#: ...and one that failed isn't tried again by itself for this long.
FAILED_GAP_S = 60

_ID = re.compile(r"^[A-Za-z0-9_-]{1,64}\Z")
_KEY = re.compile(r"^[A-Za-z][A-Za-z0-9_]{0,31}\Z")
_DATE = re.compile(r"^\d{4}-\d{2}-\d{2}\Z")

# Handlers run on Hermes' turn pool: a few scripts at once, and nobody waits in line for one.
_slots = threading.BoundedSemaphore(3)
_guard = threading.Lock()
_running: set = set()
_failed: dict = {}  # artifact id -> (when, why)


def _refusal(name):
    try:
        from . import keys
    except ImportError:  # loaded as a lone module in tests
        import keys  # type: ignore[no-redef]
    return keys.refusal(name)


def hermes_own(keys):
    """Why a script can't have one of ``keys``, or None: Hermes' own check on what a skill may declare.
    Beyond _refusal's list it knows the credentials of platform plugins, so it's made at each run."""
    from terminal_backends.env_passthrough import _is_hermes_provider_credential
    own = [k["name"] for k in keys if _is_hermes_provider_credential(k["name"])]
    return f"{', '.join(own)} is a credential of Hermes' own; a script can't have it" if own else None


def _parse_keys(given):
    if not isinstance(given, list) or len(given) > MAX_KEYS:
        return None, f"refresh.keys must be a list of at most {MAX_KEYS}"
    out = []
    for k in given:
        k = {"name": k} if isinstance(k, str) else k if isinstance(k, dict) else {}
        name, prompt = k.get("name"), k.get("prompt")
        if why := _refusal(name):
            return None, why
        entry = {"name": name}
        if isinstance(prompt, str) and prompt.strip():
            entry["prompt"] = prompt.strip()[:300]
        out.append(entry)
    return out, None


def _key_value(name: str):
    from hermes_cli.config import get_env_value
    return get_env_value(name) or ""


def ask_for_keys(spec, title: str) -> list:
    """Asks the user for the script's keys that aren't saved yet, as Hermes asks for a skill's
    (gateway/session_secret_prompt.py): a masked card, its value saved to .env and never shown to the
    model. Returns the names still missing: skipped, or a turn with nobody there to ask."""
    missing = [k for k in spec["keys"] if not _key_value(k["name"])]
    if not missing:
        return []
    try:
        from tools import skills_tool
        ask = skills_tool._turn_secret_capture.get()
    except (ImportError, AttributeError):
        ask = None
    for k in missing if ask else ():
        try:
            ask(k["name"], k.get("prompt") or f"Enter value for {k['name']}", {"required_for": f"the dashboard {title}"})
        except Exception:
            logger.warning("hermes-android: couldn't ask for %s", k["name"], exc_info=True)
    return [k["name"] for k in missing if not _key_value(k["name"])]


class ScriptError(Exception):
    """Why the script gave no dashboard, in words for the user."""


def parse_spec(raw):
    """``(spec, None)`` for a well-formed ``refresh``, else ``(None, why)``."""
    if not isinstance(raw, dict):
        return None, "refresh must be an object with a script"
    script = raw.get("script")
    if not isinstance(script, str) or not script.strip() or len(script) > 256 or not script.isprintable():
        return None, "refresh.script must name a file in Hermes' scripts folder"
    every = raw.get("every", DEFAULT_EVERY)
    if isinstance(every, bool) or not isinstance(every, (int, float)) or every != every:
        return None, "refresh.every must be a number of seconds"
    given = raw.get("inputs") or []
    if not isinstance(given, list) or len(given) > MAX_INPUTS:
        return None, f"refresh.inputs must be a list of at most {MAX_INPUTS}"
    inputs, seen = [], set()
    for i in given:
        key = i.get("key") if isinstance(i, dict) else None
        if not isinstance(key, str) or not _KEY.match(key) or key in seen:
            return None, "each refresh input needs its own key: a letter, then letters, digits or _"
        seen.add(key)
        options = i.get("options") or []
        if not isinstance(options, list) or len(options) > MAX_OPTIONS or not all(
                isinstance(o, str) and 0 < len(o.strip()) and len(o) <= MAX_VALUE for o in options):
            return None, f"input {key}: options must be at most {MAX_OPTIONS} short strings"
        kind = i.get("type") or ("select" if options else "text")
        if kind not in INPUT_TYPES or (kind == "select") != bool(options):
            return None, f"input {key}: type must be one of {', '.join(INPUT_TYPES)}; options are for select"
        label = i.get("label")
        entry = {"key": key, "label": label.strip()[:80] if isinstance(label, str) and label.strip() else key, "type": kind}
        if options:
            entry["options"] = options
        default = i.get("default")
        if default not in (None, ""):
            default = str(default)
            if why := _value_error(entry, default):
                return None, f"input {key}: its default {why}"
            entry["default"] = default
        inputs.append(entry)
    keys, why = _parse_keys(raw.get("keys") or [])
    if why:
        return None, why
    return {"script": script.strip(), "every": int(min(max(every, MIN_EVERY), MAX_EVERY)), "inputs": inputs, "keys": keys}, None


def _value_error(entry, value: str):
    if len(value) > MAX_VALUE or not value.isprintable():
        return "is too long or has odd characters"
    if entry["type"] == "select" and value not in entry["options"]:
        return "isn't one of the options"
    if entry["type"] == "date":
        try:
            if not _DATE.match(value):
                raise ValueError
            time.strptime(value, "%Y-%m-%d")
        except ValueError:
            return "isn't a date (YYYY-MM-DD)"
    if entry["type"] == "number" and not re.match(r"^-?\d{1,15}(\.\d{1,10})?\Z", value):
        return "isn't a number"
    return None


def spec_of(record):
    """The record's spec, checked again: a skill's script may have written it. None if it has none."""
    if not isinstance(record, dict) or record.get("kind") != "dashboard" or "refresh" not in record:
        return None
    return parse_spec(record["refresh"])[0]


def public(record):
    """What the app is told: how often, and which filters. Not which script."""
    spec = spec_of(record)
    return {"every": spec["every"], "inputs": spec["inputs"]} if spec else None


def defaults(spec) -> dict:
    return {i["key"]: i["default"] for i in spec["inputs"] if "default" in i}


def _values(spec, given):
    """``(values, None)`` with the defaults filled in, or ``(None, why)``. An empty value clears one."""
    values = defaults(spec)
    if given is None:
        return values, None
    known = {i["key"]: i for i in spec["inputs"]}
    if not isinstance(given, dict) or not set(given) <= set(known):
        return None, "This dashboard has no such filter"
    for key, value in given.items():
        if not isinstance(value, str):
            return None, "Filter values are text"
        value = value.strip()
        if not value:
            values.pop(key, None)
            continue
        if why := _value_error(known[key], value):
            return None, f"{known[key]['label']} {why}"
        values[key] = value
    return values, None


def _script(name: str):
    """Hermes' script runner and the checked path of script ``name``; ScriptError if it may not run."""
    try:
        from cron import lifecycle_guard, scheduler_script
        from terminal_backends.local import build_subprocess_env
        from tools.context import host_feature_refusal
    except ImportError as exc:
        raise ScriptError("This Hermes can't run a dashboard's script") from exc
    if refusal := host_feature_refusal("cron_scripts", "A dashboard's script"):
        raise ScriptError(str(refusal))
    path, why = scheduler_script._resolve_script_path(name)
    if path is None:
        raise ScriptError(why or "That script can't be run")
    try:
        lifecycle_guard.check_gateway_lifecycle(None, name)
    except ValueError as exc:  # GatewayLifecycleBlocked
        raise ScriptError(str(exc)) from exc
    return scheduler_script, build_subprocess_env, path


def check_script(name: str):
    """Why Hermes wouldn't run script ``name``, or None."""
    try:
        _script(name)
    except ScriptError as exc:
        return str(exc)
    return None


def _lower_priority(program: str) -> list:
    """Hermes 1.1's prefix (``nice``) that runs its own cron scripts below the gateway's CPU priority,
    so a busy dashboard script can't keep Hermes from answering chats. Empty where Hermes has none."""
    try:
        from hermes_cli._subprocess_compat import agent_job_prefix
    except ImportError:  # Hermes 1.0.8
        return []
    try:
        return list(agent_job_prefix(program=program))
    except Exception:  # noqa: BLE001 - a priority hint must never stop the script
        return []


def run_script(name: str, values: dict, keys=()) -> str:
    """What script ``name`` prints for ``values``; ScriptError with why it didn't work. It gets the
    ``keys`` it declares even where Hermes would hold them back as a plugin's secret."""
    runner, build_env, path = _script(name)
    argv, overlay, why = runner._script_argv(path)
    if argv is None:
        raise ScriptError(why or "That script can't be run")
    env = build_env(strip_launch_profile=True)
    env.update(overlay)
    env[INPUTS_ENV] = json.dumps(values)
    if keys and (why := hermes_own(keys)):
        raise ScriptError(why)
    secrets = {k["name"]: _key_value(k["name"]) for k in keys}
    if missing := [n for n, v in secrets.items() if not v]:
        raise ScriptError(f"It needs {', '.join(missing)}. Ask Hermes to set this dashboard up again to enter it")
    env.update(secrets)
    proc = subprocess.Popen([*_lower_priority(argv[0]), *argv], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            text=True, errors="replace", cwd=str(path.parent), env=env, start_new_session=True)
    try:
        out, err = proc.communicate(timeout=TIMEOUT_S)
    except subprocess.TimeoutExpired as exc:
        runner._terminate_cron_script_tree(proc)
        runner._drain_script_pipes(proc)
        raise ScriptError(f"Its script took over {TIMEOUT_S} seconds") from exc
    # Imported outside a try: output that can't be redacted isn't passed on.
    from agent.redact import redact_sensitive_text

    def clean(text):
        for value in secrets.values():
            if len(value) >= 6:
                text = text.replace(value, "***")
        return redact_sensitive_text(text)
    if proc.returncode != 0:
        last = [line.strip() for line in clean(err or "").splitlines() if line.strip()][-1:]
        raise ScriptError(f"Its script failed ({proc.returncode})" + (f": {last[0][:300]}" if last else ""))
    if len(out) > MAX_OUTPUT:
        raise ScriptError(f"Its script printed over {MAX_OUTPUT} characters")
    return clean(out.strip())


def _read(folder: str, artifact_id: str):
    with contextlib.suppress(OSError, ValueError):
        with open(os.path.join(folder, artifact_id + ".json"), encoding="utf-8") as f:
            record = json.load(f)
        if isinstance(record, dict) and record.get("id") == artifact_id:
            return record
    return None


def _write(folder: str, record: dict) -> None:
    fd, tmp = tempfile.mkstemp(dir=folder, suffix=".tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(record, f)
        os.replace(tmp, os.path.join(folder, record["id"] + ".json"))
    except BaseException:
        with contextlib.suppress(OSError):
            os.remove(tmp)
        raise


def refresh_artifact(params, folder: str, board_error, view, now=time.time) -> dict:
    """``{id, inputs?, force?}`` → ``{"artifact": ..., "problem"?: why, "refreshing"?: true}``.

    With the default inputs the result becomes the kept copy, which pins, widgets and other phones
    show; a copy younger than the dashboard's ``every`` is returned as it is unless ``force``. With
    other inputs the result is only returned. ``board_error`` checks a dashboard's JSON, and
    ``view`` makes a record into what the app is sent."""
    p = params if isinstance(params, dict) else {}
    artifact_id, force = p.get("id"), p.get("force", False)
    if not isinstance(artifact_id, str) or not _ID.match(artifact_id) or not isinstance(force, bool):
        return {"error": "refresh_artifact takes an id, and optional inputs and force"}
    record = _read(folder, artifact_id)
    if record is None:
        return {"error": "not_found"}
    spec = spec_of(record)
    if spec is None:
        return {"error": "not_live"}
    values, why = _values(spec, p.get("inputs"))
    if why:
        return {"error": why}
    kept = values == defaults(spec)
    if kept:
        age = now() - (_number(record.get("refreshed_at")))
        if 0 <= age < (MIN_GAP_S if force else spec["every"]):
            return {"artifact": view(record)}
        failed = _failed.get(artifact_id)
        if failed and not force and 0 <= now() - failed[0] < FAILED_GAP_S:
            return {"artifact": view(record), "problem": failed[1]}
    # The same view once at a time; a filter picked while the kept copy refreshes needn't wait for it.
    run = (artifact_id, json.dumps(values, sort_keys=True))
    with _guard:
        busy = run in _running or not _slots.acquire(blocking=False)
        if not busy:
            _running.add(run)
    if busy:
        # The run under way (another phone's, say) will leave its result for the next read.
        return {"artifact": view(record), "refreshing": True} if kept else {"problem": "Hermes is busy refreshing. Try again in a moment."}
    try:
        out = run_script(spec["script"], values, spec["keys"])
        if out and (why := board_error(out)):
            raise ScriptError(f"Its script printed something else: {why}")
        if not out and not kept:
            raise ScriptError("Its script printed nothing for these filters")
        if not kept:
            return {"artifact": view({**record, "content": out, "refreshed_at": now()})}
        _failed.pop(artifact_id, None)
        return {"artifact": view(_keep(folder, record, out, now()))}
    except ScriptError as exc:
        problem = str(exc)
    except Exception:
        logger.warning("hermes-android: refreshing %s failed", artifact_id, exc_info=True)
        problem = "Hermes couldn't run its script"
    finally:
        with _guard:
            _running.discard(run)
        _slots.release()
    if not kept:
        return {"problem": problem}
    _failed[artifact_id] = (now(), problem)
    return {"artifact": view(record), "problem": problem}


def _number(value) -> float:
    return float(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else 0.0


def _keep(folder: str, before: dict, out: str, at: float) -> dict:
    """Keeps what the script printed, unless the artifact was revised meanwhile. A script that
    printed nothing keeps the artifact itself, so what it left there stands."""
    record = _read(folder, before["id"])
    if record is None:
        return before  # deleted while its script ran: it stays deleted
    revised = any(record.get(k) != before.get(k) for k in ("version", "content", "refresh"))
    if out and revised:
        return record
    if out and out != record.get("content"):
        record["content"] = out
        record["version"] = int(_number(record.get("version"))) + 1
        record["updated_at"] = at
    record["refreshed_at"] = at
    _write(folder, record)
    return record
