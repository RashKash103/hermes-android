"""Read-only views of Hermes for the app's Usage and Memory & Learning screens.

Hermes' own dashboard serves these over its web API (``/api/analytics/usage``, ``/api/memory``,
``/api/curator``), which stays inside the pod. The gateway has no RPC for them, so the plugin reads
the same stores the dashboard does: the session database's usage tables, the built-in memory files
and the curator's state file. Nothing here writes, runs a model or reaches the network.
"""
from __future__ import annotations

import re
import logging
import time

logger = logging.getLogger(__name__)

#: The longest window usage reads, as the dashboard allows.
MAX_DAYS = 365
#: Rows of a list (models, skills, tools, aux tasks) one answer carries at most.
MAX_ROWS = 25
_MEMORY_FILES = (("MEMORY.md", "memory"), ("USER.md", "user"))


def _num(value) -> float:
    return float(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else 0.0


def _row(row: dict, keys: tuple) -> dict:
    return {k: _num(row.get(k)) for k in keys}


_DAY_KEYS = ("input_tokens", "output_tokens", "cache_read_tokens", "reasoning_tokens",
             "estimated_cost", "actual_cost", "sessions", "api_calls")
_MODEL_KEYS = ("input_tokens", "output_tokens", "estimated_cost", "sessions", "api_calls")
_AUX_KEYS = ("input_tokens", "output_tokens", "estimated_cost", "api_calls")


def usage(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.usage``: ``{days?: 1-365}`` (default 30) → the window's spend and
    volume: ``{days, totals, daily[], models[], tasks[], skills[], tools[]}``. Costs are Hermes'
    list-price estimates (``estimated_cost``) and what a provider reported (``actual_cost``)."""
    p = params if isinstance(params, dict) else {}
    days = p.get("days", 30)
    if isinstance(days, bool) or not isinstance(days, int) or not 1 <= days <= MAX_DAYS:
        return {"error": f"usage takes an optional days, 1-{MAX_DAYS}"}
    cutoff = time.time() - days * 86400
    try:
        from hermes_constants import get_hermes_home
        from persistence_assembly import open_persistence_reader
        with open_persistence_reader(get_hermes_home()) as reader:
            analytics = reader.usage_analytics
            totals = analytics.session_usage_totals(started_after=cutoff)
            daily = analytics.daily_usage(started_after=cutoff)
            models = analytics.session_usage_by_model(started_after=cutoff)
            try:
                aux = analytics.auxiliary_usage_by_model_task(started_after=cutoff)
            except Exception:  # a store from before the task column
                aux = []
            try:
                from agent.insights import InsightsEngine
                breakdown = InsightsEngine(None, persistence=reader).get_usage_breakdown(days=days)
            except Exception as exc:
                logger.debug("hermes-android: usage breakdown failed: %s", exc)
                breakdown = {"skills": {"top_skills": []}, "tools": []}
            insights = _insights(reader, days, cutoff)
    except Exception as exc:  # A missing or locked state.db: say so rather than fail the call.
        logger.debug("hermes-android: usage failed: %s", exc)
        return {"error": "Hermes' session store can't be read right now"}

    # Auxiliary calls (title, compression, review...) count only in session_model_usage, so they add
    # to their model's row without counting twice, as the dashboard does.
    by_model = {str(m.get("model") or "unknown"): {"model": str(m.get("model") or "unknown"), **_row(m, _MODEL_KEYS)}
                for m in models}
    tasks: dict[str, dict] = {}
    for a in aux:
        name = str(a.get("model") or "unknown")
        target = by_model.setdefault(name, {"model": name, **{k: 0.0 for k in _MODEL_KEYS}})
        for k in _AUX_KEYS:
            target[k] += _num(a.get(k))
        task = str(a.get("task") or "")
        t = tasks.setdefault(task, {"task": task, **{k: 0.0 for k in _AUX_KEYS}, "models": []})
        for k in _AUX_KEYS:
            t[k] += _num(a.get(k))
        if name not in t["models"]:
            t["models"].append(name)

    def volume(r):
        return r["input_tokens"] + r["output_tokens"]

    skills = breakdown.get("skills", {}).get("top_skills", []) if isinstance(breakdown, dict) else []
    tools = breakdown.get("tools", []) if isinstance(breakdown, dict) else []
    return {
        "days": days,
        "totals": {
            "input_tokens": _num(totals.get("total_input")),
            "output_tokens": _num(totals.get("total_output")),
            "cache_read_tokens": _num(totals.get("total_cache_read")),
            "reasoning_tokens": _num(totals.get("total_reasoning")),
            "estimated_cost": _num(totals.get("total_estimated_cost")),
            "actual_cost": _num(totals.get("total_actual_cost")),
            "sessions": _num(totals.get("total_sessions")),
            "api_calls": _num(totals.get("total_api_calls")),
        },
        "daily": [{"day": str(d.get("day")), **_row(d, _DAY_KEYS)} for d in daily if d.get("day")],
        "models": sorted(by_model.values(), key=volume, reverse=True)[:MAX_ROWS],
        "tasks": sorted(tasks.values(), key=lambda t: t["estimated_cost"], reverse=True)[:MAX_ROWS],
        "skills": [{"skill": str(s.get("skill")), "loads": _num(s.get("view_count")), "edits": _num(s.get("manage_count"))}
                   for s in skills[:MAX_ROWS] if s.get("skill")],
        "tools": [{"tool": str(t.get("tool")), "calls": _num(t.get("count"))} for t in tools[:MAX_ROWS] if t.get("tool")],
        "insights": insights,
    }


# Thread start times sent for the phone's own activity charts, newest first: the phone buckets them by
# weekday, hour and day in its own time zone, which Hermes' activity patterns (server time) can't.
MAX_STARTS = 5000
_OVERVIEW_KEYS = ("total_sessions", "total_messages", "user_messages", "assistant_messages", "tool_messages",
                  "total_tool_calls", "total_hours", "avg_session_duration", "avg_messages_per_session",
                  "avg_tokens_per_session", "unknown_cost_sessions", "included_cost_sessions")


def _insights(reader, days: int, cutoff: float) -> dict | None:
    """What Hermes' insights report says beyond spend (agent/insights.py InsightsEngine.generate):
    the overview, platforms, notable threads, and thread start times. None when it can't be read."""
    try:
        from agent.insights import InsightsEngine
        engine = InsightsEngine(None, persistence=reader)
        report = engine.generate(days=days)
        try:
            sessions = engine._get_sessions(cutoff, None)
        except Exception:  # a Hermes without it: no activity charts
            sessions = []
    except Exception as exc:
        logger.debug("hermes-android: insights failed: %s", exc)
        return None
    overview = report.get("overview") or {}
    starts = sorted((float(s["started_at"]) for s in sessions if isinstance(s, dict) and _num(s.get("started_at")) > 0), reverse=True)
    return {
        "overview": {k: _num(overview.get(k)) for k in _OVERVIEW_KEYS},
        "models_without_pricing": [str(m) for m in (overview.get("models_without_pricing") or [])][:MAX_ROWS],
        "platforms": [{"platform": str(pl.get("platform") or "unknown"), "sessions": _num(pl.get("sessions")),
                       "messages": _num(pl.get("messages")), "tokens": _num(pl.get("total_tokens")),
                       "tool_calls": _num(pl.get("tool_calls"))} for pl in (report.get("platforms") or [])[:MAX_ROWS]],
        "top": [{"label": str(t.get("label")), "value": str(t.get("value")), "date": str(t.get("date") or "")}
                for t in (report.get("top_sessions") or [])[:8] if t.get("label")],
        "starts": starts[:MAX_STARTS],
    }


def memory_status(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.memory_status``: no params → ``{files: {memory, user} (bytes),
    provider, curator: {enabled, paused, interval_hours, last_run_at, run_count} | null}``. Reads the
    built-in memory files' sizes (not their text), the memory provider's name and the curator's
    state file, as the dashboard's memory and curator panels do."""
    try:
        from hermes_constants import get_hermes_home
        home = get_hermes_home()
    except Exception as exc:
        logger.debug("hermes-android: memory_status failed: %s", exc)
        return {"error": "Hermes' home can't be read right now"}
    files = {}
    for name, key in _MEMORY_FILES:
        path = home / "memories" / name
        try:
            files[key] = path.stat().st_size
        except OSError:
            files[key] = 0
    provider = ""
    try:
        from hermes_cli.config import load_config
        mem = load_config().get("memory")
        if isinstance(mem, dict) and isinstance(mem.get("provider"), str):
            provider = mem["provider"]
    except Exception:
        pass
    curator = None
    try:
        from agent import curator as c
        state = c.load_state() or {}
        curator = {
            "enabled": bool(c.is_enabled()),
            "paused": bool(c.is_paused()),
            "interval_hours": c.get_interval_hours(),
            "last_run_at": state.get("last_run_at") if isinstance(state.get("last_run_at"), str) else None,
            "run_count": int(_num(state.get("run_count"))),
        }
    except Exception as exc:
        logger.debug("hermes-android: curator state failed: %s", exc)
    return {"files": files, "provider": provider, "curator": curator}


#: The most nodes and edges one learning answer carries; Hermes' own panel draws far fewer.
MAX_NODES = 400
MAX_EDGES = 1200
#: SOUL.md past this is cut, as the prompt builder truncates it too.
MAX_SOUL = 32 * 1024


def learning(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.learning``: no params → what Hermes has learned, as its desktop panel
    draws it (``agent.learning_graph.build_learning_graph``): ``{nodes: [{id, label, kind: skill|memory,
    category, timestamp, use_count, state, pinned, source}], edges: [{source, target}], clusters,
    stats}``. Memory text is not included: ``learning.detail`` reads one node's."""
    try:
        from agent.learning_graph import build_learning_graph
        graph = build_learning_graph()
    except Exception as exc:
        logger.debug("hermes-android: learning graph failed: %s", exc)
        return {"error": "Hermes' learning graph can't be read right now"}
    nodes = []
    for n in (graph.get("nodes") or [])[:MAX_NODES]:
        if not isinstance(n, dict) or not isinstance(n.get("id"), str):
            continue
        nodes.append({
            "id": n["id"], "label": str(n.get("label") or n["id"])[:200], "kind": "memory" if n.get("kind") == "memory" else "skill",
            "category": str(n.get("category") or ""), "timestamp": n.get("timestamp") if isinstance(n.get("timestamp"), (int, float, str)) else None,
            "use_count": int(_num(n.get("useCount"))), "state": str(n.get("state") or ""), "pinned": bool(n.get("pinned")),
            "source": str(n.get("memorySource") or n.get("createdBy") or ""),
        })
    ids = {n["id"] for n in nodes}
    edges = [{"source": e["source"], "target": e["target"]} for e in (graph.get("edges") or [])
             if isinstance(e, dict) and e.get("source") in ids and e.get("target") in ids][:MAX_EDGES]
    clusters = [{"category": str(c.get("category")), "count": int(_num(c.get("count")))}
                for c in (graph.get("clusters") or []) if isinstance(c, dict)]
    stats = {k: v for k, v in (graph.get("stats") or {}).items() if isinstance(v, (int, float)) and not isinstance(v, bool)}
    return {"nodes": nodes, "edges": edges, "clusters": clusters, "stats": stats}


def soul(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.soul``: no params → ``{soul: SOUL.md's text, truncated: bool}``, the
    personality Hermes reads into every prompt, from this Hermes' home. Only reads."""
    try:
        from hermes_constants import get_hermes_home
        path = get_hermes_home() / "SOUL.md"
        text = path.read_text(encoding="utf-8-sig", errors="replace") if path.is_file() else ""
    except Exception as exc:
        logger.debug("hermes-android: soul failed: %s", exc)
        return {"error": "Hermes' soul can't be read right now"}
    # sha256 names this soul for soul_write, which saves over it only if it hasn't changed since.
    return {"soul": text[:MAX_SOUL], "truncated": len(text) > MAX_SOUL, "sha256": _sha256(text)}


# ── Edits. Only the bridge calls these, for an edit the phone signed with its approval key behind
# biometrics; the WebSocket proxy never passes them (bridge/internal/proxy/policy.go). ──────────


def _sha256(text: str) -> str:
    import hashlib
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def soul_write(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.soul_write``: ``{text, base}`` → ``{ok, sha256}``. Replaces SOUL.md
    with *text* if it still is the soul whose sha256 is *base* (what ``soul`` gave), else
    ``{error, stale: true}``, so an edit never overwrites one made elsewhere meanwhile. The file is
    replaced whole, atomically; new threads read it."""
    params = params or {}
    text, base = params.get("text"), params.get("base")
    if not isinstance(text, str) or not isinstance(base, str):
        return {"error": "text and base are required"}
    if len(text) > MAX_SOUL:
        return {"error": f"The soul can be at most {MAX_SOUL:,} characters"}
    try:
        import os
        import tempfile
        from hermes_constants import get_hermes_home
        path = get_hermes_home() / "SOUL.md"
        current = path.read_text(encoding="utf-8-sig", errors="replace") if path.is_file() else ""
        if _sha256(current) != base:
            return {"error": "The soul changed since you opened it", "stale": True}
        fd, tmp = tempfile.mkstemp(prefix=".SOUL.", suffix=".tmp", dir=str(path.parent))
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(text)
            if path.is_file():
                os.chmod(tmp, path.stat().st_mode & 0o777)
            os.replace(tmp, path)
        except BaseException:
            try:
                os.unlink(tmp)
            except OSError:
                pass
            raise
    except Exception as exc:
        logger.warning("hermes-android: soul_write failed: %s", exc)
        return {"error": "Hermes' soul couldn't be saved"}
    return {"ok": True, "sha256": _sha256(text)}


def memory_change(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.memory_change``: ``{id, content?}`` → ``{ok, message}``. Rewrites the
    learned memory entry *id* (a ``memory:`` node id from ``learning``) to *content*, or forgets it
    when there's no content, with Hermes' own journey mutations (agent.learning_mutations), under
    the memory tool's lock. Skills are refused: they come from config a deploy puts back."""
    params = params or {}
    node, content = params.get("id"), params.get("content")
    if not isinstance(node, str) or not node.startswith("memory:"):
        return {"error": "Only memory entries can be changed here"}
    if content is not None and not isinstance(content, str):
        return {"error": "content must be text"}
    try:
        from agent import learning_mutations as m
        result = m.delete_node(node) if content is None else m.edit_node(node, content)
    except Exception as exc:
        logger.warning("hermes-android: memory_change failed: %s", exc)
        return {"error": "Hermes' memory couldn't be changed right now"}
    message = str(result.get("message") or "")
    if not result.get("ok"):
        return {"error": message or "Hermes didn't change it", "stale": "stale" in message}
    return {"ok": True, "message": message}


def curator_pause(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.curator_pause``: ``{paused}`` → ``{ok, paused}``. Pauses or resumes
    the skill curator (agent.curator.set_paused); it never starts a run."""
    paused = (params or {}).get("paused")
    if not isinstance(paused, bool):
        return {"error": "paused must be true or false"}
    try:
        from agent import curator
        curator.set_paused(paused)
        now = bool(curator.is_paused())
    except Exception as exc:
        logger.warning("hermes-android: curator_pause failed: %s", exc)
        return {"error": "The skill curator couldn't be changed right now"}
    # set_paused only logs a failed write, so read it back.
    if now != paused:
        return {"error": "Hermes didn't save the curator's state"}
    return {"ok": True, "paused": now}


MAX_QUERY = 512
MAX_HITS = 50


def search_messages(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.search_messages``: ``{query, limit?: 1-50, offset?}`` → ``{hits: [{row_id,
    session_id, title, role, snippet, timestamp, source}]}``. What you and Hermes said in any thread,
    through the store's own full-text search (persistence/conversation/search.py: its query syntax,
    snippets with matches between >>> and <<<), read-only. Tool output and subagents' threads stay out."""
    p = params if isinstance(params, dict) else {}
    query, limit, offset = p.get("query"), p.get("limit", 20), p.get("offset", 0)
    if not isinstance(query, str) or not query.strip() or len(query) > MAX_QUERY:
        return {"error": f"search_messages takes a query of up to {MAX_QUERY} characters"}
    for n, top in ((limit, MAX_HITS), (offset, 10_000)):
        if isinstance(n, bool) or not isinstance(n, int) or not 0 <= n <= top:
            return {"error": "search_messages takes an optional limit (1-50) and offset"}
    if limit < 1:
        return {"error": "search_messages takes an optional limit (1-50) and offset"}
    try:
        from hermes_constants import get_hermes_home
        from persistence.conversation.search import SearchSort
        from persistence_assembly import open_persistence_reader
        with open_persistence_reader(get_hermes_home()) as reader:
            hits = reader.search.search_messages(
                query.strip(), role_filter=("user", "assistant"), exclude_sources=("subagent",), limit=limit, offset=offset,
                sort=SearchSort.RELEVANCE, fields=("id", "session_id", "role", "snippet", "timestamp", "source"))
            titles: dict[str, str] = {}
            out = []
            for h in hits:
                sid = str(h.session_id or "")
                if not sid:
                    continue
                if sid not in titles:
                    try:
                        titles[sid] = reader.sessions.get_title(sid) or ""
                    except Exception:
                        titles[sid] = ""
                out.append({"row_id": int(h.message_id) if h.message_id is not None else None, "session_id": sid,
                            "title": titles[sid], "role": str(h.role or ""), "snippet": str(h.snippet or "")[:400],
                            "timestamp": _num(h.timestamp), "source": str(h.source or "")})
    except Exception as exc:
        logger.debug("hermes-android: search failed: %s", exc)
        return {"error": "Hermes' session store can't be searched right now"}
    return {"hits": out}


MAX_TASKS = 300
_SLUG = re.compile(r"^[a-z0-9][a-z0-9_-]{0,63}$")


def kanban(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.kanban``: ``{board?}`` → ``{boards: [{slug, name, icon}], board, columns: [{key,
    label}], tasks: [...]}``. Hermes' kanban boards (hermes_cli/kanban_db), read-only: the board's file is
    opened read-only, never created or migrated, and nothing claims, moves or runs a task."""
    p = params if isinstance(params, dict) else {}
    slug = p.get("board", "default")
    if not isinstance(slug, str) or not _SLUG.match(slug) or set(p) - {"board"}:
        return {"error": "kanban takes an optional board slug"}
    try:
        import sqlite3
        from hermes_cli import kanban_db as kb
        from hermes_cli.kanban_db_boards import list_boards
        from hermes_cli.kanban_workflow import DEFAULT_WORKFLOW
        boards = [{"slug": str(b.get("slug") or ""), "name": str(b.get("name") or b.get("slug") or ""),
                   "icon": str(b.get("icon") or "")} for b in list_boards(include_archived=False)][:50]
        if slug not in {b["slug"] for b in boards}:
            return {"error": f"there's no board {slug!r}"}
        columns = [{"key": c.key, "label": c.label} for c in DEFAULT_WORKFLOW.columns]
        path = kb.kanban_db_path(board=slug)
        tasks = []
        if path.is_file():
            conn = sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)
            try:
                conn.row_factory = sqlite3.Row
                conn.text_factory = kb._lossy_text
                for t in kb.list_tasks(conn, limit=MAX_TASKS, order_by="priority"):
                    tasks.append({
                        "id": str(t.id), "title": str(t.title or "")[:300], "body": str(t.body or "")[:4000],
                        "status": str(t.status), "assignee": str(t.assignee or ""), "priority": int(t.priority or 0),
                        "created_at": t.created_at, "started_at": t.started_at, "completed_at": t.completed_at,
                        "result": str(t.result or "")[:4000], "error": str(t.last_failure_error or "")[:1000],
                        "block_kind": str(t.block_kind or ""), "session_id": str(t.session_id or ""),
                    })
            finally:
                conn.close()
    except Exception as exc:
        logger.debug("hermes-android: kanban failed: %s", exc)
        return {"error": "Hermes' kanban board can't be read right now"}
    return {"boards": boards, "board": slug, "columns": columns, "tasks": tasks}


def approval_rules(params=None, **_ignored) -> dict:
    """``plugin.hermes-android.approval_rules``: no params → ``{mode, rules: [{rule, verb}], error?}``,
    the approval mode and ``approvals.tools``' per-tool rules as Hermes enforces them
    (approval/tool_policy.py), parsed by Hermes' own reader. ``error`` says why Hermes can't
    establish the policy, in which case it refuses every tool call. Only reads: rules change in the
    config repository, never from here."""
    try:
        from approval.context import _get_approval_mode
        mode = _get_approval_mode()
    except Exception as exc:
        logger.debug("hermes-android: approval mode failed: %s", exc)
        mode = None
    try:
        from approval import tool_policy
    except Exception as exc:
        logger.debug("hermes-android: approval rules unavailable: %s", exc)
        return {"mode": mode, "rules": [], "error": "This Hermes has no per-tool rules"}
    try:
        rules = tool_policy._policy_rules()
    except tool_policy.ToolPolicyUnavailable as exc:
        return {"mode": mode, "rules": [], "error": str(exc)[:500]}
    except Exception as exc:
        logger.debug("hermes-android: approval rules failed: %s", exc)
        return {"mode": mode, "rules": [], "error": "Hermes' rules can't be read right now"}
    order = {"deny": 0, "ask": 1, "allow": 2}
    return {"mode": mode, "rules": [{"rule": r.key, "verb": r.verb} for r in sorted(rules, key=lambda r: (order.get(r.verb, 3), r.key))]}
