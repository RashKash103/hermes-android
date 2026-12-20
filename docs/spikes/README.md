# M0 spike results

All answers come from reading the Hermes Agent source at **v1.0.7** (commit `364f658`). Production
now runs **v1.0.8** (commit `a6a7059`); see [Re-checked against v1.0.8](#re-checked-against-v108)
below for what changed that matters here. `path:line` citations in the notes are v1.0.7's. Nothing here was observed against a live gateway yet; items marked
UNCONFIRMED in the detailed notes need a check against the running instance.

Detailed notes, with `path:line` citations into the Hermes source and example frames:

- [protocol.md](protocol.md): tickets, wire protocol, reasoning, approvals and clarify, refusals, startup checks
- [sessions-and-matrix.md](sessions-and-matrix.md): Matrix continuity, session keys, cron mirroring, rename and delete, attachments, routines

## Answers

| # | Question | Answer | Decision |
| --- | --- | --- | --- |
| 1 | Mint a ticket without the CLI? | Yes. The public control socket `$HERMES_HOME/gateway.sock` serves `identify` and `session-ticket` (one JSON line per connection). Only a peer with the gateway's UID is answered, and the ticket is only redeemed from loopback. | **Bridge is a second container in the Hermes pod**, same UID (10000), with the data volume mounted. A separate Deployment cannot work. |
| 2 | Prompt method and events? | `prompt.submit {session_id, text, submission_id}`. Every notification is `method: "event"` with `params.type`, a per-session `seq` and `replay_epoch`. Handshake is `gateway.ready` then `client.hello`. | App speaks this directly. The fake gateway in `bridge/internal/fakegateway` implements it. |
| 3 | Reasoning streamed? | Yes, `reasoning.delta {text}`, only for turns submitted over the socket, and only when the session's source is `tui`/`gui` or `show_reasoning` is set. | Thinking text ships in M4 for app threads. Not available for Matrix-originated turns. |
| 4 | Matrix turns stream to a second subscriber? | Yes for `message.*`, `tool.start`/`tool.complete`; no reasoning, `tool.generating` or interim messages. | Main is live. |
| 5 | App turns into the DM post to Matrix? | The reply does; the user's message does not. | Sending in Main is allowed; the composer shows a hint that only the reply appears in Element. |
| 6 | DM key to session ID, and reset? | No socket method takes a key. `sessions/sessions.json` (and `state.db` `gateway_routing`) map `agent:main:matrix:dm:<room>` to the current ID. `/new` creates a new ID with `parent_session_id` and silently detaches the old one. | Bridge reads `sessions.json` read-only from the shared volume and serves `GET /v1/main`. |
| 7 | Unanswered approval or clarify? | On the shared gateway these are **events** (`approval.request`, `clarify.request`) answered with methods (`approval.respond`, `clarify.respond`). Timeouts: approval 300 s then deny, clarify 90 s. They are replayed to clients that attach later. `sudo`/`secret` are true server requests, and fail immediately if no client is attached. | Bridge's standing connection resumes sessions to see prompts, stores them, and pushes. Approval answers go only through the signed REST endpoint. |
| 8 | Cron and `send_message` in the DM transcript? | Only if `cron.mirror_delivery: true` (off by default); written as a user row `[Cron delivery: <job>]\n<text>`. No live event. `send_message` rows are unmarked. | Operator enables `cron.mirror_delivery` in hermes-config. The app renders the prefix as a scheduled-delivery card. |
| 9 | Rename or delete? | `session.mutate {session_id, request_id, expected_revision, operation: rename\|delete\|archive, payload}`. | Rename and delete ship in M2 for app threads. |
| 10 | Attachments? | `image.attach_bytes` (base64, 25 MiB), `media.attach_bytes` (64 MiB), `file.attach` (256 MiB), then `prompt.submit attachments`. Files from Hermes have no socket path. | M5 uses these methods. Returned files stay a gap. |

## Required hermes-config change

For cron output to land in Main (spike 8), add `mirror_delivery` to the existing `cron:` block of
`config.yaml` in hermes-config:

```yaml
cron:
  wrap_response: false
  mirror_delivery: true
```

## Re-checked against v1.0.8

Diffed v1.0.7 against v1.0.8 (2026-12-20) for everything the bridge, the plugin and the app rely
on. Nothing they use was removed or renamed. What changed:

- **Gateway contract** (`contract/upstream/hermes`, re-copied): adds `projects.set_agents` and
  `prompt.recheck_detached_hold`, which the proxy doesn't allow. `session.interrupt` now answers
  with `CanonicalInterruptResult`, the old handle plus an optional `hold_stored`.
- **Approvals**: `gateway/run_busy.py` changed (superseded follow-ups, prepared authorization), but
  not the routing of a bare approval word; `approval/slash_confirm.py` and the locales' approval
  words are unchanged (`scripts/approval-words.py` output is the same set).
- **`session.control`**: a new `goal.edit` action, outside the proxy's allowlist. `subgoals` in the
  goal snapshot may now carry a "✓ " or "○ " mark once the judge records evidence; removal is
  still by index. A `needs_external` verdict shows as `blocked`, like `needs_user`.
- **Plugins**: tool handlers still get context kwargs by signature inspection
  (`tools/registry.py` dispatch), so `show_progress` receives `session_id`.
  `broadcast_plugin_event`, `register_rpc`, the session-prompt hooks, `picker_session_facts`
  and `open_persistence_reader` keep their signatures; `plugin_events.py` only adds dashboard
  plugin types.
- **Silence**: `is_intentional_silence_response`, `is_autonomous_silence_response` and the
  markers are unchanged (the app's `AutonomousSilence` port still matches).
- **Unchanged**: `tui_gateway/methods_session.py` (archive, delete), `tools/memory_tool.py`,
  `hermes_cli/commands.py`, `hermes_cli/write_approval_commands.py`, `hermes_cli/plugin_rpc.py`.
- **Served or not** (missed by the diff above, found when archiving failed on the deployed
  gateway): the handler code is the same, but v1.0.8's serve mode routes each method by
  `tests/hermes_cli/serve_handler_ledger.json`. `session.archive` and `session.delete` are
  "authority refuses (-32601)", so the deployed gateway answers them as unknown. The hermes-android
  plugin's `archive_session` and `delete_session` do the same through Hermes' session store, and
  the app falls back to them. Every other method the proxy allows or the bridge calls is
  "authority" or "legacy fallback" (served). Check this ledger for each new method.
