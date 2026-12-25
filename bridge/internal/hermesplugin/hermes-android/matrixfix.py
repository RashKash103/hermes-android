"""Works around a Hermes Matrix bug (still in v1.1.1) the app sets off. Remove once Hermes fixes it.

A message sent from the app into a thread that started in Matrix runs as a turn whose source is
that Matrix room but whose message id is Hermes' own admission id (gateway/session_ingress.py
builds it with ``message_id=row['admission_id']``). The reply's anchor is that id
(gateway/platforms/base.py ``_reply_anchor_for_event``), and the Matrix adapter puts it in
``m.relates_to.m.in_reply_to.event_id`` unchecked (``MatrixAdapter._apply_relation_metadata``).
Matrix leaves ``m.relates_to`` outside the encryption, so clients refuse the whole event: Element X
shows "Unsupported event" ("leading sigil is incorrect or missing").

The fix: an anchor that isn't a Matrix event id (``$`` first) is dropped, so the reply is sent as a
plain message. Everything else about the reply is Hermes' own.
"""
from __future__ import annotations

import importlib
import logging

log = logging.getLogger(__name__)
_MARK = "_hermes_android_reply_anchor_fix"


def apply(module: str = "plugins.platforms.matrix.adapter") -> bool:
    """Wraps the Matrix adapter's relation metadata, once. False when there's no adapter to wrap."""
    try:
        mod = importlib.import_module(module)
    except Exception:  # noqa: BLE001 - no Matrix in this Hermes, or it can't load: nothing to fix
        return False
    cls = getattr(mod, "MatrixAdapter", None)
    original = getattr(cls, "_apply_relation_metadata", None)
    if original is None:
        return False
    if getattr(original, _MARK, False):
        return True

    def _apply_relation_metadata(self, msg_content, *, reply_to=None, metadata=None):
        if reply_to is not None and not str(reply_to).startswith("$"):
            log.debug("hermes-android: dropped a reply anchor that isn't a Matrix event id")
            reply_to = None
        return original(self, msg_content, reply_to=reply_to, metadata=metadata)

    setattr(_apply_relation_metadata, _MARK, True)
    _apply_relation_metadata.__doc__ = original.__doc__
    cls._apply_relation_metadata = _apply_relation_metadata
    return True
