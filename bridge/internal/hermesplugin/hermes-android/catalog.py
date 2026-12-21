"""Hermes' curated plugin catalog, searchable from the app's Plugins & MCP screen.

The catalog is thousands of entries, too many to send a phone whole, so the app asks for one page
of matches at a time. Hermes' own loader reads it (its cache, then the live feed, then the copy
shipped with Hermes) and its kill list keeps removed plugins out, as ``hermes plugins install``
does. Read-only: installing goes through the bridge's signed install endpoint, never through here.
"""
from __future__ import annotations

import logging
import posixpath
import re
from urllib.parse import urlsplit

logger = logging.getLogger(__name__)

#: Entries one answer carries at most.
MAX_LIMIT = 50
#: Characters of a description one entry carries.
MAX_DESCRIPTION = 1500
#: Bytes of a README the app gets at most; a longer one is cut at a line and says so.
MAX_README = 150_000
#: Screenshots one entry carries at most (Hermes' catalog allows six).
MAX_SCREENSHOTS = 6
#: Image hosts the catalog allows (hermes_cli.plugin_catalog.IMAGE_HOSTS): pictures come only from these.
_IMAGE_HOSTS = ("raw.githubusercontent.com", "github.com")
_IMAGE_HOST_SUFFIX = ".githubusercontent.com"
#: A repo whose README the app can show: GitHub or GitLab, as Hermes' Marketplace pages do.
_FORGE_REPO = re.compile(r"^https://(github\.com|gitlab\.com)/([^/\s]+)/([^/\s#?]+?)(?:\.git)?/?$")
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


def _image(url) -> str:
    """``url`` if it's an https picture on a host the catalog allows, else ""."""
    url = _str(url, 700)
    parts = urlsplit(url)
    host = (parts.hostname or "").lower()
    ok = parts.scheme == "https" and bool(host) and (host in _IMAGE_HOSTS or host.endswith(_IMAGE_HOST_SUFFIX))
    return url if ok else ""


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
        "image": _image(getattr(e, "image", "")),
        "screenshots": [u for u in map(_image, getattr(e, "screenshots", None) or []) if u][:MAX_SCREENSHOTS],
        "readme": bool(getattr(e, "readme", False)) and _tree(e) is not None,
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


class _Tree:
    """Where a catalog entry's files are at its pinned commit: ``raw`` and ``blob`` are the repo's root
    for the file itself and for its page; ``folder`` is the plugin's folder in it ("" or "sub/")."""

    def __init__(self, raw: str, blob: str, folder: str):
        self.raw, self.blob, self.folder = raw, blob, folder

    @property
    def readme(self) -> str:
        return f"{self.raw}{self.folder}README.md"

    def resolve(self, target: str, image: bool) -> str:
        """``target`` as an absolute URL: a path in the repo resolves against the pinned tree
        (pictures to the file, links to its page); anything else stays as it is."""
        if re.match(r"^[a-z][a-z0-9+.-]*:", target, re.I) or target.startswith(("#", "//")):
            return target
        path, hash_, frag = target.partition("#")
        joined = path.lstrip("/") if path.startswith("/") else posixpath.join(self.folder, path)
        joined = posixpath.normpath(joined) if joined else ""
        if joined in (".", "") or joined.startswith(".."):
            joined = ""
        return (self.raw if image else self.blob) + joined + hash_ + frag


def _tree(e) -> _Tree | None:
    """The pinned tree of a GitHub or GitLab entry, or None for a forge the app can't show; the
    README sits where Hermes' Marketplace looks for it."""
    m = _FORGE_REPO.match(getattr(e, "repo", "") or "")
    sha = getattr(e, "sha", "") or ""
    if not m or not re.fullmatch(r"[0-9a-f]{40}", sha):
        return None
    host, owner, name = m.groups()
    sub = (getattr(e, "subdir", "") or "").strip("/")
    folder = f"{sub}/" if sub else ""
    if host == "github.com":
        return _Tree(f"https://raw.githubusercontent.com/{owner}/{name}/{sha}/", f"https://github.com/{owner}/{name}/blob/{sha}/", folder)
    return _Tree(f"https://gitlab.com/{owner}/{name}/-/raw/{sha}/", f"https://gitlab.com/{owner}/{name}/-/blob/{sha}/", folder)


_IMG_TAG = re.compile(r"<img\b[^>]*>", re.I)
_ATTR = re.compile(r"""\b(src|alt)\s*=\s*(?:"([^"]*)"|'([^']*)')""", re.I)
_TAG = re.compile(r"</?[A-Za-z][^<>]*>")
_COMMENT = re.compile(r"<!--.*?-->", re.S)
_FENCE = re.compile(r"^\s*(```|~~~)")
_INLINE = re.compile(r"(!?)\[((?:[^\[\]]|\[[^\]]*\])*)\]\(\s*<?([^)\s>]+)>?((?:\s+\"[^\"]*\")?)\s*\)")
_REFERENCE = re.compile(r"^(\s{0,3}\[[^\]]+\]:\s*)<?(\S+?)>?(\s.*)?$")
_PICTURE = re.compile(r"\.(png|jpe?g|gif|webp|svg)(\?.*)?$", re.I)


def _clean(text: str, tree: _Tree) -> str:
    """The README as the app shows it: raw HTML dropped, as Hermes' Marketplace does, except that an
    ``<img>`` becomes a markdown picture; relative links and pictures point into the pinned tree."""
    def img(m) -> str:
        attrs = {k.lower(): a or b for k, a, b in _ATTR.findall(m.group(0))}
        src = attrs.get("src", "").strip()
        return f"![{attrs.get('alt', '').strip()}]({tree.resolve(src, True)})" if src else ""

    def inline(m) -> str:
        image = m.group(1) == "!"
        return f"{m.group(1)}[{m.group(2)}]({tree.resolve(m.group(3), image)}{m.group(4)})"

    out, fenced = [], False
    for line in _COMMENT.sub("", text).split("\n"):
        if _FENCE.match(line):
            fenced = not fenced
            out.append(line)
            continue
        if fenced:
            out.append(line)
            continue
        line = _TAG.sub("", _IMG_TAG.sub(img, line))
        ref = _REFERENCE.match(line)
        if ref:
            target = ref.group(2)
            line = ref.group(1) + tree.resolve(target, bool(_PICTURE.search(target))) + (ref.group(3) or "")
        else:
            line = _INLINE.sub(inline, line)
        out.append(line)
    return re.sub(r"\n{3,}", "\n\n", "\n".join(out)).strip() + "\n"


def catalog_readme(params=None, fetch=None, **_ignored) -> dict:
    """``plugin.hermes-android.catalog_readme``: ``{name}`` → the catalog plugin's README at its
    pinned commit, for the app's plugin page: ``{name, markdown, url, truncated}``, or ``{error}``.
    Hermes fetches it (the phone never loads a URL the catalog names) with the image fetcher's care.
    Read-only."""
    p = params if isinstance(params, dict) else {}
    name = _str(p.get("name"), 64)
    if not name:
        return {"error": "Say which plugin."}
    try:
        entry = next((e for e in _entries() if e.name == name), None)
    except Exception:  # noqa: BLE001
        logger.exception("hermes-android: plugin catalog unreadable")
        return {"error": "Hermes couldn't read its plugin catalog"}
    if entry is None:
        return {"error": f"'{name}' isn't in Hermes' plugin catalog."}
    tree = _tree(entry) if getattr(entry, "readme", False) else None
    if tree is None:
        return {"error": "This plugin has no README to show here."}
    if fetch is None:
        from importlib import import_module
        images = import_module(f"{__package__}.images") if __package__ else import_module("images")
        fetch = images.get
    try:
        data = fetch(tree.readme, "text/plain, text/markdown, */*", MAX_README)
    except ValueError as e:
        return {"error": f"Couldn't get its README: {e}."}
    except OSError:
        return {"error": "Couldn't reach where its README is."}
    truncated = len(data) > MAX_README
    if truncated:
        data = data[:MAX_README].rsplit(b"\n", 1)[0]
    text = data.decode("utf-8", "replace")
    return {"name": entry.name, "markdown": _clean(text, tree), "url": f"{tree.blob}{tree.folder}README.md", "truncated": truncated}
