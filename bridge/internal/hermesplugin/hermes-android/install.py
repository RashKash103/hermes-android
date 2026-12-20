"""``plugin.hermes-android.install``: the bridge's installer, handed to a command of the operator's.

The bridge sends an install request here when its HERMES_BRIDGE_INSTALLER is
``plugin:hermes-android`` (contract/installer.md). This module knows nothing about how a setup keeps
its config: it runs the command named by HERMES_ANDROID_INSTALLER_COMMAND, set where Hermes is
deployed (so Hermes itself can't change it), gives it the request as JSON on stdin and returns the
JSON result it prints. A key in the request is only ever the bridge's ciphertext (``key_age``).
Without the variable, every request is refused.
"""
from __future__ import annotations

import json
import os
import shlex
import subprocess

COMMAND_ENV = "HERMES_ANDROID_INSTALLER_COMMAND"
TIMEOUT = 120
STATUSES = ("applied", "proposed", "failed")


def _failed(message: str) -> dict:
    return {"status": "failed", "message": message}


def install(params=None, **_ignored) -> dict:
    if not isinstance(params, dict) or "key" in params:
        return _failed("Not an install request.")
    command = os.environ.get(COMMAND_ENV, "").strip()
    if not command:
        return _failed(f"No installer command: set {COMMAND_ENV} where Hermes runs.")
    try:
        argv = shlex.split(command)
        done = subprocess.run(argv, input=json.dumps(params), capture_output=True, text=True,
                              timeout=TIMEOUT, check=False)
    except subprocess.TimeoutExpired:
        return _failed("The installer took too long.")
    except (OSError, ValueError) as exc:
        return _failed(f"The installer couldn't run: {exc}")
    out = done.stdout.strip().splitlines()
    try:
        result = json.loads(out[-1]) if out else None
    except ValueError:
        result = None
    if not isinstance(result, dict) or result.get("status") not in STATUSES:
        tail = (done.stderr.strip().splitlines() or ["no output"])[-1][:300]
        return _failed(f"The installer failed: {tail}")
    message = result.get("message")
    url = result.get("url")
    return {
        "status": result["status"],
        "message": message[:2000] if isinstance(message, str) else "",
        **({"url": url} if isinstance(url, str) and url.startswith("https://") else {}),
    }
