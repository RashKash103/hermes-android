"""A plugin's keys: the variables its manifest asks for (``requires_env``, ``optional_env``).

``plugin.hermes-android.plugin_keys`` says which keys an installed plugin declares and whether each
is set (never a value); the app's socket may read it. ``plugin.hermes-android.set_plugin_keys`` saves
them to Hermes' ``.env`` as ``hermes plugins install`` does when it prompts, and is for the bridge
alone: the proxy doesn't pass it, and the bridge calls it only for a signed install request.

A key is saved only under a name the plugin's own manifest declares, and never under one Hermes
reads itself (reserved_env.txt, generated from Hermes' source by scripts/reserved-env.py): a key
from the phone can't become a model provider's key, a chat platform's token, or a switch such as
HERMES_YOLO_MODE.
"""
from __future__ import annotations

import re
from functools import lru_cache
from pathlib import Path

PLUGIN_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
ENV_NAME = re.compile(r"^[A-Z][A-Z0-9_]{1,63}$")
MAX_VALUE = 4096
MAX_KEYS = 16
RESERVED_FILE = Path(__file__).with_name("reserved_env.txt")


@lru_cache(maxsize=1)
def _reserved() -> tuple[frozenset, tuple]:
    exact, prefixes = set(), []
    for line in RESERVED_FILE.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if line.endswith("*"):
            prefixes.append(line[:-1])
        else:
            exact.add(line)
    return frozenset(exact), tuple(prefixes)


def refusal(name: str) -> str | None:
    """Why a plugin's key may not be stored under ``name``, or None when it may."""
    if not isinstance(name, str) or not ENV_NAME.match(name):
        return f"{name!r} isn't a variable name (A-Z, 0-9 and _)."
    exact, prefixes = _reserved()
    if name in exact or name.startswith(prefixes):
        return f"{name} is one Hermes reads itself; set it on Hermes' side."
    return None


def _plugin_dir(name: str) -> Path | None:
    """The user plugin ``name``'s folder under Hermes' plugins directory, or None."""
    if not isinstance(name, str) or not PLUGIN_NAME.match(name) or name in (".", ".."):
        return None
    from hermes_cli.plugins_cmd import _plugins_dir
    root = _plugins_dir().resolve()
    d = (root / name).resolve()
    return d if d.parent == root and d.is_dir() else None


def _specs(plugin_dir: Path) -> list[dict]:
    """The manifest's declared keys, as ``{name, description, url, secret, required}``."""
    from hermes_cli.plugins_cmd_install import _read_manifest_for_install
    manifest = _read_manifest_for_install(plugin_dir)
    out, seen = [], set()
    for field, required in (("requires_env", True), ("optional_env", False)):
        for entry in manifest.get(field) or []:
            spec = {"name": entry} if isinstance(entry, str) else entry if isinstance(entry, dict) else {}
            name = spec.get("name")
            if not isinstance(name, str) or name in seen:
                continue
            seen.add(name)
            url = spec.get("url")
            out.append({
                "name": name,
                "description": str(spec.get("description") or "")[:300],
                "url": url if isinstance(url, str) and url.startswith("https://") else "",
                "secret": bool(spec.get("secret", True)),
                "required": required,
            })
    return out


def plugin_keys(params=None, **_ignored) -> dict:
    """``{plugin, keys: [{name, description, url, secret, required, set, refused?}]}``."""
    name = (params or {}).get("name") if isinstance(params, dict) else None
    d = _plugin_dir(name)
    if d is None:
        return {"error": f"{name!r} isn't one of the plugins installed in Hermes."}
    try:
        specs = _specs(d)
    except Exception as exc:  # noqa: BLE001 - a broken manifest is the plugin's problem, said plainly
        return {"error": f"Couldn't read {name}'s manifest: {exc}"[:300]}
    from hermes_cli.config import get_env_value
    keys = []
    for spec in specs:
        why = refusal(spec["name"])
        keys.append({**spec, "set": bool(get_env_value(spec["name"])) if why is None else False,
                     **({"refused": why} if why else {})})
    return {"plugin": name, "keys": keys}


def set_plugin_keys(params=None, **_ignored) -> dict:
    """Saves ``values`` ({NAME: value}) for plugin ``name``. ``{saved: [...]}`` or ``{error}``."""
    if not isinstance(params, dict):
        return {"error": "Not a request."}
    name, values = params.get("name"), params.get("values")
    if not isinstance(values, dict) or not values or len(values) > MAX_KEYS:
        return {"error": "No keys to save."}
    d = _plugin_dir(name)
    if d is None:
        return {"error": f"{name!r} isn't one of the plugins installed in Hermes."}
    try:
        declared = {s["name"] for s in _specs(d)}
    except Exception as exc:  # noqa: BLE001
        return {"error": f"Couldn't read {name}'s manifest: {exc}"[:300]}
    # Every name is checked before any is saved: a request saves all of its keys or none.
    for key, value in values.items():
        if key not in declared:
            return {"error": f"{name} doesn't ask for {key}."}
        why = refusal(key)
        if why:
            return {"error": why}
        if not isinstance(value, str) or not value or len(value) > MAX_VALUE or "\n" in value or "\r" in value:
            return {"error": f"{key}'s value isn't one line of text."}
    from hermes_cli.config import require_env_writable, save_env_value
    try:
        for key in values:
            require_env_writable(key, "set")
        for key, value in values.items():
            save_env_value(key, value)
    except (ValueError, OSError) as exc:
        return {"error": str(exc)[:300]}
    return {"saved": sorted(values)}
