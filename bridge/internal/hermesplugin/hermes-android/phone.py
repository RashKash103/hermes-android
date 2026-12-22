"""The phone's own abilities as Hermes tools (docs/device.md, "Phone tools").

A tool here asks this plugin's "desktop half" with ``ctx.request_client``: Hermes sends the thread's
viewers ``plugin.request {plugin, name, payload}`` one at a time (gateway/session_plugin_rpc.py), and
the Android app showing the thread answers it, after asking its user. Desktop and terminal viewers
have no such half and pass it on. The answer is data for the model, never an approval: the bridge
lets the app answer only these names, in their shape (bridge/internal/proxy/phonetools.go).
"""

from __future__ import annotations

import json

# The phone asks its user and may wait on biometrics, so give it time; Hermes allows up to 600 s.
TIMEOUT_S = 180.0

LOCATION_SCHEMA = {
    "name": "phone_location",
    "description": (
        "Ask the user's phone, the Hermes Android app showing this thread, where it is now. The phone asks "
        "the user first and they may say no. Call it only when where they are matters to what they asked "
        "(what's nearby, the weather there, how to get somewhere, the time zone), never just in case. "
        "Returns latitude, longitude, accuracy_m (the fix's radius in metres), age_s (how old the fix is) "
        "and, when the phone can tell, a street address."
    ),
    "parameters": {
        "type": "object",
        "properties": {
            "why": {
                "type": "string",
                "description": "One short line the phone shows the user: what you'll use their location for.",
            },
        },
        "required": ["why"],
    },
}


def _fix(value) -> dict | None:
    """The phone's answer as the tool gives it, or None for one that isn't a location."""
    if not isinstance(value, dict):
        return None
    lat, lon = value.get("latitude"), value.get("longitude")
    if isinstance(lat, bool) or isinstance(lon, bool) or not isinstance(lat, (int, float)) or not isinstance(lon, (int, float)):
        return None
    if not (-90 <= lat <= 90 and -180 <= lon <= 180):
        return None
    out = {"latitude": round(float(lat), 6), "longitude": round(float(lon), 6)}
    for key in ("accuracy_m", "age_s"):
        v = value.get(key)
        if isinstance(v, (int, float)) and not isinstance(v, bool) and v >= 0:
            out[key] = round(float(v))
    address = value.get("address")
    if isinstance(address, str) and address.strip():
        out["address"] = address.strip()[:300]
    return out


def location(ctx, args, session_id) -> str:
    """The ``phone_location`` tool: the phone's answer, or why there's none."""
    if ctx is None or not isinstance(session_id, str) or not session_id:
        return json.dumps({"error": "No phone is showing this thread."})
    why = args.get("why") if isinstance(args, dict) else None
    why = why.strip()[:200] if isinstance(why, str) else ""
    try:
        value = ctx.request_client(session_id, "location", {"why": why}, timeout=TIMEOUT_S)
    except Exception as e:  # PluginClientRequestError: declined, no phone open on it, or out of time
        return json.dumps({"error": _why_not(str(e))})
    fix = _fix(value)
    if fix is None:
        return json.dumps({"error": "The phone's answer wasn't a location."})
    return json.dumps(fix)


def _why_not(message: str) -> str:
    if message.startswith("No Hermes window"):
        return ("No phone answered: the Hermes app isn't open on this thread, or the user didn't answer in time. "
                "Ask the user where they are instead.")
    return (message or "The phone didn't share its location.")[:300]
