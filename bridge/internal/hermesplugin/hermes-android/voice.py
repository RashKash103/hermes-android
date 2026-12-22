"""Voice calls from the phone: a live GPT-Live call, or a chained one spoken with Hermes' own voice.

``plugin.hermes-android.voice_status``: how Hermes is set up to talk (``voice.voice_chat_mode``)
and whether GPT-Live can open a call. It passes on only the mode, availability, the reason one is
not available, and the model and voice names; never a credential or where one is kept.

``plugin.hermes-android.voice_session`` ``{sdp, history?}``: the phone's WebRTC offer for a
GPT-Live call, exchanged here with Hermes' own credential (``speech.voice.live_engines``, as
Desktop's ``POST /api/audio/voice-live/session``). Only GPT-Live: its answer is the vendor's SDP,
so no key or token reaches the phone. The engines that hand their client a short-lived vendor
secret (Gemini, Grok, ElevenLabs) are not offered. The call's own persona and hand-off rules come
from Hermes, which locks them into the session; the phone can't change them.

``plugin.hermes-android.voice_release`` ``{release_id}``: the call hung up; ends a session Hermes
opened on Nous credits, with the credential that opened it.

``plugin.hermes-android.speak`` ``{text}``: Hermes' text-to-speech for a chained call, so the
phone speaks with the voice Hermes is set up with. Returns the audio, then deletes it.

None of these runs a turn, reads the transcript, or touches an approval: what the user says on a
call reaches Hermes as an ordinary message, which the bridge checks like any other.
"""
from __future__ import annotations

import base64
import json
import logging
import os

logger = logging.getLogger(__name__)

ENGINE = "gpt-live"
MAX_SDP = 64 * 1024
MAX_HISTORY = 24
MAX_HISTORY_TEXT = 1200
MAX_SPEAK = 4000
MAX_AUDIO = 8 * 1024 * 1024
AUDIO_EXTS = {".mp3": "mp3", ".ogg": "ogg", ".opus": "ogg", ".wav": "wav", ".m4a": "m4a", ".aac": "aac", ".flac": "flac"}


def _text(value, limit: int = 300) -> str:
    return value.strip()[:limit] if isinstance(value, str) else ""


def _engine_status(raw) -> dict:
    raw = raw if isinstance(raw, dict) else {}
    return {
        "available": raw.get("available") is True,
        "reason": _text(raw.get("reason")),
        "model": _text(raw.get("model"), 80),
        "voice": _text(raw.get("voice"), 80),
    }


def voice_status(params=None, *, resolve=None, **_ignored) -> dict:
    """``{mode, selected, live: {available, reason, model, voice}, speak}``: ``mode`` is the
    conversation Hermes would start (``chained`` or a live engine), ``live`` is GPT-Live's
    readiness, ``speak`` whether Hermes has text-to-speech."""
    try:
        if resolve is None:
            from speech.voice.live_engines import resolve_voice_live_status as resolve
        status = resolve()
    except Exception:  # noqa: BLE001 - an older Hermes, or a voice section it can't read
        logger.warning("hermes-android: voice status failed", exc_info=True)
        return {"mode": "chained", "selected": "chained", "live": _engine_status({}), "speak": _has_tts()}
    status = status if isinstance(status, dict) else {}
    engines = status.get("engines") if isinstance(status.get("engines"), dict) else {}
    return {
        "mode": _text(status.get("mode"), 40) or "chained",
        "selected": _text(status.get("selected"), 40) or "chained",
        "live": _engine_status(engines.get(ENGINE)),
        "speak": _has_tts(),
    }


def _has_tts() -> bool:
    try:
        import tools.tts_tool  # noqa: F401
        return True
    except Exception:  # noqa: BLE001
        return False


def _history(raw) -> list:
    """The thread's last turns, as the Live API takes them: ``[{role, text}]`` in, text only."""
    out = []
    for turn in raw[-MAX_HISTORY:] if isinstance(raw, list) else []:
        if not isinstance(turn, dict) or turn.get("role") not in ("user", "assistant"):
            continue
        text = " ".join(_text(turn.get("text"), MAX_HISTORY_TEXT).split())
        if text:
            kind = "output_text" if turn["role"] == "assistant" else "input_text"
            out.append({"type": "message", "role": turn["role"], "content": [{"type": kind, "text": text}]})
    return out


def voice_session(params=None, *, create=None, **_ignored) -> dict:
    """``{sdp, session_id, release_id, protocol, greeting}`` or ``{error, kind}``: ``kind`` is
    ``no_credential`` (nothing to open GPT-Live with), ``refused`` (the vendor said no) or
    ``invalid``."""
    params = params if isinstance(params, dict) else {}
    sdp = params.get("sdp")
    if not isinstance(sdp, str) or not sdp.strip() or len(sdp) > MAX_SDP:
        return {"error": "the call's offer is missing or too long", "kind": "invalid"}
    try:
        from speech.voice.live_policy import MissingLiveCredential
    except Exception:  # noqa: BLE001
        return {"error": "this Hermes has no live voice", "kind": "no_credential"}
    try:
        if create is None:
            from speech.voice.live_engines import LiveSessionRequest, create_live_session

            def create(offer, history):
                return create_live_session(LiveSessionRequest(engine=ENGINE, sdp=offer, history=history))
        # Byte-exact: the vendor's SDP parser needs the offer's trailing CRLF.
        answer = create(sdp, _history(params.get("history")) or None)
    except MissingLiveCredential as exc:
        return {"error": str(exc)[:300] or "GPT-Live needs a credential", "kind": "no_credential"}
    except ValueError as exc:
        return {"error": str(exc)[:300], "kind": "invalid"}
    except Exception as exc:  # noqa: BLE001 - KeyRejected and the vendor's refusals are RuntimeErrors
        logger.warning("hermes-android: GPT-Live refused the call", exc_info=True)
        return {"error": str(exc)[:300] or "GPT-Live refused the call", "kind": "refused"}
    answer = answer if isinstance(answer, dict) else {}
    transport = answer.get("transport") if isinstance(answer.get("transport"), dict) else {}
    remote = transport.get("sdp")
    if not isinstance(remote, str) or not remote:
        return {"error": "GPT-Live sent no answer", "kind": "refused"}
    session = answer.get("session") if isinstance(answer.get("session"), dict) else {}
    return {
        "sdp": remote,
        "session_id": _text(session.get("id"), 200),
        "release_id": _text(answer.get("release_id"), 200),
        "protocol": "frameless_bidi" if answer.get("protocol") == "frameless_bidi" else "live",
        "greeting": _text(answer.get("greeting"), 300),
    }


def voice_release(params=None, *, release=None, **_ignored) -> dict:
    """``{outcome}``: best effort, once, at hang-up."""
    params = params if isinstance(params, dict) else {}
    rid = params.get("release_id")
    if not isinstance(rid, str) or not rid or len(rid) > 200:
        return {"error": "release_id is missing"}
    try:
        if release is None:
            from speech.voice.live_engines import release_live_session

            def release(r):
                return release_live_session(ENGINE, r)
        result = release(rid)
    except Exception:  # noqa: BLE001
        logger.warning("hermes-android: releasing a GPT-Live call failed", exc_info=True)
        return {"outcome": "unconfirmed"}
    outcome = result.get("outcome") if isinstance(result, dict) else None
    return {"outcome": outcome if isinstance(outcome, str) else "unknown"}


def _audio_cache() -> str:
    """Where Hermes' text-to-speech writes by default: the profile's audio cache."""
    from tools.tts_tool import _default_output_dir
    return _default_output_dir()


def speak(params=None, *, synthesize=None, cache=None, **_ignored) -> dict:
    """``{audio_base64, ext}`` or ``{error}``: [text] in Hermes' voice (``tts`` in its config).

    Hermes writes the audio where it always does, its audio cache: anywhere else would need an
    approval. Only a file directly in that folder is read back, then deleted."""
    params = params if isinstance(params, dict) else {}
    text = params.get("text")
    if not isinstance(text, str) or not text.strip() or len(text) > MAX_SPEAK:
        return {"error": "text is missing or too long"}
    written = []
    try:
        if synthesize is None:
            from tools.tts_tool import text_to_speech_tool as synthesize
        folder = os.path.realpath(cache if cache is not None else _audio_cache())
        raw = synthesize(text)
        result = json.loads(raw) if isinstance(raw, str) else raw
        if not isinstance(result, dict) or not result.get("success"):
            why = result.get("error") if isinstance(result, dict) else None
            return {"error": why[:300] if isinstance(why, str) and why else "Hermes couldn't speak it"}
        paths = [p for p in (result.get("file_paths") or [result.get("file_path")]) if isinstance(p, str)]
        written = [p for p in paths if os.path.dirname(os.path.realpath(p)) == folder]
        if not paths or len(written) != len(paths):
            written = []
            return {"error": "Hermes put the audio somewhere else"}
        path = written[0]
        ext = AUDIO_EXTS.get(os.path.splitext(path)[1].lower())
        if ext is None:
            return {"error": "Hermes made audio the phone can't play"}
        if os.path.getsize(path) > MAX_AUDIO:
            return {"error": "the audio is too long"}
        with open(path, "rb") as f:
            audio = f.read()
        return {"audio_base64": base64.b64encode(audio).decode("ascii"), "ext": ext}
    except ImportError:
        return {"error": "this Hermes has no text-to-speech"}
    except Exception:  # noqa: BLE001
        logger.warning("hermes-android: speaking failed", exc_info=True)
        return {"error": "Hermes couldn't speak it"}
    finally:
        for p in written:
            try:
                os.unlink(p)
            except OSError:
                pass
