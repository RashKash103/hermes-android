"""Custom model endpoints: OpenAI-, Anthropic- or Responses-compatible servers beyond Hermes' own
providers, as entries under config.yaml's ``providers:``, the shape Hermes' dashboard writes.

``plugin.hermes-android.endpoints`` lists them (the app's socket may read it): every ``providers:``
entry with an address, with whether a key is set and its fingerprint, never a value. Only those the
phone added (``app-<name>``) can be changed from it; the others are shown as Hermes has them.

``set_endpoint`` and ``remove_endpoint`` change one, for the bridge alone (a signed request of
kind ``endpoint``). The user chose these limits (AGENTS.md):

- An endpoint the phone adds is always ``providers.app-<name>``, so it can never take over one of
  Hermes' own providers (``providers.anthropic`` with another address would).
- Its address is https, with no user, query or fragment.
- Its key goes to Hermes' ``.env`` only as ``CUSTOM_ENDPOINT_<NAME>_API_KEY``, which only this
  entry's ``key_env`` reads; Hermes keeps every ``key_env`` name out of its terminal's
  environment. A key is never sent to an address it wasn't entered for: moving an endpoint that
  has one to another host needs its key again.

Models are optional: Hermes asks the endpoint for its list (``/v1/models``) when the picker
refreshes. Typed ones are added to what it finds.
"""
from __future__ import annotations

import hashlib
import re
from urllib.parse import urlsplit

PREFIX = "app-"
NAME = re.compile(r"^[a-z0-9][a-z0-9-]{0,31}$")
MODEL = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,127}$")
# A price the user typed, in dollars per million tokens: Hermes has no setting for one, so it's kept
# in the entry as app_pricing (Hermes ignores it) and only the app's picker shows it.
PRICE = re.compile(r"^(0|[1-9][0-9]{0,3})(\.[0-9]{1,4})?$")
API_MODES = ("", "chat_completions", "anthropic_messages", "codex_responses")
MAX_MODELS = 64
MAX_LABEL = 48
MAX_URL = 512
MAX_KEY = 4096
MIN_CONTEXT, MAX_CONTEXT = 1024, 10_000_000


def key_env(name: str) -> str:
    """The variable an endpoint's key is kept under: CUSTOM_ENDPOINT_<NAME>_API_KEY."""
    return "CUSTOM_ENDPOINT_" + name.upper().replace("-", "_") + "_API_KEY"


def fingerprint(value: str) -> str:
    """The first 32 bits of the key's SHA-256 as ``abcd-ef01``: the bridge's keys.Fingerprint."""
    h = hashlib.sha256(value.encode("utf-8")).hexdigest()[:8]
    return f"{h[:4]}-{h[4:]}"


def url_refusal(url) -> str | None:
    """Why ``url`` can't be an endpoint's address, or None."""
    if not isinstance(url, str) or not url or len(url) > MAX_URL or any(c.isspace() for c in url):
        return "The address must be one line, up to 512 characters."
    try:
        parts = urlsplit(url)
        parts.port  # noqa: B018 - raises on a bad port
    except ValueError:
        return "That isn't an address."
    if parts.scheme != "https" or not parts.hostname:
        return "The address must start with https://."
    if parts.username is not None or parts.password is not None or parts.query or parts.fragment or "@" in parts.netloc:
        return "The address can't carry a user, a query or a fragment: put the key in its own field."
    return None


def refusal(params) -> str | None:
    """Why ``params`` can't be saved as an endpoint, or None."""
    if not isinstance(params, dict):
        return "Not a request."
    allowed = {"name", "label", "base_url", "api_mode", "models", "context_length", "key", "clear_key",
               "price_input", "price_output"}
    if set(params) - allowed:
        return "Unknown fields: " + ", ".join(sorted(set(params) - allowed)) + "."
    name = params.get("name")
    if not isinstance(name, str) or not NAME.match(name):
        return "The name must be 1-32 lower-case letters, digits or '-'."
    label = params.get("label", "")
    if not isinstance(label, str) or len(label) > MAX_LABEL or any(not c.isprintable() for c in label):
        return "The label must be one line, up to 48 characters."
    why = url_refusal(params.get("base_url"))
    if why:
        return why
    if params.get("api_mode", "") not in API_MODES:
        return "The API must be chat_completions, anthropic_messages or codex_responses, or left out."
    models = params.get("models", [])
    if not isinstance(models, list) or len(models) > MAX_MODELS:
        return f"Up to {MAX_MODELS} models."
    for m in models:
        if not isinstance(m, str) or not MODEL.match(m):
            return f"{m!r} isn't a model's name."
    ctx = params.get("context_length", 0)
    if not isinstance(ctx, int) or isinstance(ctx, bool) or (ctx and not MIN_CONTEXT <= ctx <= MAX_CONTEXT):
        return "The context length is 0 (Hermes finds it) or 1024 to 10,000,000 tokens."
    key = params.get("key")
    if key is not None and (not isinstance(key, str) or not key or len(key) > MAX_KEY or "\n" in key or "\r" in key):
        return "The key must be one line of text."
    if not isinstance(params.get("clear_key", False), bool) or (key is not None and params.get("clear_key")):
        return "Send a key or clear it, not both."
    prices = [params.get(k) for k in ("price_input", "price_output")]
    if any(p is not None and not (isinstance(p, str) and PRICE.match(p)) for p in prices):
        return "A price is dollars per million tokens, 0 to 9999.9999."
    if (prices[0] is None) != (prices[1] is None):
        return "Give both prices, input and output, or neither."
    return None


def _typed_price(entry: dict) -> dict | None:
    """``{input, output}`` (dollars per million tokens, as typed) from an entry's app_pricing."""
    raw = entry.get("app_pricing")
    if not isinstance(raw, dict):
        return None
    i, o = raw.get("input"), raw.get("output")
    if isinstance(i, str) and isinstance(o, str) and PRICE.match(i) and PRICE.match(o):
        return {"input": i, "output": o}
    return None


def _origin(url: str) -> tuple:
    p = urlsplit(url)
    return (p.scheme, (p.hostname or "").lower(), p.port or 443)


def _models(entry: dict) -> list[str]:
    raw = entry.get("models")
    if isinstance(raw, dict):
        return [str(k) for k in raw]
    if isinstance(raw, list):
        return [str(m) for m in raw if isinstance(m, str)]
    if isinstance(raw, str) and raw:
        return [raw]
    return []


def endpoints(params=None, **_ignored) -> dict:
    """``{endpoints: [{id, name, label, base_url, api_mode, models, context_length, key, editable}], managed}``.
    ``key`` is ``{set, fingerprint?}``; never a value, and never the variable's name."""
    from hermes_cli.config import get_env_value, is_managed, read_raw_config
    raw = read_raw_config()
    providers = raw.get("providers") if isinstance(raw, dict) else None
    out = []
    for pid, entry in (providers or {}).items() if isinstance(providers, dict) else ():
        if not isinstance(entry, dict):
            continue
        base_url = str(entry.get("base_url") or entry.get("url") or entry.get("api") or "").strip()
        if not base_url:
            continue
        pid = str(pid)
        editable = pid.startswith(PREFIX) and bool(NAME.match(pid[len(PREFIX):]))
        env = str(entry.get("key_env") or "")
        value = get_env_value(env) if env and editable else None
        key = {"set": bool(value) or bool(env and not editable) or bool(entry.get("api_key"))}
        if value:
            key["fingerprint"] = fingerprint(value)
        ctx = entry.get("context_length")
        out.append({
            "id": pid,
            "name": pid[len(PREFIX):] if editable else pid,
            "label": str(entry.get("name") or pid)[:MAX_LABEL],
            "base_url": base_url[:MAX_URL],
            "api_mode": str(entry.get("api_mode") or entry.get("transport") or ""),
            "models": _models(entry)[:MAX_MODELS],
            "context_length": ctx if isinstance(ctx, int) and not isinstance(ctx, bool) else 0,
            "key": key,
            "editable": editable,
            **({"price": price} if (price := _typed_price(entry)) else {}),
        })
    return {"endpoints": out, "managed": bool(is_managed())}


def set_endpoint(params=None, **_ignored) -> dict:
    """Adds or replaces ``providers.app-<name>``. ``{saved: id}`` or ``{error}``."""
    why = refusal(params)
    if why:
        return {"error": why}
    from hermes_cli.config import is_managed, load_config, remove_env_value, save_config
    from hermes_cli.config_backend import CONFIG_MUTATION_LOCK
    from hermes_cli.config_secret_refs import env_still_referenced, store_secret
    if is_managed():
        return {"error": "Hermes' settings are managed elsewhere here, so the phone can't change them."}
    name, base_url = params["name"], params["base_url"].rstrip("/")
    pid, env = PREFIX + name, key_env(name)
    try:
        with CONFIG_MUTATION_LOCK:
            cfg = load_config()
            providers = cfg.get("providers") if isinstance(cfg.get("providers"), dict) else {}
            old = providers.get(pid) if isinstance(providers.get(pid), dict) else {}
            had_key = bool(old.get("key_env"))
            old_url = str(old.get("base_url") or "")
            if had_key and old_url and _origin(old_url) != _origin(base_url) and params.get("key") is None \
                    and not params.get("clear_key"):
                return {"error": "Its key was entered for another address. Enter the key for the new one, or clear it."}
            entry = {"name": params.get("label") or name, "base_url": base_url, "discover_models": True}
            models = list(dict.fromkeys(params.get("models") or []))
            if models:
                entry["model"] = models[0]
                old_models = old.get("models") if isinstance(old.get("models"), dict) else {}
                entry["models"] = {m: dict(old_models.get(m) or {}) for m in models}
            if params.get("api_mode"):
                entry["api_mode"] = params["api_mode"]
            if params.get("context_length"):
                entry["context_length"] = params["context_length"]
            if params.get("price_input") is not None:
                entry["app_pricing"] = {"input": params["price_input"], "output": params["price_output"]}
            if params.get("key") is not None:
                store_secret(env, params["key"], base_url, pid)
                entry["key_env"] = env
            elif had_key and not params.get("clear_key"):
                entry["key_env"] = env
            providers[pid] = entry
            cfg["providers"] = providers
            if params.get("clear_key") and not env_still_referenced(cfg, env):
                remove_env_value(env)
            save_config(cfg)
    except (ValueError, OSError) as exc:
        return {"error": str(exc)[:300]}
    from hermes_cli.config import get_env_value
    key = params.get("key") if params.get("key") is not None else (get_env_value(env) if entry.get("key_env") else None)
    return {"saved": pid, **_probe(base_url, key, entry.get("api_mode"))}


PROBE_TIMEOUT = 8.0


def _probe(base_url: str, key, api_mode) -> dict:
    """Asks the endpoint for its models right after a save, through Hermes' own caches: the picker's
    catalog (so a plain open lists them, not only a refresh) and the per-model metadata (context
    window, prices) a thread and Usage read. ``{found: n}``, or ``{probe_error}`` when it didn't answer."""
    try:
        from hermes_cli.models import cached_fetch_api_models
        ids = cached_fetch_api_models(key or None, base_url, timeout=PROBE_TIMEOUT, api_mode=api_mode or None,
                                      force_refresh=True)
    except Exception as exc:  # noqa: BLE001 - any failure is the endpoint's, said in the reply
        return {"probe_error": (str(exc) or type(exc).__name__)[:200]}
    if not ids:
        return {"probe_error": "It didn't list any models. Check the address, and the key if it needs one."}
    try:
        from agent.model_metadata import fetch_endpoint_model_metadata
        fetch_endpoint_model_metadata(base_url, api_key=key or "", force_refresh=True)
    except Exception:  # noqa: BLE001 - prices and windows only; the list above is what matters
        pass
    return {"found": len(ids)}


def endpoint_prices(params=None, **_ignored) -> dict:
    """``{prices: {provider_id: {model: {input, output, cache?, free}}}, defaults: {provider_id: entry}}``:
    what each custom endpoint's
    own /models says a model costs, in the picker's shape (per million tokens), which Hermes' picker
    leaves out for ``providers.*`` endpoints though Usage counts it. Read from Hermes' metadata cache;
    an endpoint's key goes only to its own address, as when Hermes sends it a message."""
    from agent.model_metadata import fetch_endpoint_model_metadata
    from hermes_cli.config import get_env_value, read_raw_config
    from hermes_cli.models_pricing import _format_price_per_mtok
    raw = read_raw_config()
    providers = raw.get("providers") if isinstance(raw, dict) else None
    out: dict = {}
    defaults: dict = {}
    for pid, entry in (providers or {}).items() if isinstance(providers, dict) else ():
        if not isinstance(entry, dict):
            continue
        # The price the user typed, for the models the endpoint doesn't price itself.
        if (typed := _typed_price(entry)) is not None:
            i = _format_price_per_mtok(str(float(typed["input"]) / 1_000_000))
            o = _format_price_per_mtok(str(float(typed["output"]) / 1_000_000))
            defaults[str(pid)] = {"input": i, "output": o, "cache": None, "free": i == "free" and o == "free"}
        base_url = str(entry.get("base_url") or entry.get("url") or entry.get("api") or "").strip()
        if not base_url.startswith("https://"):
            continue
        env = str(entry.get("key_env") or "")
        try:
            meta = fetch_endpoint_model_metadata(base_url, api_key=(get_env_value(env) if env else "") or "")
        except Exception:  # noqa: BLE001 - one endpoint down leaves the others' prices
            continue
        prices = {}
        for model, info in (meta or {}).items():
            pricing = info.get("pricing") if isinstance(info, dict) else None
            if not isinstance(pricing, dict) or not MODEL.match(str(model)):
                continue
            inp, outp = pricing.get("prompt", ""), pricing.get("completion", "")
            if inp == "" and outp == "":
                continue
            cache = pricing.get("cache_read") or pricing.get("input_cache_read") or ""
            i = _format_price_per_mtok(inp) if inp != "" else ""
            o = _format_price_per_mtok(outp) if outp != "" else ""
            prices[str(model)] = {"input": i, "output": o, "cache": _format_price_per_mtok(cache) if cache else None,
                                  "free": i == "free" and o in ("free", "")}
            if len(prices) >= 256:
                break
        if prices:
            out[str(pid)] = prices
    return {"prices": out, "defaults": defaults}


def remove_endpoint(params=None, **_ignored) -> dict:
    """Removes ``providers.app-<name>`` and its key. ``{removed: id}`` or ``{error}``."""
    name = params.get("name") if isinstance(params, dict) and set(params) == {"name"} else None
    if not isinstance(name, str) or not NAME.match(name):
        return {"error": "Name one of the endpoints the phone added."}
    from hermes_cli.config import is_managed, load_config, remove_env_value, save_config
    from hermes_cli.config_backend import CONFIG_MUTATION_LOCK
    from hermes_cli.config_secret_refs import env_still_referenced
    if is_managed():
        return {"error": "Hermes' settings are managed elsewhere here, so the phone can't change them."}
    pid, env = PREFIX + name, key_env(name)
    try:
        with CONFIG_MUTATION_LOCK:
            cfg = load_config()
            providers = cfg.get("providers")
            if not isinstance(providers, dict) or pid not in providers:
                return {"error": f"Hermes has no endpoint {name}."}
            model = cfg.get("model")
            if isinstance(model, dict) and str(model.get("provider") or "").removeprefix("custom:") == pid:
                return {"error": f"{name} is Hermes' default model's endpoint: change the default on Hermes' side first."}
            providers.pop(pid)
            cfg["providers"] = providers
            if not env_still_referenced(cfg, env):
                remove_env_value(env)
            save_config(cfg)
    except (ValueError, OSError) as exc:
        return {"error": str(exc)[:300]}
    return {"removed": pid}
