"""Hermes' voice settings, for the app's voice screen.

``plugin.hermes-android.voice_settings`` reads them: each setting on voice_settings.json with its
value now and what it may be set to. The app's socket may call it. ``set_voice_settings`` saves
some of them, for the bridge alone (a signed request of kind ``voice``): only settings on that list,
only to one of their choices or to a plain voice name, merged into config.yaml the way Hermes'
dashboard saves (``save_config(..., merge_existing=True)``), all or none.
"""
from __future__ import annotations

import json
import re
from functools import lru_cache
from pathlib import Path

SETTINGS_FILE = Path(__file__).with_name("voice_settings.json")
# A voice's name or ID: never a path, an address or anything a shell or YAML would read specially.
VOICE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9 ._:-]{0,79}$")
LANGUAGE = re.compile(r"^[a-z]{2,3}(-[A-Za-z0-9]{2,8})?$")
MAX_CHANGES = 24


@lru_cache(maxsize=1)
def specs() -> tuple[dict, ...]:
    """The settings the phone may change, in the file's order."""
    return tuple(json.loads(SETTINGS_FILE.read_text(encoding="utf-8"))["settings"])


def refusal(key, value) -> str | None:
    """Why ``key`` may not be set to ``value`` from the phone, or None when it may."""
    spec = next((s for s in specs() if s["key"] == key), None)
    if spec is None:
        return f"{key!r} isn't one of the voice settings the phone may change."
    if not isinstance(value, str):
        return f"{key} takes text."
    if "choices" in spec:
        return None if value in spec["choices"] else f"{key} must be one of {', '.join(spec['choices'])}."
    if spec.get("language"):
        return None if LANGUAGE.match(value) else f"{key} must be a language code, like en or pt-BR."
    return None if VOICE.match(value) else f"{key} must be a voice's name: letters, digits, spaces, '.', '_', ':' or '-'."


def _get(config: dict, key: str):
    node = config
    for part in key.split("."):
        if not isinstance(node, dict):
            return None
        node = node.get(part)
    return node


def voice_settings(params=None, **_ignored) -> dict:
    """``{settings: [{key, group, label, value, default, choices?, suggest?, when?, language?}], managed}``."""
    from hermes_cli.config import is_managed, load_config_readonly
    config = load_config_readonly()
    out = []
    for spec in specs():
        value = _get(config, spec["key"])
        out.append({**spec, "value": value if isinstance(value, str) else ("" if value is None else str(value))})
    return {"settings": out, "managed": bool(is_managed())}


def set_voice_settings(params=None, **_ignored) -> dict:
    """Saves ``values`` ({key: value}), only settings on the list. ``{saved: [...]}`` or ``{error}``."""
    values = params.get("values") if isinstance(params, dict) else None
    if not isinstance(values, dict) or not values or len(values) > MAX_CHANGES:
        return {"error": "No settings to save."}
    # Every one is checked before any is saved: a request saves all of them or none.
    for key, value in values.items():
        why = refusal(key, value)
        if why:
            return {"error": why}
    from hermes_cli.config import is_managed, save_config
    from hermes_cli.config_store import managed_key_refusal
    if is_managed():
        return {"error": "Hermes' settings are managed elsewhere here, so the phone can't change them."}
    for key in values:
        why = managed_key_refusal(key, "set")
        if why:
            return {"error": str(why)[:300]}
    patch: dict = {}
    for key, value in values.items():
        node = patch
        *path, last = key.split(".")
        for part in path:
            node = node.setdefault(part, {})
        node[last] = value
    try:
        save_config(patch, merge_existing=True)
    except (ValueError, OSError) as exc:
        return {"error": str(exc)[:300]}
    return {"saved": sorted(values)}
