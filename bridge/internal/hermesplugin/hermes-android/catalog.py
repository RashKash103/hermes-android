"""Hermes' curated plugin catalog, searchable from the app's Plugins & MCP screen.

The catalog is thousands of entries, too many to send a phone whole, so the app asks for one page
of matches at a time. Hermes' own loader reads it (its cache, then the live feed, then the copy
shipped with Hermes) and its kill list keeps removed plugins out, as ``hermes plugins install``
does. Read-only: installing goes through the bridge's signed install endpoint, never through here.
"""
from __future__ import annotations

import logging

logger = logging.getLogger(__name__)

#: Entries one answer carries at most.
MAX_LIMIT = 50
#: Characters of a description one entry carries.
MAX_DESCRIPTION = 1500
#: Official first, then verified, then community.
_TIER_ORDER = {"official": 0, "verified": 1}


def _str(value, limit=300) -> str:
    return value.strip()[:limit] if isinstance(value, str) else ""


def _refused(name: str) -> bool:
    try:
        from . import keys
    except ImportError:
        import keys  # type: ignore[no-redef]
    return keys.refusal(name) is not None


def _entries() -> list:
    from hermes_cli.plugin_catalog import load_catalog_live, match_removed, resolved_removed_entries

    entries = load_catalog_live() or []
    removed = resolved_removed_entries() if entries else []
    # Hermes runs on Linux here: a plugin for other systems only (a desktop app's) can't run.
    return [e for e in entries if not (match_removed(e.name, removed) or match_removed(e.repo, removed))
            and (not getattr(e, "platforms", None) or "linux" in e.platforms)]


def _view(e) -> dict:
    caps = getattr(e, "capabilities", None)
    env = []
    for v in getattr(caps, "requires_env", None) or []:
        name = v if isinstance(v, str) else v.get("name") if isinstance(v, dict) else None
        if isinstance(name, str) and name and name not in env:
            env.append(_str(name, 100))
    env = env[:10]
    source = e.install_identifier() if callable(getattr(e, "install_identifier", None)) else e.repo
    return {
        "name": _str(e.name, 64),
        "title": _str(getattr(e, "title", ""), 100),
        # What `hermes plugins install` takes: the repo, with "#subdir" for a plugin in a folder.
        "source": _str(source, 700),
        "repo": _str(e.repo, 500),
        "sha": _str(e.sha, 40),
        "subdir": _str(getattr(e, "subdir", ""), 200),
        "description": " ".join(_str(e.description, MAX_DESCRIPTION).split()),
        "maintainer": _str(e.maintainer, 100),
        "tier": _str(e.tier, 20) or "community",
        "category": _str(e.category, 20),
        "version": _str(getattr(e, "version", ""), 40),
        "docs_url": _str(getattr(e, "docs_url", ""), 500),
        "requires_env": env,
        # Those Hermes reads itself: the app can't set them, so it says to set them on Hermes' side.
        "reserved_env": [v for v in env if _refused(v)],
        "known_issues": [" ".join(_str(v, 500).split()) for v in (getattr(e, "known_issues", None) or [])][:5],
    }


def catalog(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.catalog``: ``{query?, category?, offset?, limit?}`` → one page of
    catalog plugins matching every word of ``query`` (in the name, description or maintainer), in
    ``category`` if given, official and verified first: ``{entries[], total, categories{name: n}}``.
    ``categories`` counts the query's matches in each category. Unreadable catalog → ``{error}``."""
    p = params if isinstance(params, dict) else {}
    words = [w for w in _str(p.get("query"), 100).lower().split() if w]
    category = _str(p.get("category"), 20)
    offset = p.get("offset", 0)
    limit = p.get("limit", 20)
    if not isinstance(offset, int) or isinstance(offset, bool) or offset < 0:
        offset = 0
    if not isinstance(limit, int) or isinstance(limit, bool) or limit < 1:
        limit = 20
    limit = min(limit, MAX_LIMIT)
    try:
        entries = _entries()
    except Exception:  # noqa: BLE001 - the screen says why instead of failing the call
        logger.exception("hermes-android: plugin catalog unreadable")
        return {"error": "Hermes couldn't read its plugin catalog"}
    if not entries:
        return {"error": "Hermes' plugin catalog isn't available right now"}

    def hit(e) -> bool:
        text = f"{e.name} {getattr(e, 'title', '')} {e.description} {e.maintainer}".lower()
        return all(w in text for w in words)

    matches = [e for e in entries if hit(e)]
    categories: dict = {}
    for e in matches:
        categories[e.category] = categories.get(e.category, 0) + 1
    if category:
        matches = [e for e in matches if e.category == category]
    matches.sort(key=lambda e: (_TIER_ORDER.get(e.tier, 2), e.name))
    return {
        "entries": [_view(e) for e in matches[offset:offset + limit]],
        "total": len(matches),
        "categories": categories,
    }
