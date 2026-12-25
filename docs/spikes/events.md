# Hermes v1.0.7 gateway events: what each one means and how to render it

Source: `NousResearch/hermes-agent` **v1.0.7**, read-only at
`/tmp/claude-1000/s/972873912850/scratchpad/src/hermes-agent`. Paths are relative to that root. Nothing was run;
everything below comes from reading the source.

Abbreviations for desktop paths:

- **GE/** = `apps/desktop/src/app/session/hooks/use-message-stream/gateway-event/`
- **MS** = `apps/desktop/src/app/session/hooks/use-message-stream/index.ts`

Read [protocol.md](protocol.md) §2.7 first. It covers the frame envelope: `method: "event"`, with params
`{type, session_id, payload, seq, replay_epoch}` plus the execution stamp
`{authority_epoch, execution_generation, admission_id}`.

**UNCONFIRMED** marks anything not proven from code.

---

## 0. How an event reaches a socket on `/api/ws`

A mobile client attached to the shared gateway is an **authority connection**
(`tui_gateway/ws.py:451-459`, `:945-984`). The same process also loads the legacy `tui_gateway.server`
sidecar, which answers methods the authority refuses with `-32601` (`tui_gateway/ws_legacy_fallback.py`).
Frames reach a socket by one of four routes. The "Route" column of the summary table uses these letters.

| Route | Mechanism | Who receives it | Replayed? |
|---|---|---|---|
| **S** (session stream) | `SessionEvents.publish` (`gateway/session_events.py:162-206`) | Every subscriber of that authority session. `session.create` / `session.resume` subscribe the connection (more than one viewer is allowed). Frames have `session_id` and `seq`. | **Yes**: every frame goes into the in-memory replay ring (`tui_gateway/event_replay.py:28-36`, `_stamp_event` :69-92). The ring holds 512 frames and 4 MiB per session, 64 MiB / 64 sessions per process. `session.events.since` and the `client.hello` watermarks return it. **Nothing on this route is written to SQLite by the ring.** Persistence is a separate transcript write, noted per event. |
| **X** (execution stream) | `SessionAuthority.publish_execution` (`gateway/session_authority.py:1448-1472`) | Same as **S**, but only while that execution generation is the running one; a frame from a late callback is dropped (:1459). | Yes, as **S**. It also stamps `turn_id` / `segment` / `offset` (:1464-1467) and carries the claim's `admission_id` / `execution_generation`. |
| **G** (global broadcast) | `tui_gateway/server.py:624-641` `_broadcast_global_event` → every transport in `_live_transports`. `/api/ws` sockets register there (`tui_gateway/ws.py:984`). | Every connected WebSocket in the gateway process. `params.session_id` is `""` and there is no `seq`. | **No.** `_stamp_event` skips frames with no session (`event_replay.py:77-79`). |
| **L** (legacy sidecar `_emit`) | `tui_gateway/server.py:559-591`. `write_json` sends to `tui_gateway._sessions[sid].transport`, else the **current dispatch's transport**, else stdio (dropped). | Never another viewer of an authority session: authority sessions are not in `_sessions`. In practice it reaches **only the socket that called a legacy-fallback method**, while that handler runs. Pooled handlers copy the context, so their threads count (`tui_gateway/rpc_dispatch.py:81-87`). | Recorded in the legacy ring under the raw sid, not the authority's ring. Treat it as **not replayable**. |

**Turn events need a "local viewer turn".** Most per-turn events are published only when
`local_viewer_turn(runner)` is true (`gateway/run_turn_progress.py:1261-1267`): the session's platform is
`Platform.LOCAL`. That covers every session made with `session.create` on the shared socket (source `cli`, `tui`
or `gui`). Messaging routes get none of them. The per-turn sinks are installed in
`gateway/local_viewer_events.py:34-57`.

**Managed workers emit a reduced set.** A session runs out of process when it uses safe-mode /
`ignore_user_config`, a kanban session, or `gateway.managed_workers: true` with a custom provider
(`gateway/session_managed_worker.py:45-62`). Such a session publishes only `message.delta` (no `null` boundaries,
:770) and `tool.start` / `tool.complete` (`gateway/run_turn_progress.py:127-155`), plus the authority's own frames:
`message.start`/`complete`, prompts, `session.*`. A normal `gui` session is in-process.

**Choosing source `gui` has costs.** A `gui` session gets the `CLIENT_SURFACE_TOOLSETS`, including `desktop_ui`
(`gateway/session_policy.py:784-793`). The model can then call:

- `open_preview` / `preview` close, `focus_pane`, `tip`, `tour`, `react_to_message`, `read_terminal`,
  `read_window`, `drive_preview`.
- Their **events** (`preview.*`, `pane.reveal`, `tip.show`, `message.reaction`) arrive on the mobile's stream
  (`gateway/local_desktop_ui.py:91-100`).
- Their **reads** become server→client requests (`preview.read`, `preview.act`, `terminal.read`,
  `window.read`, `theme.apply`, `theme.pick`, `tour`, `setup_beat`) sent to every subscriber.

Answer unknown requests with `-32601` quickly. Otherwise the tool waits for its timeout, 15–300 s
(`local_desktop_ui.py:49-67`). Source `tui` gets only the `project` surface toolset (:792).

---

## 1. Summary table

Column meanings:

- **Route**: one of the §0 letters.
- **Replay**: "ring" = replayed from memory while the ring holds it; "no" = live only; "DB" = the content also
  reaches the stored transcript (see §3).
- **Mobile**: whether a `gui`/`tui` authority session viewer on `/api/ws` receives it.

| Event | Route | Replay | Mobile? | Desktop rendering |
|---|---|---|---|---|
| agent.print | X | ring | yes | not handled |
| agent.terminal.output | S | ring | yes, when the session's turn started the process | writes the chunk into the read-only terminal tab for `process_id` |
| approval.cancelled | G (legacy) | no | arrives, but only about **legacy** sessions; never yours | clears those approvals |
| background.complete | S | ring (not DB) | yes, only to callers of `prompt.background` on a subscribed socket | system row `[bg id] text` |
| billing.step_up.verification | L | no | only on the socket that called `billing.step_up` | Settings → Billing step-up flow |
| bot_relay.outbox.pending | G | no | yes (broadcast) | hermes-bots plugin |
| browser.progress | L | no | only to the caller of `browser.manage` | ignored |
| btw.complete | S | ring (not DB) | yes | system row `[btw "q"] text` |
| connection.request | X | ring; also `pending_connection` on resume | yes | connections card on the `manage_connections` tool row |
| connection.update | S (session owner); G for account operations | ring / no | yes | updates the card or the connectors settings |
| cron.changed | G | no | yes | refetch cron |
| display.install.done | G | no | yes | hermes-bots plugin |
| display.install.log | G | no | yes | hermes-bots plugin |
| display.lease | G | no | yes | hermes-bots plugin |
| display.status | G | no | yes | hermes-bots plugin |
| error | L | no | **no**: the authority never emits it | error card on the bubble, plus toast or onboarding |
| free_tier.challenge | G | no | yes | hidden challenge window |
| gateway.ready | direct first frame | no | yes | boot / handshake |
| groups.changed | G | no | yes | hermes-bots plugin |
| message.complete | S | ring; DB (the reply row) | yes | settles the bubble (Q1) |
| message.delta | X | ring (streaming type, coalesced) | yes | appends with segment dedupe |
| message.interim | X | ring; DB (assistant rows) | yes | seals the segment / interim bubble |
| message.reaction | X (`desktop_ui`) | ring; DB (`display_metadata.reactions`) | yes, if the tool is enabled | sets reactions on the row |
| message.start | S (claim) | ring | yes | arms the turn |
| moa.aggregating | X | ring | yes, only when reasoning is shown | pet pose |
| moa.phase | X | ring | yes, only when reasoning is shown | reasoning line |
| moa.progress | X | ring | yes, only when reasoning is shown | reasoning line |
| moa.reference | X | ring | yes, only when reasoning is shown | reasoning block |
| model_catalog.changed | G | no | yes | invalidates model options |
| provider.auth.changed | G | no | yes | a provider sign-in's health changed (v1.1): a banner on the thread list while one is stale |
| notice | L | no | **no** | not handled |
| notification.clear | X / S | ring | yes | dismisses the toast by key |
| notification.show | X / S | ring | yes | keyed toast |
| onboarding.ended | G | no | yes | onboarding state |
| pairing.changed | G | no | yes | change tick |
| pane.reveal | X (`desktop_ui`) | ring | yes (gui) | reveals a pane |
| pet.changed | G | no | yes | change tick |
| pet.generate.progress | L | no | only to the caller of `pet.generate` | pet store |
| pet.hatch.progress | L | no | only to the caller of `pet.hatch` | pet store |
| platforms.changed | G | no | yes | change tick |
| plugin.card | S | ring; **DB** (note row) | yes | system row, or the plugin's directive component |
| preview.close | X (`desktop_ui`) | ring | yes (gui) | closes a preview tab |
| preview.open | X (`desktop_ui`) | ring | yes (gui) | opens a preview tab |
| preview.restart.complete | S | ring | yes, only to callers of `preview.restart` | restart task |
| preview.restart.progress | S | ring | same | restart task |
| projects.changed | G | no | yes | live-sync |
| prompt.suggestion | S | ring | yes | composer ghost text |
| reaction | X | ring | yes | floating hearts |
| reasoning.available | X | ring | yes, when reasoning is shown | reasoning part (replace) |
| reasoning.delta | X | ring (streaming) | yes, when reasoning is shown | reasoning part (append) |
| request.cancel | S | ring | yes | closes the matching server-request card |
| review.summary | S | ring | yes | memory-write row |
| session.control.update | S | ring | yes | goal/loop/heartbeat stack |
| session.info | S / X | ring | yes | session state |
| session.reclaimed | G (legacy) | no | arrives, but only about legacy sessions | runtime gone |
| session.resume_progress | L | no | **no** (authority `session.resume` replaces it) | not handled |
| session.title | L | no | **no**: the authority sends the title in `session.info` | title |
| session.usage | X / S | ring | yes | usage meters |
| sessions.changed | G | no | yes | live-sync |
| setup.ready | G | no | yes | setup gate |
| skills.changed | G | no | yes | not handled |
| skin.changed | G (+ S for a session config set) | no / ring | yes | applies the skin |
| status.update | X / S | ring | yes | compaction / goal / fallback rows |
| subagent.complete | X / S | ring | yes | subagent tree |
| subagent.progress | X / S | ring | yes | subagent stream line |
| subagent.spawn_requested | X / S | ring | yes | creates the tree node |
| subagent.start | X / S | ring | yes | creates the tree node |
| subagent.thinking | X / S | ring | yes (text only when reasoning is shown) | thinking line |
| subagent.tool | X / S | ring | yes | tool line |
| terminal.close | S | ring | yes | closes the terminal tab |
| thinking.delta | X | ring (streaming) | yes | "provider wait" label only |
| tip.show | X (`desktop_ui`) | ring | yes (gui) | tip bubble |
| todo.updated | X | ring; also `todo_state` on resume | yes | Tasks list in the status stack |
| tool.complete | X | ring; DB (tool row) | yes | settles the tool row |
| tool.generating | X | ring | yes | "drafting tool" status |
| tool.output_risk | L | no | **no** (not projected by the authority) | not handled |
| tool.progress | X | ring | yes | progress on the tool row |
| tool.start | X | ring | yes | tool row |
| voice.interrupted | L | no | only the socket that started voice | not handled |
| voice.partial | L | no | same | not handled |
| voice.status | L | no | same | not handled |
| voice.transcript | L | no | same | not handled |
| wake.detected | L | no | same | wake routing |
| approval.request ★ | S | ring; also `prompts` on resume | yes | approval card |
| approval.settled ★ | S | ring | yes | removes the card |
| clarify.request ★ | S | ring; also `prompts` on resume | yes | clarify card |
| clarify.settled ★ | S | ring | yes | removes the card |
| session.replay_gap ★ | direct (overflow) | no | yes | re-resume |
| plugin.\<id\>.\<event\> ★ | S (`emit_to_session`) or G (`broadcast_plugin_event`) | ring / no | yes | plugin `host.onEvent` only |
| agent.step ★ | X | ring | yes | not handled |
| session.updated ★ | S | ring | yes | (session-mutate result) |
| session.tools_changed ★ | S | ring | yes | UNCONFIRMED |

★ = not in the contract's `x-notifications`, but emitted on the authority stream (§4).

---

## 2. The specific questions

### 2.1 Streaming: segments, `turn_id` / `segment` / `offset`, interim, `rendered`, `verbose`

**Identity of a turn's frames.**

- `TurnSegments` (`tui_gateway/stream_segments.py:25-46`) is created when the authority claims a turn, in
  `_stamp_claim` (`gateway/session_authority.py:1626-1642`). The `message.start` it publishes carries
  `{turn_id}`, a uuid4 hex.
- Each string `message.delta` is stamped `{turn_id, segment, offset}`. `offset` is how many UTF-16 code units of
  this segment were sent *before* this chunk; it then advances by the chunk's UTF-16 length (`:36-40`).
- Each `message.interim` is stamped `{turn_id, segment}` (the segment it seals). It then increments `segment`
  and resets `offset` to 0 (`:42-46`).
- A `null` delta carries **no** stamp (`:68`).

**A segment** is one contiguous run of assistant prose between interim seals. Typical shape:
commentary → tool calls → more commentary → final answer. Each piece before a tool batch is sealed as its own
segment.

**`text: null`** is the "segment boundary". The agent calls `stream_delta_callback(None)` before tool lines.

- It is published only on a local route, and only when deltas were streamed into a segment not yet sealed
  (`gateway/run_turn_runner.py:445-463`).
- It does **not** advance `segment`; only an interim does. Clients should treat it as "close the visible
  streaming box".
- Desktop ignores empty or null deltas (`MS:657`). The classic CLI closes its reply box
  (`hermes_cli/gateway_agent.py:1111-1131`).

**`message.interim` and the deltas.** There are two producers on the authority:

1. `interim_assistant_cb(text, already_streamed)` (`run_turn_runner.py:468-483`) publishes
   `{text, already_streamed}` for any non-blank commentary.
   - `already_streamed: true` means the same text already arrived as deltas in the current segment. The seal
     **closes** that segment; it adds no new content.
   - `already_streamed: false` means the commentary was never streamed (for example a provider without
     deltas). The text is **new** and must be shown.
2. `seal_streamed_reply()` (`:436-442`) runs when a follow-up turn takes over. It publishes `{text: "",
   already_streamed: true}`, or `{text: <held reply>, already_streamed: false}` when a queued held reply is
   released.

**Replace or append?** Desktop never reads `already_streamed` (it has no match in desktop).

- If a streaming bubble exists, desktop seals it and **replaces/merges** its text with the interim `text` as
  the authoritative copy (`MS:791-908`).
- Otherwise it creates a standalone interim bubble.
- A seal for a segment already passed is a duplicate (`admitSegmentSeal`).

For Android:

- An interim seals the open segment.
- If `text` is non-empty and a segment is open, replace that segment's text with `text`.
- If `text` is non-empty and no segment is open, add a bubble.
- If `text` is empty, only close the segment.
- Then start a new segment for later deltas.

**Delta dedupe** (desktop `segment-identity.ts:33-66`). Keep a per-session cursor `{turnId, segment, end}`:

- A new `turn_id` or a higher `segment` resets the cursor.
- A lower segment, or a chunk whose `offset + len` ≤ `end`, is a re-send: drop it.
- A partial overlap: apply only the unseen tail.

Reconnect replays and superseded attempts do re-send frames (`stream_segments.py:1-12`). A repeated
`message.start` with the same `turn_id` is a no-op.

**`rendered`** is the output of `agent.rich_output.StreamingRenderer`, which produces terminal ANSI for the Ink
TUI (`tui_gateway/render.py:1-36`).

- It is only set by the legacy `prompt_turn._emit_delta` (`tui_gateway/prompt_turn.py:843-850`).
- **`agent/rich_output` does not exist in the v1.0.7 tree**, so `_rich` returns None and `rendered` is never
  set. The authority never sets it on deltas either.
- Ignore it. On `message.complete`, desktop uses `text || rendered`.

**`verbose: true`** is set only by legacy emitters when the session's `/verbose` mode is on
(`tui_gateway/agent_callbacks.py:144`, `tui_gateway/tool_progress.py:412`). The authority's reasoning
publishers never set it (`gateway/local_viewer_events.py:53-54,147-148`). Ignore it.

Coalescing: `message.delta`, `reasoning.delta` and `thinking.delta` are "streaming" types. They may be coalesced
(~33 ms) and do not advance the durable watermark (`event_replay.py:40`, `session_events.py:177-178`).

### 2.2 `message.start` `display_kind` / `display_text` / `notification_category`

These come from `admission_display(payload)` (`gateway/session_automation.py:422-434`) and are set **only for an
automation admission**. That is a producer wake (`local_automation_v1`), or a native envelope's `automation`
block, that runs as a turn.

- `display_kind` is one of the producer card kinds `internal_notification`, `process_complete` or
  `async_delegation_complete` (`gateway/response_filters.py:39-50`). `plugin_card` is explicitly excluded,
  because a card is never a turn (`:429`).
- `display_text` is the card text.
- `text` is the admission's model text.
- `notification_category` is only ever `"diagnostic"` (`:432-433`).

An ordinary user turn's `message.start` is `{turn_id}` only.

Desktop does **not** render a live card from these fields. Its only live use is "a start with any
`display_kind` does not continue a stopped reply" (`interrupted-reply.ts:82-86`). It renders these kinds from
**history** (`display_messages` rows with `display_kind`):

- `async_delegation_complete` and `process_complete` become a `BackgroundResult` card. The body is parsed from
  the `[ASYNC DELEGATION…` / `[IMPORTANT: …` / `Cron job` envelope (`apps/desktop/src/lib/chat-messages/hydration.ts:497-527,963-966`).
- The other notice kinds become system rows from `display_metadata.display_text` (`:255-268,529-563`).

Android could do better: render an "async result" header from `display_text` when `display_kind` is present.

### 2.3 `message.complete`: outcomes, usage and the other fields

The authority builds it in `completion_payload` (`gateway/session_settlement_recovery.py:66-125`) and publishes
it in `_publish_completion` (:128-148).

| Field | Meaning |
|---|---|
| `text`, `content` | Final reply; the two are identical. `""` when silenced (`silenced`). On a local viewer turn whose reply was streamed, this is the final text (`:53-63`). |
| `admission_id` | The admission this turn ran. |
| `outcome` | `completed`, `cancelled` (stored as `interrupted`), `failed` or `rejected` (store vocabulary: `persistence/authority/admissions.py:3,300`). |
| `status` | TurnStatus: `complete` (completed), `interrupted`, `error` (anything else) (`:70-71`). |
| `error_surface` | `{layer, code, retryable, provider?, model?, resets_at?, billing_url?, org_id?, usage_limit?{gauge_id, scope, limit_name, resets_at_ms?, message, suggestions[{model, label, note, provider}], credits?{action}, current_model}}`, open model (`tui_gateway/contracts/events.py:246-274`). Built for every `status: error` (`:80-87`). |
| `response_previewed`, `response_transformed`, `warning`, `unsaved`, `billing`, `failure_reason`, `reasoning` | Local-viewer turns only (`:88-103`). `warning` also carries the gateway restart/shutdown notice (`:142-147`). `unsaved` is set together with `warning` and `failure_reason: "disk_full"` when the reply could not be stored (`:139-140`). `billing` = `{provider, provider_label, model, billing_url, is_nous, message, unverified?}`. `reasoning` = the last reasoning text. |
| `response_reused` | `text` repeats a reply this turn already delivered (streamed or sealed). Settle in place; **don't add text** (`:104-105`). |
| `usage` | `tui_usage(stats)` (`gateway/session_usage.py:226-257`): `{model, input, output, reasoning, prompt, completion, total, calls, context_used?, context_max?, context_percent?, context_source?, context_estimated?, compressions?, cache_hit_pct?, avg_latency_s?, avg_tps?, active_subagents?, plan_gauge?, cache_warm_until?}`. Session-cumulative. Contract: `common.py:28-56` (it also allows `cost_usd`, `cost_status` and `dev_credits_spent_micros`, which the authority does not set). |
| `persisted_turn` | `{row_ids[], complete, user_row_id?, final_assistant_row_id?, user_row_ids?, submission_id}` (`:115-117`; contract `events.py:292-307`). **This is the only place a live client learns stored row ids.** |

The contract fields `error`, `recoverable`, `partial` and `paused` (`events.py:327-333`) are **never set by the
authority** (grep finds no producer in `gateway/`). They come from legacy and compute-host paths.

Desktop's handling of the rest:

- `partial`: keeps the streamed text and marks the bubble failed.
- `paused`: on an interrupted status, marks the reply paused.
- `unsaved`: ignored.

### 2.4 `tool.start` / `tool.complete` / `tool.progress` / `tool.output_risk`

**Authority `tool.start`** (`gateway/run_turn_progress.py:96-108`): `{tool_id, name, context, tool_call_id,
tool_name, args, labels?}`.

- `context` is `build_tool_preview(name, args, max_len=80)`.
- `args` is bounded: anything over 64 KiB of JSON keeps scalar fields cut to 4 KiB each
  (`gateway/session_tool_events.py:4-22`).
- `tool_call_id` and `tool_name` are duplicates added for gateway consumers. They are **not in the contract**,
  which is `extra="forbid"` (`events.py:451-463`). Tolerate them.
- **Not sent by the authority:**
  - `args_text`: the legacy `/verbose` pretty-printed args (`tui_gateway/tool_progress.py:310-311`), redacted
    and capped at 1000 chars / 16 lines (`:24-58`).
  - `preview`: only on legacy child-watch mirror rows.

**`labels[]`** is `ToolLabel` (`tui_gateway/contracts/common.py:149-168`): `{kind: "connector"|"mcp"|"tool", app,
action, emoji, text, name, preview}`. It describes the inner calls of the `tool_call` bridge (tool_search).
Render `text`, or `app` and `action` in separate columns; never parse `name`.

**Authority `tool.complete`** (`run_turn_progress.py:111-122,1090-1109`) = the start fields plus:

- `is_error`.
- `result`: a **string**, ≤64 KiB. Longer results become `{"output"|"error": <first 32 KiB>, "truncated":
  true}` (`session_tool_events.py:25-30`).
- `result_text`: only when the session's tool progress mode is `verbose`.
- Local-viewer extras (`gateway/local_viewer_events.py:207-232`):
  - `duration_s`
  - `inline_diff`: the rendered edit diff the classic CLI printed, from `render_edit_diff_with_delta` against a
    before-snapshot taken at tool start (:188-204). It is a text block of unified diff lines. It may contain
    ANSI colour (UNCONFIRMED; desktop strips "chrome" in `stripInlineDiffChrome`,
    `fallback-model/index.ts:858`). `null` when there is no diff.
  - `image_path`
  - `todos` and `revision` (todo tools only)
- **`summary` is legacy-only.** It comes from `tui_gateway/tool_progress.py:96-113`, for example "Did 3
  searches in 2.1s"; the authority never adds it. Use it if present; otherwise derive from `result`.
  `result_text` is the redacted, capped Result block for verbose mode.

**`image_path`** comes from `agent/terminal_image.py:357-385`. It is set for `vision_analyze`
`args.image_url`, `image_generate` `result.image`, or any result `image_path` / `screenshot_path`, only when the
value is a local image path and the call did not fail.

- It is an **absolute path on the gateway host**.
- Desktop ignores the top-level field. It reads the image key from `result` and resolves local paths through
  REST `GET /api/fs/read-data-url?path=…&session_id=…` or `/api/files/download` (`apps/desktop/src/lib/media.ts:244-290`).
- The dashboard also serves `GET /api/media?path=…` → base64 data URL, for "remote clients that can't read this
  machine's disk" (`hermes_cli/web_routers/files.py:581-600`). That endpoint only serves files under
  `$HERMES_HOME/{images,screenshots,cache}` (`:560-570`), with a size cap, and is auth-gated.
- The JSON-RPC socket has no image fetch method.
- So a remote client needs the bridge to proxy one of these REST reads. A workspace image outside the media
  roots is 403 on `/api/media`.

**`tool.progress`** comes from an MCP server's `notifications/progress` for a running call, throttled to one per
500 ms per call. The payload is `{tool_id, name, progress, total?, percent?, message?}` (`events.py:510-522`).

- The authority publishes it **regardless** of the tool-progress display setting (`local_viewer_events.py:138-141`);
  legacy gates it (`tool_progress.py:384-388`).
- Desktop draws `message` and `percent` on the tool row and clears them on `tool.complete`.

**`tool.output_risk`** `{tool_id, name, risk, findings[], redacted}`.

- `risk` comes from the executor's `risk_metadata`, default `"low"` (`tui_gateway/tool_progress.py:391-399`).
  The other values are UNCONFIRMED; look in the scanner `agent/tool_executor.py:1084`.
- **Only the legacy sidecar emits it.** `local_viewer_events.publish_progress` drops it (`:142-143`). A mobile
  client never sees it, and desktop does not handle it.

**`tool.generating`** `{name}`: the model is streaming that tool call's arguments. Desktop shows it as a status
line ("drafting …") and creates no row.

### 2.5 `todo.updated`

**Payload:** `{todos: [...], revision: int}`.

- It is the full snapshot, published after a todo tool completes on a local-viewer turn
  (`run_turn_progress.py:1102-1104`).
- It is normalised by `_normalize_todo_state` (`tui_gateway/tool_progress.py:119-132`): `{todos:[], revision:0}`
  is dropped, and an empty list at revision ≥ 1 is a real clear.
- `revision` increases monotonically; keep the highest.

**Item shape** (from the todo tool; desktop `apps/desktop/src/lib/todos.ts:28-86`): `{id, content, status:
"pending"|"in_progress"|"completed"|"cancelled", parent?}`. Desktop drops items with no `id` or `content`, or
with a bad status.

**On resume,** `session.resume.todo_state` is the newest todo tool result in the transcript
(`gateway/session_controls.py:162-165`, `tool_progress._todo_state_from_history`).

**Desktop** shows a nested "Tasks X/Y" list in the composer status stack and clears an unfinished list at
`message.complete`.

### 2.6 `subagent.*`

**Payload** `SubagentEventPayload` (`events.py:705-743`), built by `_subagent_payload` (`tool_progress.py:463-479`).
The fields are in wire order:

- Always: `goal`, `task_count` (default 1), `task_index` (0-based).
- Optional identity: `subagent_id`, `parent_id`, `child_session_id`, `delegation_id`, `depth`, `model`,
  `tool_count`, `toolsets[]`.
- Optional rollup: `input_tokens`, `output_tokens`, `reasoning_tokens`, `api_calls`, `files_read[]` (≤40),
  `files_written[]` (≤40), `output_tail[{tool, preview, is_error}]` (≤8).
- Optional detail: `tool_name`, `text` (the event's preview), `status`, `summary`, `duration_seconds`,
  `tool_preview`.

`failure_reason` and `cost_usd` are passed by the child (`agent/subagents/child_run.py:1283-1290`) but **dropped**
by the payload builder; they are not in `_SUBAGENT_FIELDS`.

**Identity and grouping:**

- `subagent_id` is the per-child key.
- `parent_id` is the spawning subagent's id (`None` = the session's own agent). Nesting = follow `parent_id`.
  `depth` is the nesting level; desktop does not read it.
- `delegation_id` groups one `delegate_task` call's batch. `task_index` / `task_count` give the position in that
  batch, shown as "set N · i/n" in the CLI (`agent/subagents/progress.py:280-296`).
- `child_session_id` opens the child's own session: `session.transcript {session_id, subagent_id}`
  (protocol.md §2.5). Other methods: `subagent.list`, `subagent.tail`, `subagent.interrupt`, `subagent.steer`.
  The app reads a child with `session.transcript {session_id, subagent_id, cursor}`, polled while
  `running`, and the proxy allows `subagent.steer` (text queued as the child's next user row,
  `agent/interrupt_control.py` `steer`; it never reaches an approval) and `subagent.interrupt` (stops
  that child only). All of them check the socket owns the session (`_current_session_steer_authority`).
  `subagent.list` and `subagent.tail` are read-only but unused, so they stay closed.
- The identity kwargs ride on every relayed event (`progress.py:337-351`).
- Desktop falls back to `${parent_id||'root'}:${task_index}:${goal}` when `subagent_id` is missing.

**Per event:**

| Event | Meaning |
|---|---|
| `spawn_requested` | `delegate_task` accepted the goal; the child has not started. `text` = goal. |
| `start` | The child is running. `text` = goal. |
| `tool` | The child called a tool. `tool_name`, plus `tool_preview` = `text` = the args preview (`tool_progress.py:476-478`). |
| `progress` | **Batches** the child's last 5 tool names into one line, `"🔀 [set 2 · 1/3] read_file, terminal, …"` (`progress.py:378-381,439-446`). |
| `thinking` | The child's reasoning chunk. `text` is **removed when the session hides reasoning** (`tool_progress.py:473-474`). |
| `complete` | `status` ∈ `queued`, `running`, `completed`, `failed`, `error`, `timeout`, `interrupted` (`common.py:192-202`). Adds `text` = summary[:160] (or the error), `summary` = summary[:500] (or the error), `duration_seconds`, tokens, `api_calls`, `files_read`, `files_written` and `output_tail` (`child_run.py:1271-1292`). The failure path sends `status`, `duration_seconds` and `summary` only (`:1004-1013`). |

`subagent.text` (the per-token child reply) is never published to viewers (`local_viewer_events.py:132-133`).

**Scope:**

- During the spawning turn: route X.
- A background (async) `delegate_task` child outlives the turn. It is published on S with an **empty execution
  stamp** (`local_viewer_events.py:109-126`).
- Desktop drops `subagent.*` frames that have no session id (`apps/desktop/src/lib/gateway-events.ts:67`).

**History:** there are no subagent rows in `display_messages`. Only the `delegate_task` tool row appears (no
content), plus an `async_delegation_complete` user row when an async result lands. The desktop tree is live-only.

### 2.7 `moa.*` (Mixture of Agents)

`/moa` marks one user turn as MoA. Before each model iteration, a preset's **reference models** are queried in
parallel. Their answers are then given to the **aggregator** (the acting model), which still owns tool calling
(`agent/moa_loop.py:1-6,1320-1368`).

The sequence per iteration (cached iterations skip the fan-out):

1. `moa.progress {label, refs_done, refs_total}`, once per reference as it finishes.
2. `moa.reference {label, text, index, count}`, once per reference (1-based `index`), after the fan-out.
3. `moa.phase {phase: "aggregator", refs_done, refs_total, aggregator}`.
4. `moa.aggregating {aggregator}`.

The authority publishes them **only when the session shows reasoning** (`local_viewer_events.py:142-161`).
`moa.aggregating` is ungated in legacy but gated here. Reference text may be privacy-redacted
(`moa.privacy_filter`).

Desktop puts them in the reasoning disclosure:

- `◇ MoA refs d/t — label`
- `◇ Reference i/n — label\n<text>`
- `◇ MoA aggregating…`

### 2.8 `plugin.card` (detailed; the planned custom-UI channel)

**How a plugin posts one** (`hermes_cli/plugins_capability_ctx.py:122-132`, `hermes_cli/plugin_cards.py`,
`gateway/plugin_cards.py`, and the docs at `apps/docs/content/en/user-guide/features/plugins.md:1087-1160`):

```python
result = ctx.post_card(
    {"id": "sugg_8f2c1a",                       # optional, [A-Za-z0-9_-]{1,64}; default uuid hex[:16]
     "text": "Hermes thinks deploy-checklist could help your team.",   # required, 1..2000 chars
     "directive": {"name": "wisdom-share",       # optional, [a-z][a-z0-9-]{0,63}
                   "attrs": {"id": "sugg_8f2c1a"}}},  # ≤16 keys [a-z][A-Za-z0-9_-]{0,63}, str values, ≤2048 chars JSON
    session_key=session_key)                     # or origin=..., or the session bound in context
# await ctx.apost_card(...) on the gateway loop
```

**Requirements and limits:**

- The plugin needs the `conversation.cards` capability (`hermes_cli/plugin_cards.py:26,68-71`). Under
  `plugins.isolation: host`, third-party plugins get `PluginHostUnsupported`.
- Validation: `gateway/plugin_cards.py:51-95`.
- Rate limit: 6 cards per (plugin, session) per 60 s (`:35`).
- Group chats are refused.
- It never raises. The result is `{ok: true, card_id, status: "queued"|"duplicate"}` or
  `{ok: false, error, certain?: false, detail?}`.

**Delivery path:**

1. The card is admitted into the session FIFO as a producer wake (`gateway/plugin_cards.py:163-235`).
2. At the FIFO head it is **always written as a note** (`gateway/session_completion_notes.py:33-34,113-146`):
   no model turn and no tools.
3. That writes a **user-role row** (`append_completion_note`, `persistence/sqlite/conversation/_store/detached_results.py:32-59`):
   - `content` = `"[<plugin_id> posted a card <opaque16hex>]"` (the model only ever sees this, `plugin_cards.py:98-106`)
   - `display_kind` = `"plugin_card"`
   - `display_metadata` = `{completion_note:[...], completion_admission, display_text, plugin_card:{plugin_id, card_id, directive?}}`
4. **Then** it publishes live on route S (`session_completion_notes.py:142-144`).

The live frame:

```json
{"type":"plugin.card","session_id":"…","payload":{"plugin_id":"my-plugin","card_id":"sugg_8f2c1a",
  "directive":{"name":"wisdom-share","attrs":{"id":"sugg_8f2c1a"}},"text":"Hermes thinks …"},"seq":42}
```

**Ordering:** an idle session shows it immediately. A running turn finishes first, and earlier user messages
run first.

**Same `card_id` posted again:**

- Same content: a `duplicate` receipt and no second row or event.
- Different content: refused with `card_conflict` (`plugin_cards.py:223-225`).
- There is **no replace/update semantics**. The docs say "A card is never edited: the plugin's component shows
  the current state for its `id`" (`plugins.md`).
- So live updates must come from somewhere else. The component fetches state itself, for example by calling
  `plugin.<id>.<method>` RPC (`ctx.register_rpc`) or listening for `plugin.<id>.<event>` session events (§4).
- Desktop also drops a second live card with the same (plugin_id, card_id) (`apps/desktop/src/lib/chat-messages/plugin-card.ts:26-32`).

**Persistence:** **yes.**

- `session.resume` with `display_projection: true` (and `session.transcript`) returns the row as
  `{role:"user", text:"[my-plugin posted a card …]", display_kind:"plugin_card",
  display_metadata:{display_text, plugin_card:{plugin_id, card_id, directive?}, completion_note,
  completion_admission}, row_id, timestamp}`.
- `display_metadata` is passed through `bounded_display_metadata` (`tui_gateway/session_history.py:432-435`).
- Desktop renders the stored row like the live card, and a stored row wins over a live copy
  (`apps/desktop/src/app/session/hooks/use-session-actions/plugin-card-overlay.ts:4-16`).

**Desktop rendering:**

- If the card has a `directive` **and** a desktop plugin registered that name in the `transcript.directives`
  area, it renders `render({attrs, source:'', streaming:false, sessionId})`
  (`apps/desktop/src/components/assistant-ui/transcript-directive.tsx:125-131`; SDK
  `apps/desktop/src/lib/transcript-directives.ts:23-50`).
- Otherwise (no directive, or a name nobody claims) it renders `text` as a system row.
- In-tree directive names: only core `preview` (`apps/desktop/src/app/contrib/controller.tsx:397-405`). No bundled
  plugin registers one.
- The same directive syntax `::name{k="v"}` in assistant text also renders inline.

**Recommendation for Android:** keep a registry keyed by `directive.name`; render `attrs` natively and fall back
to `text`. Hydrate from `display_kind == "plugin_card"` rows, and dedupe live and stored copies on
`(plugin_id, card_id)`.

### 2.9 `message.reaction` and `reaction`

**`message.reaction`** `{row_id: int, reactions: [{emoji, author: "agent"|"user", at, seen?}], role:
"user"|"assistant"}` (`tools/react_to_message_tool.py:24-61`; contract `common.py:227-235`).

- It comes from the `react_to_message` tool. That tool needs the `desktop_ui` toolset (`gui` only) **and**
  `display.message_reactions: true` (default off, `:67-69`).
- `reactions` is the **full** list for that row after the write. Tapback rules: one per author, the same emoji
  clears, a different one replaces (`persistence/sqlite/conversation/_store/messages.py:458-482`).
- Stored in the row's `display_metadata.reactions`, so `display_messages` carries it.
- Live events carry stored row ids **only** in `message.complete.persisted_turn` (`user_row_id`,
  `final_assistant_row_id`, `row_ids`).
- When the id is unknown, `role` is the fallback: the tool targets the latest user message by default
  (`react_to_message_tool.py:40-49`). The comment at :58 says "`role` lets the renderer match a live message
  without a durable row id".
- Desktop matching:
  1. The bubble whose `rowId == row_id`.
  2. Else the newest bubble of `role` with no `rowId`, which then adopts the id (`GE/desktop-bridge.ts:61-124`).
- User reactions are written with `message.react {session_id, row_id | newest_role, emoji, author?}` →
  `{row_id, reactions}` (`gateway/session_reactions.py:14-60`). **No event is published for them**; other
  viewers see them only on the next resume.

**`reaction`** `{kind}`: an affection detector on the user's own words (`agent/turn_context.py:885-901`,
`agent/reactions.py`).

- The only kind is **`vibe`**: "ily", "<3", "good bot", "thank you"/"thanks"/"ty", or heart emoji.
- It is cosmetic. Desktop bursts hearts.

### 2.10 `session.control.update`

`{control: SessionControlSnapshot}` (`tui_gateway/contracts/config_free_tier_control.py:745-844`). Published by
`gateway/session_control_actions.py:169`, and after a tool if the revision changed
(`local_viewer_events.py:174-185`).

```text
control  = {goal|null, loop|null, heartbeat|null, revision: str (hash, "" when empty), updated_at: float}
goal      = {title, status, turns_used, max_turns,
             contract{outcome, verification, constraints, boundaries, stop_when},
             subgoals[str], gates[{command, timeout_seconds, max_retries, attempts, last_exit_code?}],
             created_at?, updated_at?, paused_reason?, last_verdict?, last_reason?,
             wait_barrier?: {type:"until", until_at, reason} | {type:"session"|"pid", target, reason}}
loop      = {prompt, status, mode, interval_seconds, current_delay, times, until, max_ticks, ticks_fired,
             created_at, last_fired_at, next_due_at, awaiting_response, deferred_by_goal,
             paused_reason?, last_stop_reason?}
heartbeat = {prompt, status, interval_seconds, created_at, last_fired_at, fire_count}
```

Desktop-observed enums:

- goal `status`: `active` / `done` / `paused`.
- `last_verdict`: `blocked` / `continue` / `done` / `skipped` / `wait`.
- loop `mode`: `interval` / `self_paced`.
- heartbeat `status`: `active` / `paused`.

Desktop rejects any snapshot whose field set does not match exactly; Android should parse leniently. Same
`revision` = unchanged.

Read with `session.control.read`; act with `session.control {action: goal.pause|goal.resume|goal.clear|goal.unwait|loop.pause|loop.resume|loop.stop|subgoal.add|subgoal.remove|subgoal.clear|heartbeat.pause|heartbeat.resume}`
(`config_free_tier_control.py:847-870`).

### 2.11 `status.update`, `agent.print`, `notice`, `error`

**`status.update`** `{kind, text}`. On the authority:

| Kind | Source |
|---|---|
| `lifecycle` | Agent lifecycle diagnostics (`agent/status_output.py:125-127`). |
| `compacting` | A lifecycle line marked as compaction progress (`agent/conversation_compression.py:169-172`). |
| `compacted` | `:112`. |
| `warn` | Degraded-path warnings (`status_output.py:129-131`). |
| `fallback` | Provider fallback switch (`agent/fallback_notice.py:134,139`). |
| `goal` | `/goal` judge verdict (`gateway/run_goals.py:280-291`). |

These are published via `run_turn_progress.py:1244-1251`.

Legacy-only kinds: `loop`, `heartbeat`, `process` (`tui_gateway/session_notifications.py:253,332,618,732`), and
`status` (`server.py:737`).

Desktop acts on:

- `compacting` / `compressing` → spinner on.
- `compacted` / `ready` → off.
- `process` → `process.list` refresh.
- `goal` → goal status text.
- `fallback` → one system row.
- Everything else, including `warn` and `lifecycle`, is ignored.

**`agent.print`** `{text}`: one line the agent printed through `_print_fn` during a local-viewer turn, such as
subagent completion, compaction, errors or budget notices (`local_viewer_events.py:40-42`). The classic CLI
prints it; desktop ignores it. It is good material for a "details" log.

**`notice`** `{message}`: legacy only (`tui_gateway/model_switch.py:473`). It never reaches mobile.

**`error`** `{message, code?, error_surface?}`: legacy only.

- The authority has **no** `error` event (grep finds no `event_type='error'` in `gateway/`).
- Turn failures arrive as `message.complete {status:"error", error_surface}`.
- Method failures arrive as JSON-RPC error responses.

### 2.12 `notification.show` / `notification.clear`

**`notification.show`** `{text, level, kind, ttl_ms?, key?, id?, detail?}`:

- `level` ∈ `info` / `warn` / `error` / `success`.
- `kind` ∈ `sticky` / `ttl`, plus legacy `agent` (`tui_gateway/session_registry.py:69`). Only `ttl` uses
  `ttl_ms`; desktop treats anything else as sticky.
- `key`: show again with the same key = **replace in place**. Desktop's toast id = `key || id`.
- `detail`: an expandable body (the low-disk prune question).

Authority producers:

| Producer | Notice |
|---|---|
| Agent `AgentNotice` (`agent/credits_tracker.py:376-389`) via `run_turn_progress.py:1143-1153` | Credits notices: keys `credits.*`, including `credits.restored` and `credits.window.*` |
| `/login` (`gateway/slash_commands_login.py:40-55`) | Sticky; key `login:<hex>` |
| Worktree recreated | ttl 15 s; key `workspace.recreated` (`gateway/session_policy.py:1372-1375`) |
| Auto-prune advisor | `gateway/run_housekeeping_disk.py:150-175` |
| Plugin `ctx.post_message` to a local session | Sticky; key `plugin-message:<id>:<hex>` (`gateway/plugin_messages.py:117-122`). This is **not persisted**: a plugin message to a local chat is only a toast. |

**`notification.clear`** `{key, scope?: "session"|"account"}` (`events.py:553-564`):

- `session`: this session no longer needs the notice.
- `account`: the account recovered, for every session.
- Absent: withdraw it outright.

A client that shows one notice for many sessions removes this session's claim and dismisses the toast once no
claims remain.

### 2.13 `connection.request` / `connection.update`

The `manage_connections` / `manage_catalog` tool opens a backend-owned operation that waits on the user, with a
deadline of 600 s (`tools/connectors/operation.py:19`).

**`connection.request`** (`tui_gateway/contracts/connectors_operation.py:209-227`): `{op_id, seq, deadline_at,
timeout_seconds, targets[], tool_call_id?, display?{suggested[]}}`.

- Published through the agent's `connection_callback` on the turn (`gateway/local_desktop_ui.py:342`).
- Restored on resume as `pending_connection` (`gateway/session_connections.py:30-34`).

**Target** (`:121-200`):

- Base: `{name, kind: connector|mcp|plugin|skill, action: authorize|connect|disable|enable|install|reconnect|remove,
  state: pending|initiated|connected|skipped|failed|expired|not_connected, resolved?, detail?, instructions?,
  connect_url?, connection_id?, alias?, attempt?}`.
- MCP rows: `required_env[{name, required, secret, default, prompt?}]`,
  `launch{kind: remote|stdio, target, env?, cwd?, previous_target?}`, `tools`, `tool_count`, …
- Catalog rows: `display`, `description`, `tier`, `scan`, `phase`, `approved`, …

**`connection.update`** = the full snapshot `{op_id, seq, deadline_at, settled, settled_at?, settled_by?,
targets[], owner{type:"session", session_id}}`, plus for one transition `{target, from, to, actor:
user|backend_watcher|clock, detail?}` (`:242-254`).

- Session operations go on route S (`local_desktop_ui.py:141-163`). Account (settings-page) operations are
  broadcast by the legacy handler (`tui_gateway/methods_connectors.py:421`).
- Apply a frame only if its `seq` is higher than the one held.

**How to answer:** `connection.respond {op_id, owner:{type:"session", session_id}, result: {targets:[{name,
status:"approved"|"skipped", detail?, env?}], settled_by?: "continue", said?}}` → `{status:"ok", settled}`
(`connectors_operation.py:274-311`; served by the authority, `gateway/session_connections.py:10`).

- **`settled_by: "continue"`** means "stop waiting": the operation settles now with whatever is unresolved, and
  the model's tool call returns.
- Other settle reasons are `all_resolved`, `deadline` and `interrupt`.
- Also: `connectors.operation.status`, `connectors.operation.wake` (the browser leg came back), and
  `connectors.connect {reconnect:true}` (Try again).
- ⚠ `env` carries credential values for an MCP install. That matters for the bridge's credential rule.

### 2.14 Side agents, suggestions, previews and the rest

**`prompt.suggestion`** `{text, turn_id}`.

- After a turn settles and the FIFO is idle, one prediction request runs. Its text is published only if the
  session is still idle on that turn (`gateway/session_prompt_suggestion.py:1-80`).
- Show it as ghost text. Accepting fills the draft and never sends.
- Desktop accepts it only if `turn_id` equals the last `message.start` `turn_id` and `message.complete` has
  arrived. A later `message.start` invalidates it.

**`review.summary`** `{text}`: the background memory/skill review after a turn, for example
"💾 Memory updated …".

- Not fenced to a generation; route S (`gateway/run_turn_runner.py:556-566`; also `gateway/session_refine.py:69`).
- Desktop shows a memory-write row. It is not persisted as a transcript row (UNCONFIRMED).

**`background.complete`** `{task_id, text}` and **`btw.complete`** `{task_id, question, text}**:

- Start them with `prompt.background {session_id, text, attachments?}` (`/bg`) or
  `prompt.btw {session_id, text, attachments?}` (`/btw`). Each returns `{task_id}` at once
  (`gateway/session_tui_side.py:207-266`).
- The caller **must be subscribed** to the session (`:46-47`).
- The answer arrives on route S. On failure, `text` is `"error: <reason>"` (:176-186).
- **Never written to the transcript**: "never an admission, never a FIFO turn, never a row in the parent
  transcript" (`:6-8`). Only the replay ring holds it.
- `/btw` answers a side question over a snapshot of the conversation. `/bg` runs a fresh agent on the session's
  route.

**`preview.restart.progress`** `{task_id, text, level?}` and **`.complete`** `{task_id, text}`: the desktop
"restart dev server" hidden agent, started with `preview.restart {session_id, url, cwd?, context?}`
(`session_tui_side.py:301-346`). Not relevant to mobile.

**`preview.open`** `{url, label}` and **`preview.close`** `{url}`:

- From the `open_preview` and `preview` tools; `url: ""` closes every tab (`tools/open_preview_tool.py:70-90`,
  `tools/preview_tool.py`).
- `url` may be a local file path or a localhost URL on the gateway host.

**`pane.reveal`** `{pane}`: one of `chat`, `files`, `terminal`, `review`, `sessions` (`tools/focus_pane_tool.py:11`).

**`tip.show`** `{selector, text, title?, side?: top|right|bottom|left}`: a CSS selector into the desktop DOM
(`tools/tip_tool.py`). It is meaningless on Android; ignore it.

**`agent.terminal.output`** `{process_id, chunk}` and **`terminal.close`** `{process_id}`:

- Background processes started by the session's turns stream their output on route S
  (`gateway/local_desktop_ui.py:112-138`). Routing is by the process's `session_key`, recorded when a turn ran.
- The sinks are installed only if no other sink is already present (`:132-136`). Whether the legacy sidecar
  wins in practice is UNCONFIRMED.
- ⚠ These chunks fill the 512-frame replay ring and can push turn frames out.
- `terminal.close` means the tab was closed (the `close_terminal` tool, or the process ended). The process may
  still run.
- Methods (authority, `gateway/session_ancillary.py:27-32`):
  - `process.list {session_id}` → `{processes:[{session_id (= process_id), command, cwd, pid, status,
    output_preview, output_tail, exit_code, …}]}`
  - `process.kill {session_id, process_id}` → `{status: killed|already_exited|not_found|error, output, …}`
  - `process.stop {session_id}` (kill all)

  Contract: `tui_gateway/contracts/tools_commands.py:95-154`.
- There is no "read" method; desktop's read-back is the `terminal.read` server request.

**`session.reclaimed`** `{session_id, stored_session_id, reason: idle_timeout|lru_evict|ws_orphan_reap}` and
**`approval.cancelled`** `{session_id, stored_session_id, reason, cancelled_count, request_ids[]}`:

- Legacy sidecar broadcasts about **legacy** sessions (`tui_gateway/session_lifecycle.py:611-653`). They reach
  every socket on route G, but name sids you do not hold.
- The authority equivalents are `approval.settled` / `clarify.settled` (when a prompt's generation ends,
  `gateway/session_pending_controls.py:57-69`) and `session.replay_gap`. Ignore unknown sids.

**`session.resume_progress`** `{phase: "history", status: loading|complete|failed, message_count?, message?}`:
legacy deferred resume only (`tui_gateway/session_registry.py:621-657`).

**`request.cancel`** `{id, method, reason: timeout|interrupted|shutdown|resolved|session_closed}`: withdraws a
server→client request (`srq-…`) on route S (`gateway/session_server_requests.py:286-305`).

- `resolved` = another viewer answered.
- `interrupted` = every recipient declined or disconnected, or the turn stopped.
- Close only the matching card.

**`approval.request`** `{kind:"approval", prompt_id, execution_generation, command, description,
choices:["once","deny",("session"),("always")], edit?, timeout_s?}` and **`clarify.request`**
`{kind:"clarify", prompt_id, execution_generation, question, choices[], multi_select, timeout_s?}`
(`gateway/session_pending_controls.py:19-52`):

- Route S. Also in `session.resume.prompts`.
- When `edit` is present, choices are only `once` / `deny`.

**`approval.settled` / `clarify.settled`** `{prompt_id, execution_generation}`: published when the prompt is
answered (by anyone) or its generation ends (`:57-69,89-91`). Remove the card.

### 2.15 `display.*`: the agent-owned display ("Bot Screen")

A profile's headless **Xvnc + Xfce desktop** that the agent drives for computer use. A human can watch it via
noVNC (`display.observe` mints a ticket for `/api/display/ws`) and take over through a **lease** (`holder:
agent|human`, `epoch`) (`tui_gateway/contracts/display.py:1-205`).

| Event | Payload |
|---|---|
| `display.status` | `DisplayStatus`: `{profile, supported, installed, missing[], running, pid?, display?, geometry, install_command?, blocker?, placement, image_switch?, lease, profile_key, …}`. Sent when the screen starts or stops. |
| `display.lease` | `{profile_key, lease}` |
| `display.install.log` | `{profile_key, line}` |
| `display.install.done` | `{profile_key, code: 0 ok \| -1 cancelled \| -2 no sudo, status}` |

All four are route G broadcasts from the legacy display methods (`tui_gateway/methods_display.py:45,216,230`,
`methods_display_watch.py:102,147`). Desktop handles them only in the hermes-bots plugin. Watching the screen
from Android would need a noVNC client behind the bridge; out of scope.

### 2.16 Global and app-level events

| Event | What it is | Emitter |
|---|---|---|
| `gateway.ready` | First frame. `{skin, skin_etag, change_events, replay_epoch, heartbeat, resumed_handshake, session_authority, reply_surface, skin_profile?, profile_skins?}` | `tui_gateway/ws.py:955-975`; protocol.md §2.2 |
| `skin.changed` | `SkinPayload` `{name, description, colors, light_colors, dark_colors, branding, banner_logo, banner_hero, tool_prefix, help_header, customCSS, profile?}`. Open model; `{}` when the engine failed. Map `colors` tokens onto the Material theme if wanted. | Change watcher G (`tui_gateway/change_watcher.py:240-280`), `config.set skin` (`methods_config_set.py:547`), and per-session S (`gateway/session_tui_config.py:252`) |
| `setup.ready` | `{provider_configured, inference_provider, free_tier_account, free_tier_route, has_identity, other_providers, error, error_code?, retryable?, retry_after?, finished_at}`: the free-tier bootstrap finished | `hermes_cli/free_tier_bootstrap.py:282-283`, G |
| `free_tier.challenge` | `{type:"browser", url, required, expires_in, message, attempt}`: the account service wants a browser challenge (desktop loads it hidden) | `hermes_cli/anon_challenge.py:331`, G |
| `onboarding.ended` | `{run_id, stored_session_id, outcome: done\|skipped\|replaced\|deleted}` | `tui_gateway/methods_onboarding.py:386`, G |
| `billing.step_up.verification` | `{verification_url, user_code}`: device-flow step-up for billing scope | `tui_gateway/methods_session.py:1818-1832`, L (only to the caller of `billing.step_up`) |
| `pet.changed` | `{enabled, slug?, displayName?, scale?, spritesheetRevision?}` | watcher G |
| `pet.generate.progress` | `{token, count, index?, dataUri?}` | L (`_pet_emit` with sid `""`, `methods_session.py:171-176`) |
| `pet.hatch.progress` | `{event, detail?, state?, done?, total?}` | L |
| `voice.status` / `voice.partial` / `voice.transcript` / `voice.interrupted` / `wake.detected` | **The gateway host's microphone** (STT and wake word run server-side). Sent to the socket that turned voice on (`tui_gateway/methods_voice.py:38-52`). Irrelevant to a phone. | L |
| `groups.changed` | `{room_ids?, broadcast_id?}`: Group Chat rooms moved | watcher G (`change_watcher.py:938`) |
| `bot_relay.outbox.pending` | `{}`: drain the bot-relay outbox | watcher G (`:935`) |
| `cron.changed` | `{}`; refetch the cron list | watcher G, polled from file mtimes (`:922-938`) |
| `platforms.changed` | `{}`; refetch platform status | watcher G |
| `pairing.changed` | `{}`; refetch pairing | watcher G |
| `skills.changed` | `{}`; refetch `commands.catalog` | watcher G |
| `model_catalog.changed` | `{}`; an open picker re-reads `model.options` | watcher G |
| `sessions.changed` | `{profiles?, changes?[{profile, seq, session_ids?, deleted_ids?, full_refresh, tree_changed}], full_refresh?, broadcast_id?}`; empty `{}` = legacy full refresh | watcher G (`events.py:931-966`) |
| `projects.changed` | `{profiles?, profile_seqs?, full_refresh?, broadcast_id?}` | watcher G |

The watcher thread starts on the first WebSocket connection (`tui_gateway/ws.py:979`,
`change_watcher.py:1063-1085`), so `/api/ws` clients get these. Sessions and groups are throttled to ≥2 s / ≥1 s
(`:943`). On a host-scoped socket, skin frames are tagged with `profile`.

The legacy-routed events **`browser.progress`** `{message, level}` (`methods_browser.py:105-110`) and
**`session.title`** `{session_id, title}` (`tui_gateway/prompt_turn.py:889`) do not reach an authority viewer.
On the authority the auto-title arrives as a republished `session.info` (`run_turn_progress.py:1186-1202`).

**`session.info`** is `SessionLiveInfo` (`common.py:75`, open model): model, title, cwd, branch, `running`,
`usage`, `pending`, and so on. It is published on create/resume, at idle, after model picks, and when the title
lands (`gateway/session_local.py:499-539`, `session_authority.py:600`). **`session.usage`** is
`{usage: Usage, …deprecated top-level counters}` (`gateway/session_usage.py:260-284`), sent after each API call
and at turn end; read `usage`.

### 2.17 What `display_messages` carries after the fact

`session.resume {display_projection:true}` → `display_messages` = `display_projection(history)`
(`gateway/session_controls.py:139-146,879-882`) → `tui_gateway/session_history.py:356-438`
`_history_to_messages`. Micro-compaction "model_only" rows are filtered first (:149-153).

**Message row:** `{role: user|assistant|system, text, timestamp?, row_id?, display_kind?, display_metadata?}`.

- Assistant rows also carry `reasoning`, `reasoning_content`, `reasoning_details`, `codex_reasoning_items` and
  `codex_message_items` when present (`:376-382,429-430`).
- Codex commentary is projected by `agent/history_commentary.py:159-183`.

**Tool row:** `{role:"tool", name, context, tool_call_id?, timestamp?, display_metadata?, args?, labels?,
content?}`.

- `content` is included **only** for `write_file`, `patch`, `skill_manage` and `clarify` (`:396-407`).
- Tool rows carry **no** `row_id`, `duration`, `summary`, `image_path` or `is_error`.
- On the authority, tool rows also carry no `inline_diff`: `tool_result_metadata_callback` is wired only by the
  legacy sidecar (`tui_gateway/agent_callbacks.py:161`). That was inferred from grep.

**Dropped rows:** `display_kind: "hidden"`, user `[System: …` markers, and empty rows.

**`display_kind` values seen:**

| Value | Meaning |
|---|---|
| `skill_invocation` | Text replaced by the `/skill args` invocation |
| `steer` | The user's mid-turn words |
| `failed_turn`, `auto_continue` | Also inferred from legacy text (`:338-349`) |
| `model_switch`, `personality_switch` | |
| `internal_notification`, `process_complete`, `async_delegation_complete` | Background/async results; `display_metadata.display_text` |
| `plugin_card` | §2.8 |
| `content_refused` | Desktop list (UNCONFIRMED server side) |

**`display_metadata` keys seen:**

- `reactions[{emoji, author, at, seen?}]`
- `plugin_card{plugin_id, card_id, directive?}`, `display_text`, `notification_category`, `completion_note[]`,
  `completion_admission`
- `withheld_prompt`, `typed_ask`
- `error`, `error_surface` (gateway-refused turns: `session_settlement_recovery.py:171-178`)
- `commentary_withheld`
- Desktop also reads `interrupted`, `task_count`, `voice_aside`, submission ids and `content_refused.notice`.

**Checklist: does history carry it after the fact?**

| Item | In `display_messages`? |
|---|---|
| Plugin cards | ✅ |
| Reactions | ✅ (`display_metadata.reactions`) |
| Async-delegation and process results | ✅ (typed user rows) |
| Interim segments | ✅ as ordinary assistant rows. Each commentary is the assistant message that carried `tool_calls`; inferred from `_history_to_messages`, not traced end to end. |
| Todos | ❌ as rows; ✅ via `session.resume.todo_state` |
| Subagent progress or summaries | ❌. Only the `delegate_task` tool row (no content); use `session.transcript {subagent_id}` |
| `/bg` / `/btw` results | ❌ |
| `review.summary` | ❌ (UNCONFIRMED) |
| MoA references | ❌ (persisted as MoA trace files, not rows) |
| Notifications, status lines, `agent.print` | ❌ |

---

## 3. Per-event notes not covered above

- **`reasoning.delta`** `{text}`: streamed reasoning. **`reasoning.available`** `{text}`: a whole reasoning block
  from a non-streaming provider, truncated to 500 chars at the source (`agent/turn_response_intake.py:196`).
  - Both are published only when `show_reasoning(turn)` is true (`local_viewer_events.py:50-54,145-148`). For
    `gui`/`tui` that flag defaults to `display.show_reasoning`, default **on** (`:64-87`).
  - Desktop appends deltas to the reasoning part. `available` replaces it unless reply text already exists.
- **`thinking.delta`** `{text}`: the "kawaii spinner" status phrase, where `""` clears it
  (`local_viewer_events.py:43-44`). It is not model reasoning; desktop uses it only as a "waiting on provider"
  label.
- **`session.replay_gap`** `{replay_epoch, latest_seq}` (no `seq`): your subscription overflowed and was
  dropped. Call `session.resume` again (`session_events.py:182-189`).

## 4. Events on the authority stream that are not in the contract

| Event | Payload | Source |
|---|---|---|
| `approval.request`, `approval.settled`, `clarify.request`, `clarify.settled` | §2.14 | |
| `session.replay_gap` | §3 | |
| `agent.step` | `{iteration}`, per agent loop step | `gateway/run_turn_progress.py:1118`. Desktop ignores it. |
| `session.updated` | A `session.mutate` result (model, workspace, rewind, compress, …) | `gateway/session_mutations.py:469`, `session_messaging_compress.py:163`, `session_deferred_pick.py:97` |
| `session.tools_changed` | `{…, execution_generation}` when an MCP change altered the session's tool manifest | `gateway/session_local_mcp.py:324-328` |
| `plugin.<plugin_id>.<event>` | See below | |

`plugin.<plugin_id>.<event>` comes from two plugin calls:

- `ctx.emit_to_session(session_id, event, payload)` → route S to that session's viewers. It **is** in the replay
  ring (`hermes_cli/plugin_rpc.py:45-52`, `hermes_cli/plugin_events.py:96-129`,
  `gateway/session_plugin_rpc.py:56+`).
- `broadcast_plugin_event(plugin_id, event, payload)` → route G to every client (`plugin_events.py:67-93`).

Related plugin hooks:

- `ctx.register_rpc` adds `plugin.<id>.<name>` methods. Calling one needs `session:control`; the
  `plugin-rpc-v1` capability is listed in `runtime.describe` (`gateway/session_plugin_rpc.py:1-53`).
- `ctx.request_client(session_id, name, payload)` asks a viewer through the `plugin.request` server request
  (`plugin_rpc.py:55-75`).

Together with `plugin.card`, these give a full custom-UI channel:

- the **card** is the durable anchor;
- **session events** push live state;
- **RPC** lets the client pull or act.

(Bridge note: `policy.go` would need to allow `plugin.*` methods, after the approval-safety check that
AGENTS.md requires.)

## 5. UNCONFIRMED

- The values of `tool.output_risk.risk` other than `low`; the event never reaches mobile anyway.
- Whether `inline_diff` contains ANSI escapes.
- Whether the authority's process-output sinks or the legacy sidecar's win in the shared process
  (`local_desktop_ui.py:132-136`).
- Whether `review.summary` text is persisted anywhere visible.
- `session.tools_changed` full payload.
- That interim commentary appears in `display_messages` as separate assistant rows (inferred, not traced).
- That `content_refused` is a stored `display_kind` (desktop recognises it; no server producer found).

## Staged memory writes (v1.0.7)

With `memory.write_approval` on, the memory tool doesn't write. It stages the write as
`$HERMES_HOME/pending/memory/<id>.json` (`approval/write_approval.py` `stage_write`), as
`{id, subsystem, action, summary, origin, created_at, payload}`. The payload is the tool call:
`{action: add|replace|patch|remove|batch, target: memory|user, content, old_text, matched_entry, operations}`.
A replace or remove is pinned to the whole entry it matched (`matched_entry`), and approving
applies to that entry or fails. Background reviews stage the deletes they may not make
unattended here too, with `origin: background_review`. Hermes then tells the user to run
`/memory pending`.

No RPC lists them. `/memory approve|reject <id>` (`hermes_cli/write_approval_commands.py`) runs
through `command.dispatch` (`tui_gateway/methods_tools.py` `_cmd_memory`). With no session, that
acts on the launch profile. Replies: `Approved 1 memory write(s).`, plus any overwritten or
removed entry, or `Failed:` and the reason; `Rejected pending memory write '<id>'.`; or
`No pending memory write with id '<id>'.`

The bridge reads the files (`internal/memwrites`) and sends the verdict on its own connection:
`GET /v1/memory/pending`, then `POST .../{id}/approve` (approval key, so biometrics) or
`.../reject`. Each verdict is audited with the write's text. The app socket keeps only the read
forms of `/memory`. `/memory approval off` turns the gate off, so it stays refused.
