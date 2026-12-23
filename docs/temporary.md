# Temporary threads

A temporary thread is for something one-off: Hermes saves nothing from it, and it's deleted, in
Hermes and on the phone, once the user leaves it.

## Why the plugin does it

Hermes v1.0.8 has no such thread. Its memory switch (`memory.memory_enabled`) is for the whole
server. The per-session `ignore_rules` (tui_gateway/agent_factory.py) also drops the user's SOUL.md
and context files, and comes only with a create method that also takes `yolo`, a model address and
an API key, which the proxy must never let the app send.

So the hermes-android plugin does it (`temporary.py`):

- **Nothing saved.** A `pre_tool_call` hook blocks Hermes' `memory` and `skill_manage` tools in a
  temporary thread, so no memory or skill is saved from it. The background review, which reads a
  turn after it ends and saves what it learned, runs as a fork with the thread's own session id
  (agent/background_review.py), so the hook blocks its saves too. Hermes here uses only its
  built-in memory; an external memory provider, which saves every turn outside the tools, would
  not be stopped by this.
- **Deleted.** When the app says the user left the thread, the plugin deletes it as
  `delete_session` does, which also takes it out of `session_search`, Hermes' search of past
  threads. While a turn still holds the thread, the plugin retries every two minutes. It also
  deletes any temporary thread left idle for a day, in case the phone never said.

## In the app

- **Starting one.** A new thread's top bar has a switch, shown until anything is said in it. It
  calls `plugin.hermes-android.set_temporary` before the first message, so the first turn is
  covered too. There's no switching back.
- **From the home screen.** The launcher icon's long-press shortcut "Temporary thread" and the
  Hermes widget's auto-delete button open a new thread already temporary
  (`io.github.rashkash103.hermes.action.NEW_TEMPORARY_THREAD`): the app marks it as soon as it's
  connected, before anything can be sent.
- **While it's open.** The phone keeps no copy of it: no transcript cache, no row in the saved
  list. `thread_flags` says `temporary` for it, and the list leaves it out, searches included.
- **Leaving it.** Going back to the list or opening another thread calls
  `plugin.hermes-android.end_temporary`. Offline, the app asks again on the next connect.
- **The proxy.** It admits both methods with only `{session_id}`. `end_temporary` deletes only a
  thread marked temporary, so it reaches nothing the app socket couldn't already archive and
  delete.
