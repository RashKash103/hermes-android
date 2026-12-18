# Hermes v1.0.7 spikes 4, 5, 6, 8, 9, 10 + Routines

Source: NousResearch/hermes-agent tag **v1.0.7** (`git describe` = `v1.0.7`), read-only clone at
`/tmp/claude-1000/s/972873912850/scratchpad/src/hermes-agent`. I only read the source. Nothing was run.
All `path:line` references are relative to that root. **UNCONFIRMED** marks a claim the source points
to but that no test or explicit code path proves.

---

## 0. Background: the "shared gateway" socket (needed for every spike)

* **Endpoint.** The `/api/ws` path is still correct: `tui_gateway/ws.py:1-4` ("Mount as
  `@app.websocket("/api/ws")`"). On the messaging gateway process, `gateway/run_api.py:600-700`
  takes the upgrade. It redeems a **one-use ticket carried in the WS subprotocol**
  (`_gateway_ws_ticket_from_subprotocol`, run_api.py:616). Native (operator) grants are
  **loopback-only** (`native_peer`, run_api.py:621-623, then the 4403 close at 637-641). The ticket's
  profile binds the socket to that profile's `SessionAuthority` (run_api.py:670-677). Then
  `handle_ws(..., auth_identity={...,'native_bootstrap': True}, subprotocol=CANONICAL_GATEWAY_PROTOCOL, operator=...)`
  runs (run_api.py:687-697).
* **The first frame is `gateway.ready`.** Its payload carries `session_authority: true` and
  `reply_surface: true` when the socket is bound to the authority (`tui_gateway/ws.py:950-956`).
* **"Shared gateway" means the socket is bound to `AuthorityConnection`.** In that mode
  `gateway/session_controls.py` answers every request. Its method table is
  `AuthorityConnection.handlers()` at session_controls.py:297-363. Any method missing from it
  gets JSON-RPC `-32601 unknown_method` (session_controls.py:466-472).
  `tui_gateway/ws_legacy_fallback.py:24-35` then forbids a legacy fallback for every
  `session.*`, `prompt.*` and `message.*` method. Only a short allowlist is exempt:
  `session.most_recent`, `session.active_list`, `session.events.stats` and `session.foreign.*`.
  This is why `session.title`, `session.delete` and similar calls are refused.
* **"Standalone"** has two forms. One is the stdio TUI sidecar (`tui_gateway/entry.py`). The other is
  `hermes serve`/`hermes dashboard` with `dashboard.sessions: legacy`. That second form is an
  in-process dispatcher (`hermes_cli/web_routers/chat_ws.py:680-700`) that runs the legacy
  `tui_gateway/methods_session.py` handlers, for example `session.delete` @1064 and `session.title`
  @1113. With the default `dashboard.sessions: gateway`, the dashboard simply **relays** the socket to
  the gateway's ticketed `/api/ws` (`hermes_cli/web_server_session_relay.py:1-14`), so the client
  sees the same authority.

---

## 1. Spike 4: does `session.resume` on the Matrix session stream Matrix-originated turns live?

**Answer: YES for the core stream, with caveats.**

### How the fan-out works
1. `session.resume` → `AuthorityConnection.resume` (session_controls.py:786). For a non-local row it
   resolves to the **messaging lineage root** with `messaging_owner_ref` (session_controls.py:818-824).
   It then calls `authority.attach(...)` (session_controls.py:860). `attach` joins the viewer to
   `LiveSession.event_stream` (`gateway/session_authority.py:426-465`, `_join_viewer`).
2. Authorization does **not** require the viewer to own a messaging session. The owner check applies
   to `Platform.LOCAL` only (`session_authority.py:270-307`, especially 300-304). A cold Matrix row is
   mounted with `restore_routed_session` (session_authority.py:288-294).
3. Every live session has one `SessionEvents`. Its `.publish()` writes the frame to a
   `FanoutTransport` (every attached viewer) plus a replay ring (`gateway/session_events.py:162-200`).
   Frame shape:
   ```json
   {"jsonrpc":"2.0","method":"event","params":{
     "type":"message.delta","session_id":"<root sid>","seq":123,"replay_epoch":"<hex>",
     "authority_epoch":7,"execution_generation":42,"admission_id":"...",
     "payload":{"text":"Hel","turn_id":"...","segment":0,"offset":0}}}
   ```
4. **Matrix turns use the same publisher.** Inbound non-command messages go to
   `_hm_authority_admission` → `_hm_admit_to_fifo` → `session_ingress.admit_message` →
   `authority.admit_native` (`gateway/run_inbound.py:1295-1363`, `gateway/session_ingress.py:48-55`,
   `session_authority.py:765-831`). The authority's drain claims the row and publishes
   `message.start` (`_stamp_claim`, session_authority.py:1626-1642). It then runs the turn through
   `runner._handle_message` (session_ingress.py:409-410).
   `TurnRunner.__init__` sets `_approval_owner` to `(authority, logical_owner(session_id), generation)`
   for non-local sources (`gateway/run_turn_runner.py:319-340`). `_publish_execution`
   (run_turn_runner.py:342-346) then sends frames to `authority.publish_execution`
   (session_authority.py:1448-1471), which calls `event_stream.publish`.
5. Settlement publishes `message.complete`
   (`gateway/session_settlement_recovery.py:68-74,125-141`).

### Events a viewer receives for a Matrix-originated turn
| Event | Messaging turn? | Citation |
|---|---|---|
| `session.info` (`pending` list includes the Matrix user's text, `input_id` = Matrix event id) | yes | `_publish_pending` session_authority.py:569-600; `_pending_receipt` 554-567 (text taken from `native_text_v1.event.text`) |
| `message.start` | yes | session_authority.py:1641 |
| `message.delta` (`{text}`) | yes. The callback is installed whenever `_approval_owner` is set | run_turn_runner.py:445-454 |
| `tool.start` / `tool.complete` | yes | `gateway/run_turn_progress.py:1078-1101` |
| `agent.step` | yes | run_turn_progress.py:1118 |
| `status.update` (compaction) | yes | run_turn_progress.py:1248 |
| `message.complete` (`text`, `admission_id`, `outcome`, `status`) | yes | session_settlement_recovery.py:68-74, 141 |
| `message.interim`, `message.delta {text:null}` boundary, `todo.updated`, `tool.generating`, `reasoning.delta`/`thinking.delta`, `agent.print`, MoA events | **no, local-viewer turns only** | run_turn_runner.py:433-443, 463, 476-486; run_turn_progress.py:1102-1104; `gateway/local_viewer_events.py:1-11` ("a messaging route never installs them") |

**Caveats**
* Slash commands typed in Matrix (`/new`, `/title`…) are **not** admitted to the FIFO: they skip it
  when `event.get_command()` is set (run_inbound.py:1305). So they produce no message stream. Only
  side effects show up (see spike 6 on `/new`).
* Subscribe on the id the resume reply returns (`result.session_id`). Events use the **logical owner
  (lineage root)** id (run_turn_runner.py:328-330). The routing index may name a compression **tip**.
* Reconnect with `session.events.since {session_id,last_sequence,replay_epoch}`
  (session_controls.py:841-858), then `session.resume`.
* Evidence that a viewer may attach and submit to a Telegram lane:
  `tests/gateway/test_messaging_file_attach.py:91-120`, `test_authority_cold_route_recovery.py:400`,
  `test_canonical_typed_voice_stop.py:90`. **UNCONFIRMED:** I found no end-to-end test that asserts
  a viewer receives `message.delta` from a *native* messaging turn. The claim rests on the code path
  above.

### Example
```json
→ {"jsonrpc":"2.0","id":"1","method":"session.resume","params":{"session_id":"20261218_101500_ab12cd34","omit_messages":true}}
← {"jsonrpc":"2.0","id":"1","result":{"session_id":"…","stored_session_id":"…","messages":[],"messages_omitted":true,
   "message_count":214,"running":false,"authority_epoch":7,"replay_epoch":"…","last_sequence":0,
   "subscription_id":"…","revision":31,"execution_generation":12,"pending":[],"queue_held":false,
   "prompts":[],"info":{…},"pending_connection":null,"open_requests":[]}}
```
(The result fields come from session_controls.py:883-896.)

---

## 2. Spike 5: does a WS prompt into the Matrix session post to the Matrix room?

* **Assistant reply: YES, it is posted to the Matrix room.** A viewer's `prompt.submit`
  (session_controls.py:960-996, `submission()` 1049-1079) becomes a turn built with
  `MessageEvent(text=..., source=live.source)` (`gateway/session_ingress.py:348-356`), where
  `live.source` is the Matrix source. The turn's stream consumer uses
  `runner._delivery_adapter_for(ctx.source)` (run_turn_runner.py:394-420), and the final response is
  queued for the adapter (session_ingress.py:425-436, delivered by `deliver_response`
  session_ingress.py:573-596). So the reply (streamed or edited per Matrix's streaming config) and its
  attachments go to the room **and** to WS viewers.
* **User's message: NO.** I found no path that echoes the viewer's prompt text into the room. Adapters
  only send turn output. The prompt is stored in the transcript and carries a private
  `local_operator_v1` provenance stamp when the WS principal is not the Matrix user
  (session_authority.py:1066-1076; `gateway/session_operator.py:16-21`). (Searched for viewer echo:
  none.) **UNCONFIRMED by test.** So the room shows a bot reply with no visible question. Plan the UX
  for that.
* Exception: once the chat has moved on (`/new` in Matrix), the old session is **detached**. Its
  replies then go to app viewers only, never the room (`gateway/session_detached.py:1-27`).
* Requirements for a submit: the socket must have `session.resume`d the session first, otherwise you
  get `permission_denied` + `SUBSCRIPTION_REQUIRED` (session_controls.py:1051-1052). `submission_id`
  (or `input_id`) is required (1059-1061). Allowed params are listed at 1053-1056.
```json
→ {"jsonrpc":"2.0","id":"2","method":"prompt.submit","params":{"session_id":"<root sid>","submission_id":"app-7f3c","text":"what's on my calendar?"}}
← {"jsonrpc":"2.0","id":"2","result":{"admission_id":"…","status":"queued", …}}   // asdict(AdmissionReceipt)
```

---

## 3. Spike 6: session keys, key → session id, and `/new`

### Key format
* `session_keys.py` (15 lines) only parses the namespace (`profile_from_session_key`, :8-15).
  Keys are **built** by `gateway/session.py:752-797 build_session_key`. The namespace comes from
  `_session_key_namespace` (session.py:704-713): `agent:main` for the default profile, otherwise
  `agent:<profile>`. The layout is `<ns>:<platform>:<chat_type>[:<chat_id>][:<thread_id>]`. DMs never
  add the user when `chat_id` is set (session.py:776-797).
* Matrix sets `chat_id=room_id` and `chat_type="dm"` for DMs
  (`plugins/platforms/matrix/adapter.py:1911-1975`). That gives
  **`agent:main:matrix:dm:!roomid:server`**, plus `:<thread_event_id>` when the message is inside a
  Matrix thread (in-thread replies keep the room's chat_type, adapter.py:1267).
* A conversation the chat moved past gets the key `agent:main:detached:<session_id>`
  (session_detached.py:41-51).

### Key → session id mapping (`SessionEntry`)
`gateway/session.py:499-575`. `SessionEntry.to_dict()` (session.py:575-601) writes:
```json
{"session_key":"agent:main:matrix:dm:!abc:example.org","session_id":"20261218_101500_ab12cd34",
 "created_at":"…","updated_at":"…","display_name":"…","platform":"matrix","chat_type":"dm","metadata":{},
 "input_tokens":0,"output_tokens":0,"…":"…","suspended":false,"resume_pending":false,
 "is_fresh_reset":true,"was_auto_reset":false,"auto_reset_reason":null,"reset_had_activity":false,
 "prev_session_id":null,"yolo":false,"yolo_toggle":null,"transport_profile":"default",
 "origin":{"platform":"matrix","chat_id":"!abc:example.org","chat_type":"dm","user_id":"@me:example.org", "…":"…"}}
```
New ids come from `new_session_id(now, hex_len=8)` (`gateway/session_lifecycle.py:29-30`), which gives
`YYYYMMDD_HHMMSS_xxxxxxxx`.

### Resolving key → current session id over the socket
* **No RPC takes a session key.** `session.list` accepts only
  `{limit, title, include_hidden, scope:'live'|'stored', workspace, picker, query, cursor}`
  (session_controls.py:696-707).
  * Live rows contain `{session_id,id,title,source,started_at,message_count,model,running}`
    (session_controls.py:752-759).
  * Stored rows contain `{id (lineage root), session_id (tip), resolved_id, title, source, started_at,
    message_count, model, running}`, plus `picker:true` fields
    `{preview,cwd,workspace,git_branch,last_active_at,pinned,last_reply}`
    (`gateway/session_listing.py:67-70`, `gateway/session_picker_fields.py:24-43`).
  * Stored listing includes messaging rows under their lineage root (session_listing.py:141-152). It
    only answers a native-bootstrap transport (`_native_reader`, session_listing.py:78-81).
  * There is **no `chat_id`, `session_key` or `origin` in any row**. The app can filter
    `source == "matrix"` and pick the newest by `last_active_at`. That works for exactly one Matrix
    DM. It cannot tell rooms apart.
* `sessions.changed` events (`tui_gateway/contracts/events.py:929-966`:
  `changes[].{profile,seq,session_ids,deleted_ids,full_refresh}`) say which ids changed, so re-list
  then.
* **Sidecar fallback (recommended for exact key lookup):**
  * **Primary:** the SQLite table `gateway_routing(scope TEXT, session_key TEXT, entry_json TEXT,
    updated_at REAL, PK(scope,session_key))` in `<HERMES_HOME>/state.db`
    (`persistence/sqlite/_schema_ddl.py:387-393`). `entry_json` is the dict above
    (`gateway/session_persistence.py:907-973`). Read it read-only, query by `session_key`, and
    `json_extract(entry_json,'$.session_id')`. **UNCONFIRMED:** the meaning of `scope`. The code says
    "the resolved sessions_dir" (session_persistence.py:589).
  * **Legacy mirror:** `<HERMES_HOME>/sessions/sessions.json`, mode 0600, written atomically
    (session_persistence.py:1033-1035). It has the shape
    `{"_README": "...", "<session_key>": <entry dict>, ...}` (README text at :35-40).
    `gateway.write_sessions_json` turns it on and defaults to **true** (`gateway/config.py:690,706`).
    It is also written when the DB save fails (session_persistence.py:982). `gateway/mirror.py:86-122`
    shows the reader logic (skip keys starting with `_`, match `origin.platform/chat_id/thread_id`).
  * The `sessions` table (`_schema_ddl.py:192-237`) also has `session_key`, `chat_id`, `chat_type`,
    `parent_session_id`, `ended_at`, `end_reason` and `title`. The newest un-ended row per
    `session_key` is another fallback.

### `/new` or `/reset` in Matrix
* Handler: `gateway/slash_commands_session.py:331-411`. It stops the running turn, then calls
  `SessionStore.reset_session(session_key)` (session.py:1286-1320):
  * mints a **new session id**;
  * creates the new row with **`parent_session_id = old id`** and `model_config={"_reset_from": old}`
    (`gateway/session_recovery.py:502-523`);
  * ends the old row with `end_reason="session_reset"` (session.py:1312-1314);
  * sets `is_fresh_reset=True` on the entry.
  * `/new <title>` also titles the new session (slash_commands_session.py:384-386).
* Then `_announce_route` (session_recovery.py:488-493) calls `route_named`
  (session_detached.py:156-179) and then `SessionAuthority.name_lane` (session_authority.py:367-383).
  **The WS viewer's old session is detached** onto `agent:main:detached:<old id>`. The viewer can keep
  using it, but its replies never reach the room again (session_detached.py:1-27, 55-66).
* **No event tells the viewer the chat moved on.** `detach()` publishes nothing
  (session_detached.py:55-66). The app must detect it from `sessions.changed` (new id appears) or by
  re-reading the route (sidecar). **UNCONFIRMED:** whether `sessions.changed` reliably fires on reset.
  It is driven by the state.db mtime watcher, which should fire on the new INSERT.
* Lineage of a reset is `parent_session_id`. Lineage of a compression is a separate lineage
  (`store.lineage.tip/lineage`). `session.resume` on any messaging segment attaches to the lineage
  root (session_controls.py:818-824).

---

## 4. Spike 8: cron and `send_message` deliveries in the DM transcript

* **Mechanism:** `gateway/mirror.py:36-73 mirror_to_session(platform, chat_id, text, source_label, thread_id, user_id, role, session_id)`.
  It finds the session via `store.routing.session_for_origin`, falling back to sessions.json
  (mirror.py:76-110). It appends with `_append_to_sqlite`. The function builds a dict that has
  `"mirror":True,"mirror_source":label` (mirror.py:64-67), but **only `role` and `content` are
  stored**: `NewMessage(role=..., content=...)` (mirror.py:139-149). The docstring says so too:
  "`mirror` metadata is dropped at the SQLite boundary" (mirror.py:44-46).
* **Cron:**
  * **Off by default.** Per-job `attach_to_session`, then global `cron.mirror_delivery`, then False
    (`cron/scheduler_delivery.py:112-127`).
  * Eligibility: origin target always. Home or origin_fallback when enabled. Explicit targets only
    with per-job `attach_to_session: true` (scheduler_delivery.py:151-175).
  * Format: **`role="user"`**, `content = "[Cron delivery: <job name>]\n<text>"`
    (`_cron_mirror_message`, scheduler_delivery.py:212-213; call at 237-239). The job name is
    secret-redacted (205-209).
  * The `in_channel` surface (`platforms.<p>.extra.cron_continuable_surface: in_channel`,
    scheduler_delivery.py:54-71) **creates and seeds** the flat session with the same user-role
    message (`_seed_cron_session`, 286-325).
* **`send_message`:** `gateway/outbound/send.py:227-228, 382-392`. Format: **`role="assistant"`**,
  plain text, **no marker**, `source_label` = `HERMES_SESSION_PLATFORM`. Media-only sends use a
  description (`_describe_media_for_mirror`, :395).
* **Live viewers are not notified.** The mirror is a direct SQLite append with no `event_stream`
  publish (mirror.py:139-149). Re-read with `session.transcript`/`session.resume` after
  `sessions.changed`.
* **Rendering rule for the app:** for `role=="user"`, match `^\[Cron delivery: (.+?)\]\n` to show a
  "Scheduled delivery" card titled with group 1. `send_message` mirrors look like ordinary assistant
  rows and cannot be told apart (**UNCONFIRMED** whether `session.transcript` rows expose any other
  hint).
* Separate path: a cron job's own run is a `source='cron'` session (`hermes_cli/web_routers/cron.py:527-566`).
  You can read its full output that way.
* Also related: completion notes from `note_if_unviewed` (`gateway/session_completion_notes.py:113-143`)
  carry `display_kind` and `metadata.completion_note` for background or automation results. Those are
  structured, unlike mirrors.

---

## 5. Spike 9: rename and delete on the shared gateway

* **Use `session.mutate`** (revision-fenced, idempotent). Contract:
  `tui_gateway/contracts/canonical.py:87-115`. Handler: session_controls.py:1081-1102 →
  `gateway/session_mutations.py`.
  * Params, exactly: `{session_id, request_id, expected_revision, operation, payload}`, plus optional
    `expected_generation` (session_mutations.py:28, 247-253). The contract doc says
    `expected_generation` is required for delete/rewind/reset/branch/model/compress/... (canonical.py:88-89).
  * Payloads (`persistence/authority/runtime.py:400-438`):
    * `rename`: `{"title": str}`
    * `archive`: `{"archived": bool}`
    * `sidebar`: any of `{title, archived, hidden, pinned, unread}` (runtime.py:69) or `project_membership`
    * `delete`: `{}` or `{"keep_pinned": bool}`
    * `reset`: `{}`
  * Needs `session:control` (session_mutations.py:45-50). Delete also requires a history leaf
    (`require_history_leaf`, :86-88). A delete of a messaging segment resolves to its lineage root
    (:120-122).
  * On `revision_conflict`/`stale_generation`, the error's `data` carries fresh
    `revision`/`execution_generation` for one retry (session_controls.py:1091-1096, `_refusal_data`
    :35-55).
  * Get `revision`/`execution_generation` from the resume reply or from `session.info` events
    (session_authority.py:593-600).
```json
→ {"jsonrpc":"2.0","id":"3","method":"session.mutate","params":{"session_id":"<sid>","request_id":"app-ren-1",
   "expected_revision":31,"operation":"rename","payload":{"title":"Main"}}}
→ {"jsonrpc":"2.0","id":"4","method":"session.mutate","params":{"session_id":"<sid>","request_id":"app-del-1",
   "expected_revision":31,"expected_generation":12,"operation":"delete","payload":{}}}
```
  **UNCONFIRMED:** what happens to the Matrix route when you delete the session it currently names.
  Don't offer delete on the pinned Main thread.
* **Slash-command method:** `slash.exec {session_id, command:"/title foo", profile?, ask_owner?, attachments?}`
  and `command.dispatch {session_id, name, arg, profile?}` (`gateway/session_commands.py:173-182`,
  handler 504-590; contracts `tui_gateway/contracts/tools_commands.py:307,341`).
  * Works on **local** (app-created) sessions. The test `tests/gateway/test_session_commands.py:68-118`
    runs `/title` and checks it via `session.list`.
  * **Refused on a Matrix session:** `authorize_local_source(...) is not True` → `permission_denied`
    (session_commands.py:548-550; `gateway/session_local.py:155-158` returns None for non-LOCAL).
* **`prompt.submit` with text `/title foo` into the Matrix session:** the viewer row becomes
  `MessageEvent(text=...)` with the default `allow_gateway_control=True` (session_ingress.py:351;
  `gateway/platforms/event.py:131,375-385`). The runner should then treat it as a **messaging slash
  command** run as the Matrix chat, and its reply would go to the Matrix room. **UNCONFIRMED:** no test.
  Risky, since `/new` sent this way would reset the DM. Prefer `session.mutate`.
* **Standalone/legacy:** `session.title {session_id,title}` and `session.delete {session_id}` exist
  in `tui_gateway/methods_session.py:1064,1113`. They are only reachable on a non-authority
  dispatcher (stdio TUI, or `dashboard.sessions: legacy`). There they act on a **different process's
  view** and write state.db behind the gateway authority. ws_legacy_fallback.py:24-29 explicitly calls
  this a bug class. Don't use them.

---

## 6. Spike 10: attachments and files

### Getting files into a session (shared gateway)
1. **Images:** `image.attach_bytes {session_id, content_base64|data, filename?, ext?, profile?}`
   (`gateway/session_images.py:10-40`, `_stage` 47-69).
   * Inline base64, at most **25 MiB** decoded (`_ATTACH_BYTES_MAX_BYTES`,
     `tui_gateway/prompt_attachments.py:21`).
   * Types are sniffed: png, jpeg, gif, webp.
   * Staged in `<HERMES_HOME>/cache/images` (session_images.py:27-28).
   * Returns `{attached,path,mime,name,count,remainder,text:"[User attached image: …]",bytes}`.
   * The socket must be subscribed (has resumed the session) and hold `session:submit`.
2. **Audio/video:** `media.attach_bytes` (same params). Limit **64 MiB** decoded
   (prompt_attachments.py:25; session_images.py:73-92 lists the mime map, e.g. `.m4a`, `.ogg`, `.mp4`, `.webm`).
3. **Then submit:** `prompt.submit {..., attachments:[{path,mime}]}`. Rules:
   * at most **10** items (`_ATTACHMENT_LIMIT`, `gateway/session_ingress_media.py:163`);
   * each `path` must be absolute and directly inside the image cache dir (185-201);
   * mime must be an admission image type or `audio/*`/`video/*` (180-182);
   * the bytes are captured and hashed at admission (`attachments_v1`, 205-227).
   * A client that skips the explicit list (no `runtime.describe` and no
     `client.capabilities kind desktop/webapp/tui`) gets the per-connection staged queue
     auto-attached instead (session_controls.py:1068-1075, 279-289). **Call `runtime.describe`** and
     pass `attachments` explicitly.
4. **Other files (PDF, docs, …):** `file.attach {session_id, name, data_url | path | staged_upload, profile?}`
   (`gateway/session_ancillary.py:139-197`, registered at :33).
   * `data_url` is inline (`data:<mime>;base64,…`), capped at **256 MiB** (prompt_attachments.py:17-20).
     `path` must be a path **on the Hermes host**. For a messaging lane the file lands in
     `<HERMES_HOME>/attachments/`.
   * Returns `{attached,name,path,ref_path,ref_text:"@file:<path>",uploaded}`. Put `ref_text` in the
     prompt text.
   * This is tested on a Telegram lane: `tests/gateway/test_messaging_file_attach.py:91-120`.
5. WS frame cap is 384 MiB (comment at prompt_attachments.py:23-24).

```json
→ {"jsonrpc":"2.0","id":"5","method":"image.attach_bytes","params":{"session_id":"<sid>","content_base64":"iVBORw0…","filename":"photo.png"}}
← {"result":{"attached":true,"path":"/home/h/.hermes/cache/images/upload_…png","mime":"image/png","name":"…","count":1,"remainder":"","text":"[User attached image: …]","bytes":48213}}
→ {"jsonrpc":"2.0","id":"6","method":"prompt.submit","params":{"session_id":"<sid>","submission_id":"app-9","text":"what is this?",
   "attachments":[{"path":"/home/h/.hermes/cache/images/upload_…png","mime":"image/png"}]}}
```

### Files coming back from Hermes
* The agent emits `MEDIA:<path>` tags or bare local paths. Messaging adapters extract and upload them
  (`gateway/platforms/base.py:1114-1120`, `deliver_response` session_ingress.py:586-592). **On a Matrix
  lane they are uploaded to the room automatically.**
* WS events have no file field: `message.complete` has `text`, `usage`, `status`, … (events.py:313-339).
  **UNCONFIRMED** whether the WS `text` still contains the `MEDIA:` tag after delivery cleanup.
* Fetch over HTTP on the same listener:
  * `GET /api/media?path=` returns `{data_url}`. Images only (png/jpg/gif/webp/svg/bmp/ico), ≤ 25 MiB,
    and only under `<HERMES_HOME>/{images,screenshots,cache}` (`hermes_cli/web_routers/files.py:76-80, 556-600`).
  * `GET /api/files/download?path=` (files.py:1109-1126) and `/api/files/stream` (range, audio/video,
    :1129).
  * **UNCONFIRMED:** whether these dashboard routes are mounted on the gateway listener without
    `webapp.enabled`, and which auth a bridge would use (dashboard session token / ticket).

---

## 7. Routines: cron methods

| Method / route | Params | Notes |
|---|---|---|
| `cron.manage` (WS) | `{action: list\|add\|remove\|pause\|resume, name?, include_disabled?, schedule?, prompt?, repeat?, continuity?, deliver?, profile?}` (`tui_gateway/contracts/tools_commands.py:463-479`) | Legacy sidecar handler `tui_gateway/methods_tools.py:1345-1370`. Not in a `session.*` namespace, so it reaches the shared gateway through the legacy fallback for full interactive grants (ws_legacy_fallback.py:53-63). `list` → `{jobs:[CronJobRow], count, scoped?}`. `CronJobRow` (tools_commands.py:482-517) has `job_id, name, schedule, deliver, next_run_at, last_run_at, last_status, last_error, last_delivery_error, enabled, state, paused_at, prompt_preview, attach_to_session,…`. **No run-now action and no output.** For remove/pause/resume, `name` carries the job id. |
| `cron.changed` event | — | Fires when `<HERMES_HOME>/cron/jobs.json` changes (`tui_gateway/change_watcher.py:923`; events.py:964). |
| `cron.submit` / `cron.status` / `cron.cancel` / `cron.recover` (WS, canonical) | `CronRunParams`/`CronAdmissionParams` (`tui_gateway/contracts/canonical.py:510-545`) | Handled by `gateway/session_cron.rpc` (session_controls.py:489-503). These are the scheduler/worker's internal run-admission verbs, **not** a user "run now". **UNCONFIRMED** whether a client may use them. |
| `slash.exec {command:"/cron list"}` / `"/cron run <id>"` | in a **local** session | `gateway/session_cron_commands.py:1-30`: viewer connections may only *read* (`list`). Writes, including run, are refused for viewers (`_refuse_unsupported`, session_commands.py:455-460). |
| REST (dashboard routers) | `GET /api/cron/jobs?profile=`, `GET /api/cron/jobs/{id}`, `GET /api/cron/jobs/{id}/runs?limit=20`, `POST /api/cron/jobs/{id}/trigger`, `/pause`, `/resume`, `/cancel`, `DELETE /api/cron/jobs/{id}`, `POST /api/cron/jobs` | `hermes_cli/web_routers/cron.py:799-910`. `trigger` = run now (744-769). `runs` = run history of `source='cron'` sessions plus script outputs (527-566). Open each run's transcript with `session.transcript`. **UNCONFIRMED:** whether this is reachable and how it is authenticated from the bridge. |

`session.transcript {session_id, cursor?, limit=100, order:'oldest'|'latest', inline_images?, subagent_id?}`
(`tui_gateway/contracts/canonical_stored_reads.py:15-61`) reads a stored session (for example a cron
run) **without attaching**.
