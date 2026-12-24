"""``plugin.hermes-android.pull_request`` ``{url}``: a GitHub pull request, for a card in a thread.

Hermes reads it with its own GitHub access (hermes_cli.github_api: GITHUB_TOKEN, GH_TOKEN or the gh
CLI's login, else anonymous), so the phone and the bridge never hold a GitHub credential. Only GET
requests, only to api.github.com, only for a URL of the form
``https://github.com/<owner>/<repo>/pull/<number>``. The answer carries the pull request's own
fields and a count of its checks; never the token, or where it came from.
"""
from __future__ import annotations

import json
import re
import time
import urllib.error
import urllib.request

API = "https://api.github.com"
PR_URL = re.compile(r"^https://github\.com/([A-Za-z0-9-]{1,39})/([A-Za-z0-9._-]{1,100})/pull/(\d{1,9})/?$")
TIMEOUT = 10
CACHE_SECONDS = 60
MAX_TITLE = 300

_cache: dict[str, tuple[float, dict]] = {}


def _token():
    try:
        from hermes_cli.github_api import github_token  # noqa: PLC0415
    except ImportError:
        return None
    try:
        return github_token()
    except Exception:  # noqa: BLE001 - no token is fine: GitHub answers public repositories anonymously
        return None


def _get(path: str, token) -> dict:
    req = urllib.request.Request(API + path, headers={
        "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28", "User-Agent": "hermes-android-plugin",
    })
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:  # noqa: S310 - fixed https host
        return json.loads(resp.read(2 * 1024 * 1024))


def _checks(owner: str, repo: str, sha: str, get) -> dict:
    """Counts of the head commit's check runs and commit statuses: passed, failed, running."""
    counts = {"passed": 0, "failed": 0, "running": 0}
    try:
        runs = get(f"/repos/{owner}/{repo}/commits/{sha}/check-runs?per_page=100").get("check_runs", [])
    except Exception:  # noqa: BLE001 - checks are extra; the card stands without them
        runs = []
    for r in runs:
        if r.get("status") != "completed":
            counts["running"] += 1
        elif r.get("conclusion") in ("success", "neutral", "skipped"):
            counts["passed"] += 1
        else:
            counts["failed"] += 1
    try:
        statuses = get(f"/repos/{owner}/{repo}/commits/{sha}/status").get("statuses", [])
    except Exception:  # noqa: BLE001
        statuses = []
    for s in statuses:
        state = s.get("state")
        counts["passed" if state == "success" else "running" if state == "pending" else "failed"] += 1
    return counts


def _failure(exc: BaseException) -> str:
    if isinstance(exc, urllib.error.HTTPError):
        if exc.code == 404:
            return "GitHub has no such pull request, or Hermes' GitHub access can't see it."
        if exc.code in (403, 429):
            return "GitHub is limiting requests from Hermes. Try again later, or give Hermes a GITHUB_TOKEN."
        if exc.code == 401:
            return "GitHub refused Hermes' GitHub token."
        return f"GitHub answered {exc.code}."
    return "Hermes couldn't reach GitHub."


def pull_request(params=None, *, get=None, now=time.monotonic, **_ignored) -> dict:
    """``{url, repo, number, title, state, author, additions, deletions, files, comments, updated_at, checks}`` or ``{error}``."""
    params = params if isinstance(params, dict) else {}
    url = params.get("url")
    m = PR_URL.match(url) if isinstance(url, str) else None
    if not m:
        return {"error": "url must be a GitHub pull request: https://github.com/<owner>/<repo>/pull/<number>"}
    owner, repo, number = m.group(1), m.group(2), int(m.group(3))
    if repo in (".", ".."):
        return {"error": "url must be a GitHub pull request: https://github.com/<owner>/<repo>/pull/<number>"}
    key = f"{owner}/{repo}#{number}".lower()
    hit = _cache.get(key)
    if hit and now() - hit[0] < CACHE_SECONDS:
        return hit[1]
    if get is None:
        token = _token()
        get = lambda path: _get(path, token)  # noqa: E731
    try:
        pr = get(f"/repos/{owner}/{repo}/pulls/{number}")
    except Exception as exc:  # noqa: BLE001
        return {"error": _failure(exc)}
    state = "merged" if pr.get("merged_at") else "draft" if pr.get("draft") and pr.get("state") == "open" else pr.get("state", "open")
    sha = (pr.get("head") or {}).get("sha")
    out = {
        "url": f"https://github.com/{owner}/{repo}/pull/{number}",
        "repo": f"{owner}/{repo}",
        "number": number,
        "title": str(pr.get("title") or "")[:MAX_TITLE],
        "state": state if state in ("open", "draft", "merged", "closed") else "open",
        "author": str((pr.get("user") or {}).get("login") or ""),
        "additions": int(pr.get("additions") or 0),
        "deletions": int(pr.get("deletions") or 0),
        "files": int(pr.get("changed_files") or 0),
        "comments": int(pr.get("comments") or 0) + int(pr.get("review_comments") or 0),
        "updated_at": str(pr.get("updated_at") or ""),
        "checks": _checks(owner, repo, sha, get) if isinstance(sha, str) and re.fullmatch(r"[0-9a-f]{40}", sha) else None,
    }
    _cache[key] = (now(), out)
    if len(_cache) > 200:
        _cache.pop(next(iter(_cache)))
    return out
