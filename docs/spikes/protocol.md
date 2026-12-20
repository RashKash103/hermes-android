# Hermes v1.0.7 gateway protocol — spike findings (tickets, wire protocol, reasoning, server→client requests)

Source: `NousResearch/hermes-agent` tag **v1.0.7** (`git describe` = `v1.0.7`, commit `364f6582025d4c9c85690e1030924699f175b02d`),
read-only at `/tmp/claude-1000/s/972873912850/scratchpad/src/hermes-agent`. All paths below are relative to that root.
Nothing was run; everything is from source, tests and the in-repo docs (`apps/docs/content/en/...`).

> **Single most useful artifact for the fake gateway:** `apps/shared/src/gateway-contract.openrpc.json` (1.4 MB, generated
> from the Python Pydantic contracts in `tui_gateway/contracts/*.py`; CI fails if stale — `tui_gateway/contracts/base.py:3-10`).
> It holds `methods` (271 legacy-catalog methods), `x-canonical-methods` (62 `hermes-gateway-v1` methods with their own wire
> model), `x-server-requests` (21), `x-notifications` (82 event payload schemas). The control-socket contract has
> replayable request/reply vectors: `apps/shared/src/node/control-socket.vectors.json`. **Recommendation: vendor both files
> into the Go repo (upstream is MIT, `LICENSE:1-3` — compatible with an Apache-2.0 repo; keep the MIT notice) and drive the fake gateway + schema tests
> from them.** Note: payload/param models are `extra="forbid"` (`tui_gateway/contracts/base.py:34-50`), so an unknown param key
> is refused by the real gateway.

---

## 0. TL;DR of what changed vs. the older docs

| Older assumption | v1.0.7 reality |
|---|---|
| `/api/ws`, subprotocol `hermes-gateway-v1` | **Still true.** |
| Ticket from `hermes gateway attach --json` | Still works, but the CLI just calls a **documented public control-socket verb** (`session-ticket`) on `$HERMES_HOME/gateway.sock`. A Go bridge can mint tickets itself with no Python. |
| Ticket passed how? | As a **second WebSocket subprotocol** `hermes-gateway-ticket.<ticket>` (never in URL). Must be dialled **from loopback (127.0.0.1/::1)** with **no `Origin` header**. |
| `gateway.ready` then `client.capabilities {server_requests:true}` | `gateway.ready` is an `event` notification. On the native (ticketed) socket it advertises `resumed_handshake: true`; the modern first frame is **`client.hello`** (folds capabilities + replay + open requests). `client.capabilities` still works (legacy fallback). |
| Approvals are server→client JSON-RPC requests | **On the shared gateway (session authority) approvals and clarify are EVENTS** (`approval.request` / `clarify.request`) answered with **methods** `approval.respond` / `clarify.respond`, settled by `approval.settled` / `clarify.settled` events. Only `sudo`, `secret`, batch `clarify`, vault/desktop requests are true server→client JSON-RPC requests (`id: "srq-…"`). |
| Prompt submission | `prompt.submit {session_id, text, …}` → admission receipt `{admission_id, ref, sequence, status, outcome, authority_epoch, execution_generation}`. |

---

## 1. Tickets (spike 1)

### 1.1 Minting & validation

* Store: `gateway/runtime_bootstrap.py:28-96` (`TicketStore`).
  * `TTL_SECONDS = 30` (`:29`), `MAX_ENTRIES = 1024` (`:30`); ticket = `secrets.token_urlsafe(32)` (`:56`) — 43 URL-safe chars, 256 bits.
  * Stored only as SHA-256 hash (`:57`); **single-use** (deleted on redeem, `:83`); bound to `instance_id` (gateway boot UUID),
    `profile_id` (the canonical profile home path string), `purpose`, `subject` (`uid:<n>`), `scope` (`profile`|`host`).
  * Purpose → capabilities (`:9-20`): `interactive` = `session:create, session:read, session:submit, session:control, session:approve, session:respond`.
  * Errors: `PermissionError('invalid bootstrap ticket' | 'expired bootstrap ticket' | 'bootstrap binding rejected' | 'bootstrap capacity exhausted')` (`:47-84`).
  * All tickets revoked when gateway stops (`revoke`, `:92-94`).
* Store created per gateway boot with a fresh `instance_id = uuid4().hex` (`gateway/run_runtime.py:194-217`).

### 1.2 Control socket — the way to mint without the CLI (public contract)

Documented as a **public client contract**: `apps/docs/content/en/developer-guide/gateway-internals.md:533-639`; implementation
`gateway/control_socket.py`; vectors `apps/shared/src/node/control-socket.vectors.json`.

* Location (POSIX): `$HERMES_HOME/gateway.sock` (`gateway/control_socket.py:1-8,35-36`). If the home can't host a 0600 AF_UNIX node
  (path > ~100 bytes, Docker-Desktop virtiofs, group/other bits that won't clear) the socket lives in a temp dir and
  `$HERMES_HOME/gateway.sock.path` points at `…/hermes-gw-<sha256(home)[:16]>/control.sock` (`gateway-internals.md:582-597`).
  **A sidecar that only shares the home volume cannot follow a pointer into the other container's `/tmp`.** On a Linux named
  volume / bind mount the direct socket should work (UNCONFIRMED for a given deployment layout).
* Envelope: one connection = one request line (UTF-8 JSON + `\n`, ≤ 64 KiB) → one reply line (≤ 512 KiB) → server closes
  (`gateway/control_socket.py:6,38-39`; server waits ≤ 2 s for the request line, `:40`, `:495-497`).
  * Request: `{"protocol": 1, "id": <int|str≤128>, "verb": "<verb>", "params": {...}}`. For `session-ticket`/`resolve-profile` any other top-level key → error.
  * Reply: `{"ok": true, "protocol": 1, "id": <id>, "result": {...}}` / `{"ok": false, "protocol": 1, "id": <id>, "error": "<ExceptionType>: <text>"}` (`gateway/control_socket.py:398-445`).
* **Auth = kernel peer credentials.** `_posix_peer_subject` (`gateway/control_socket.py:479-492`): the gateway's home must be a
  real dir owned by the gateway uid and not unsafe-writable, and `SO_PEERCRED` uid **must equal the gateway's own uid** → subject `uid:<n>`.
  Otherwise `session-ticket` answers `PermissionError: authenticated runtime bootstrap unavailable` (`:448-449`).
* Public verbs: `identify` (read-only, no credential), `resolve-profile`, `session-ticket` with `purpose: "interactive"`
  (`gateway-internals.md:535-541`). Everything else (`subject`, `scope`, other purposes) is internal and may change.

**Frames (exact, from vectors):**

```jsonc
// → identify (no params). Reply result is the runtime descriptor (vectors "server.identify", tests/gateway/test_unified_gateway_native_live.py:121-125,175-180)
{"protocol":1,"id":1,"verb":"identify"}
// ← (shape; extra keys such as pid exist)
{"ok":true,"protocol":1,"id":1,"result":{
  "runtime_protocol":1,"state":"ready","instance_id":"<hex>","authority_epoch":3,
  "api_origin":"http://127.0.0.1:9119","supervisor":"none",
  "capabilities":["session-authority-v1","durable-admission-v1","event-replay-v1"],
  "code_sha":"<sha>","served_profiles":[{"home":"/opt/data","profile_id":"/opt/data"}]}}

// → resolve-profile (home = absolute canonical profile home; no ., .., //, trailing /)
{"protocol":1,"id":1,"verb":"resolve-profile","params":{"home":"/opt/data"}}
// ← vector "resolve: a ready standalone owner"
{"ok":true,"protocol":1,"id":1,"result":{
  "resolve_protocol":1,"state":"ready","reason_code":null,"detail":null,"attachable":true,
  "update_fenced":false,"control":"self","message":null,"install_code_sha":"<sha|null>",
  "endpoint":{"profile_id":"/opt/data","instance_id":"<hex>","authority_epoch":3,"runtime_protocol":1,
    "api_origin":"http://127.0.0.1:9119","supervisor":"none",
    "capabilities":["session-authority-v1","sessions-v1"],"control_home":null,"code_sha":"<sha>",
    "ws_url":"ws://127.0.0.1:9119/api/ws","ws_protocol":"hermes-gateway-v1",
    "ticket_protocol_prefix":"hermes-gateway-ticket."}}}

// → session-ticket (public form). Optional "restart_wait":"refuse" for machine pollers.
{"protocol":1,"id":1,"verb":"session-ticket","params":{"profile_id":"/opt/data","instance_id":"<hex>","purpose":"interactive"}}
// ← gateway/control_socket.py:475-477
{"ok":true,"protocol":1,"id":1,"result":{"ticket":"<43 chars>","expires_in_seconds":30,"instance_id":"<hex>","profile_id":"/opt/data","runtime_protocol":1}}
```

Error strings (contract, `gateway-internals.md:615-625`; vectors): `PermissionError: authenticated runtime bootstrap unavailable`,
`PermissionError: invalid bootstrap envelope`, `PermissionError: invalid bootstrap parameters`, `PermissionError: stale runtime instance`
(instance changed — re-identify), `PermissionError: bootstrap binding rejected` (unserved profile / bad purpose),
`PermissionError: bootstrap capacity exhausted`, older gateway: `unknown verb: 'resolve-profile'` + `supported_verbs`.

Client must check the reply echoes `profile_id`, `instance_id`, `runtime_protocol: 1` (`gateway-internals.md:605-610`).
A simpler path used by Hermes' own live test: `identify` → take `served_profiles[0].profile_id` + `instance_id` + `api_origin` →
`session-ticket` (`tests/gateway/test_unified_gateway_native_live.py:121-125`). That avoids needing the home path to resolve identically inside the sidecar.

### 1.3 `hermes gateway attach --json`

`hermes_cli/gateway_runtime_attach.py:92` (`attach_gateway`); docs `gateway-internals.md:641-710`, `reference/cli-commands.md:377-390`;
test `tests/hermes_cli/test_gateway_attach.py:61-84`. Flags `--start`, `--recover`, `--timeout S` (default 60).
Success (exit 0) prints one JSON line = `ensure`'s fields + attach fields:

```json
{"state":"ready","reason_code":null,"detail":null,
 "endpoint":{"profile_id":"/opt/data","instance_id":"…","authority_epoch":1,"runtime_protocol":1,"api_origin":"http://127.0.0.1:<port>",
             "supervisor":"none","capabilities":["…"],"control_home":null,"code_sha":"…"},
 "client_code_sha":"…","start_context":{"windows_service_session":false},
 "url":"ws://127.0.0.1:<port>/api/ws","protocol":"hermes-gateway-v1",
 "protocols":["hermes-gateway-v1","hermes-gateway-ticket.<ticket>"],"ticket":"<ticket>"}
```
Failure: no `url`/`ticket`, adds `message` (`"gateway absent: not ready"` etc.), exit code = `ensure` code (0 ready, 2 invalid,
3 incompatible, 4 auth/profile mismatch, 5 deadline/absent, 6 draining/update, 7 inaccessible/ticket_unavailable)
(`gateway-internals.md:508-516,703-709`; test `test_gateway_attach.py:87-93`).
There is also `hermes gateway tickets --probe|--serve --json` (long-lived stdin/stdout ticket channel; reply `{"id":7,"ok":true,"ticket":"…","expires_in":30}`)
— `apps/docs/content/en/developer-guide/gateway-ssh-clients.md:23-110`.

### 1.4 WS handshake with the ticket

* Ticket goes in `Sec-WebSocket-Protocol`: offer **exactly** `hermes-gateway-v1, hermes-gateway-ticket.<ticket>`.
  Parser: `hermes_cli/web_server_boundary.py:267-288` — base protocol must be present and exactly one `hermes-gateway-ticket.` entry, else `invalid`.
* Server selects `hermes-gateway-v1` on accept (`gateway/run_api.py:706-714`, `CANONICAL_GATEWAY_PROTOCOL` `gateway/session_contract.py:9`). Client should verify it.
* Gate (`gateway/run_api.py:614-672`):
  * `native_peer = ws.client.host in {'127.0.0.1','::1'}` (`:624`). **Native (control-socket) tickets are only redeemed from loopback.**
    A non-loopback peer's ticket is forwarded to the Webapp's own ticket issuer instead (that's how the official Android app works remotely, `tests/gateway/test_webapp_ws_originless_remote_ticket.py:1-75`).
  * Any `Origin` header → not a native dial (falls to Webapp gate) (`:625,640`). **Send no Origin.**
  * Host header must match bound host (`ws_host_origin_reason`, `hermes_cli/web_server_boundary.py:373-400`) — `Host: 127.0.0.1:<port>` is fine.
  * Bad/malformed ticket set → close **4403** (`:641`, test `:73-75`); gateway not ready / draining → close **1013** (`:582,654,664`);
    authority missing for the ticket's profile → 4403 (`:672`). No ticket at all → HTTP-level refusal (`InvalidStatus` in `tests/gateway/test_unified_gateway_native_live.py:308-310`).
  * Redeem order: `interactive`, then `worker-adoption` (`:645-649`).
* Also seen: server close **1011** on send deadline (30 s stalled socket) or fanout overflow (`tui_gateway/ws.py:94,361-364,397-399`).

### 1.5 Expiry

30 s from mint, single use, bound to instance (any gateway restart = new `instance_id`, all tickets revoked). Mint a fresh one for
**every** dial and reconnect (`gateway-internals.md:605-610,681-685`).

### 1.6 What a sidecar container needs (synthesis; deployment details UNCONFIRMED against a real cluster)

1. **Same UID as the gateway process** (image default `hermes` uid **10000**, overridable via `HERMES_UID`; `Dockerfile:180-183`), same kernel user namespace (no userns-remap differences) — `SO_PEERCRED` check.
2. **Access to `$HERMES_HOME/gateway.sock`** (image `HERMES_HOME=/opt/data`, `Dockerfile:480`) via the shared volume, and the socket must be the *direct* one (not the `/tmp` pointer fallback).
3. **Loopback reachability of the gateway's TCP listener**: share the network namespace (`network_mode: "service:hermes"` / `container:hermes`). The private listener binds `127.0.0.1` on an **ephemeral port** unless `gateway.api_port` is pinned in config.yaml (`gateway/run_runtime_listener.py:52-76`); read the port from `identify`/`resolve-profile` `api_origin` every time. Webapp is off by default (`hermes_cli/config_defaults.py:976`).
4. No `Origin` header; mint per dial.

Alternatives: run `hermes gateway attach --json` via `docker exec` (needs Docker socket — not recommended), or enable the Webapp and use its
authenticated `POST /api/webapp/socket-ticket?socket=gateway` → `{ticket, …}` (needs a Webapp browser credential/sign-in; remote peers allowed; `hermes_cli/web_routers/webapp.py:332-370`; auth details UNCONFIRMED).

---

## 2. Wire protocol (spike 2)

### 2.1 Envelope

* Text frames, one JSON-RPC 2.0 object per frame (`tui_gateway/ws.py:1-4`, `:1001-1023`). Server frames always carry `"jsonrpc":"2.0"`.
  Whether the server rejects a client frame lacking `"jsonrpc"` — UNCONFIRMED (no check seen in `handle_ws`/`AuthorityConnection.dispatch`); always send it.
* `id`: integers and strings both work (tests use strings like `'session.create'`: `tests/gateway/test_unified_gateway_native_live.py:107-112`; ints: `tests/hermes_cli/test_gateway_tickets_live.py:27`). Server→client request ids are strings `"srq-<12 hex>"` (`gateway/session_server_requests.py:247`).
* Notifications: `{"jsonrpc":"2.0","method":"event","params":{…}}` — single method name `event`; the event name is `params.type`.
* Heartbeat: client sends `{"jsonrpc":"2.0","id":N,"method":"gateway.ping"}` → `{"jsonrpc":"2.0","result":{"ok":true},"id":N}` answered on the read loop (`tui_gateway/ws.py:1021-1025`). Clients ping every 15 s; client heartbeat deadline 45 s (`tui_gateway/ws.py:28-30,90-94`). (`ping` method → `{"pong":true}` also exists, `tui_gateway/contracts/liveness.py:14-23`.)
* Parse error → `{"jsonrpc":"2.0","id":null,"error":{"code":-32700,"message":"parse error"}}` (`tui_gateway/ws.py:1018`). Handler crash → `-32603 "internal error"` (`tui_gateway/ws.py:613-617`).
* Authority error envelope (`gateway/session_controls.py:380-491`):
  * `{"code":4001,"message":"<reason>","data":{"reason":"<reason>", ["field"], ["detail"], ["revision"], ["execution_generation"], ["fields"]}}` — reasons include `invalid_params`, `permission_denied`, `not_found`, `profile_mismatch`, `admission_conflict`, `stale_generation`, `runtime_draining`, `session_busy`, `unknown_execution`, `steer_unavailable`, `admission_started`, `unsupported_control`, `runtime_retired`, … (`_refusal_data` `:33-51`).
  * Unknown/missing param keys on canonical methods → `{"code":4001,"message":"invalid_params","data":{"reason":"invalid_params","fields":["<key path>"]}}` (`:432-438`).
  * Unknown method → `{"code":-32601,"message":"unknown method: <m> — not available on this Hermes backend","data":{"reason":"unknown_method"}}` (`:467-472`, `tui_gateway/contracts/registry.py:71-74`).
  * Storage → `{"code":5001,"message":"storage_unavailable","data":{…}}` (`:491`).
  * Legacy handlers: `{"code":<int>,"message":"<text>"[, "data"]}` (`tui_gateway/server.py:756-758`); unknown legacy param key → `4000` with text `invalid params for <m>: <loc>: <msg> — the client and the Hermes backend are out of sync …` (`tui_gateway/contracts/registry.py:136-151`).
* Request routing on the native socket: authority first, then legacy fallback only if the authority says -32601 and the method is allowed (`tui_gateway/ws.py:463-487`, `tui_gateway/ws_legacy_fallback.py:53-62`).
* Concurrency: `session.interrupt`, `session.redirect`, `session.steer`, `prompt.cancel`, `prompt.replace_queued`, `prompt.steer_queued` run on a separate control lane; `session.context_breakdown`, `session.transcript`, `session.account_usage` (+ `session.active_list`, `config.get`, `model.options`, … on the authority) run beside the serial lane; everything else is serial in arrival order (`tui_gateway/ws.py:96-168`). **Replies can arrive out of request order** — correlate by id.

### 2.2 `gateway.ready` (first frame after accept)

`tui_gateway/ws.py:955-975`; contract `tui_gateway/contracts/events.py:55-85`.

```json
{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{
  "skin":{"name":"default","colors":{},"branding":{},"banner_logo":"","banner_hero":"","tool_prefix":"","help_header":"", "…":"open model"},
  "skin_etag":"<etag>","change_events":true,"heartbeat":true,
  "replay_epoch":"<process hex epoch>","resumed_handshake":true,
  "session_authority":true,"reply_surface":true}}}
```
(+ `skin_profile`, `profile_skins` only on host-scoped tickets.) Note: **no `session_id`/`seq`** on this frame. `replay_epoch` here is the legacy process epoch; canonical sessions have their own per-session epoch (§2.6).

### 2.3 Handshake: `client.hello` (preferred) or `client.capabilities`

Ink/Desktop logic: `apps/shared/src/json-rpc-channel.ts:778-835` — if `ready.payload.resumed_handshake === true` send `client.hello`; on error fall back to `client.capabilities {server_requests:true}` on the same socket.

`client.hello` (canonical; `tui_gateway/contracts/canonical_hello.py:30-88`; handler `gateway/session_hello.py`):
```jsonc
→ {"jsonrpc":"2.0","id":1,"method":"client.hello","params":{
     "capabilities":{"server_requests":true,"client":{"name":"hermes-android","version":"0.1.0","kind":"mobile"}},
     "watermarks":{"<session_id>":<last seq seen>},          // only sessions named here get replay
     "session_epochs":{"<session_id>":"<per-session replay_epoch>"}}}   // optional; also replay_epoch, session_profiles
← {"jsonrpc":"2.0","id":1,"result":{
     "capabilities_result":{"server_requests":["approval","clarify",…21 names…],"declines_not_shown":true,
        "canonical_clarify_batch":true,"client_activity":true,"client_activity_connection":true,
        "project_sessions_paging":true,"device_bridge":true,"device_bridge_profiles":true,"device_bridge_connections":true},
     "skin_etag":"<etag>",
     "per_session_replay":[{"session_id":"…","events":[…CanonicalReplayEvent…],"latest_seq":42,"last_sequence":42,
        "epoch":"<hex>","replay_epoch":"<hex>","truncated":false,"snapshot_required":false,"count":3,"open_requests":null,"error":null}],
     "open_requests":[{"id":"srq-…","method":"sudo","params":{"session_id":"…","command":"…"}}]}}
```
`client.name` must match `[a-z0-9][a-z0-9._-]{0,63}`; `kind` known values `desktop`, `webapp`, `tui`, `mobile` (`apps/shared/src/gateway-contract.generated.ts:2136`).

`client.capabilities` (legacy method, served via fallback; `tui_gateway/contracts/liveness.py:99-158`, handler `tui_gateway/methods_voice.py:436-446`, result `tui_gateway/connection_capabilities.py:52-61`):
```jsonc
→ {"jsonrpc":"2.0","id":2,"method":"client.capabilities","params":{"server_requests":true}}
   // params: server_requests (bool), desktop_local (bool), client {name,version?,kind?}, device (desktop-only)
← {"jsonrpc":"2.0","id":2,"result":{"server_requests":["approval","clarify","device.authorize","device.cancel","device.exec","device.release",
     "display.install.sudo","plugin.request","preview.act","preview.read","secret","setup_beat","sudo","terminal.read","theme.apply",
     "theme.pick","tour","vault.code","vault.save_login","vault.unlock_prompt","window.read"],
   "declines_not_shown":true,"canonical_clarify_batch":true,"client_activity":true,"client_activity_connection":true,
   "project_sessions_paging":true,"device_bridge":true,"device_bridge_profiles":true,"device_bridge_connections":true}}
```
Semantics: legacy sidecar fails every server→client request fast for a WS client that never declared `server_requests:true` (`tui_gateway/server_requests.py:32-36,151-183`). The authority's own request path (`gateway/session_server_requests.py:242-251`) sends to all subscribed transports **without** checking that flag (observed; treat as UNCONFIRMED and always declare it). Unknown server request methods must be answered with a `-32601` error so the agent doesn't wait (`programmatic-integration.md:152`).

`gateway.capabilities` (legacy) → `{"per_session_exclusive_submit":bool,"resumed_handshake":bool}` (`tui_gateway/contracts/liveness.py:26-37`).

### 2.4 `runtime.describe` (call before `session.create`)

`gateway/session_controls.py:671-687`, contract `tui_gateway/contracts/canonical.py:436-456`.
```json
→ {"jsonrpc":"2.0","id":3,"method":"runtime.describe","params":{}}
← {"jsonrpc":"2.0","id":3,"result":{"instance_id":"<hex>","profile_id":"/opt/data","authority_epoch":3,
   "capabilities":["durable-admission-v1","event-replay-v1","local-cli-create-v1","acp-editor-policy-v1","acp-session-mcp-v1",
     "clarify-batch-v1","plugin-rpc-v1","session-client-v1","session-transcript-v1","session-list-picker-v1",
     "session-list-cursor-v1","client-identity-v1","client-activity-v1","slash-exec-attachments-v1"],
   "session_create":{"sources":["acp","cli","gui","oneshot","tool","tui"],
     "parameters":["accept_hooks","api_key","base_url","checkpoints","client","client_env","cwd","cwd_explicit","editor",
       "follow_profile_config","ignore_rules","ignore_user_config","max_turns","model","pass_session_id","project_id","provider",
       "reasoning","request_id","row_cwd","run_budget","safe_mode","service_tier","skills","source","title","toolsets","verbose","yolo"]},
   "skin":{…}}}
```
(`sources`/`parameters` derived from `gateway/session_policy.py:15-20,115`.) Side effect: marks the connection `canonical_attachments` (`:673-675`).

### 2.5 Session methods (canonical wire, `tui_gateway/contracts/canonical_sessions.py`)

**`session.create`** — params `CanonicalCreateParams` (`:22-60`): `profile?`, `request_id?` (idempotency key; TS client always sets a UUID), `source` (`cli`|`tui`|`gui`|`acp`|`tool`|`oneshot`, default `cli`), `cwd?`, `row_cwd?`, `project_id?`, `model?`, `provider?`, `base_url?`, `api_key?`, `toolsets?`, `reasoning?`, `max_turns?`, `ignore_rules`, `yolo`, `safe_mode`, `ignore_user_config`, `skills?`, `checkpoints`, `accept_hooks`, `pass_session_id`, `editor?`, `title?`, `hidden`, `follow_profile_config?`, `service_tier?`, `cwd_explicit?`, `run_budget?`, `verbose`, `client_env?`, `client?{name,version?,kind?}`.
Only send keys listed in `runtime.describe.session_create.parameters` (`apps/shared/src/gateway-canonical.ts:34-61`). Source `tui`/`gui` matters for reasoning default (§3). A bad model/provider pair → `-32602` with `data.model/provider/suggestions` (`programmatic-integration.md:117`).

Result `CanonicalSnapshot` (`:157-184`), same for `session.resume`:
```jsonc
{"session_id":"…","stored_session_id":"…",
 "messages":[{"role":"user","content":"…","row_id":12,"timestamp":1765…,"text":null, "…":"TranscriptMessage, open"}],
 "messages_omitted":null,"display_messages":null,          // display_messages only when display_projection:true
 "message_count":2,"running":false,"authority_epoch":3,
 "replay_epoch":"<per-session hex>","last_sequence":17,     // ← the event cursor to resume from
 "subscription_id":"…","revision":4,"execution_generation":7,
 "pending":[{"admission_id":"…","ref":{"profile_id":"/opt/data","session_id":"…"},"sequence":3,"status":"queued","outcome":null,
            "authority_epoch":3,"execution_generation":null,"input_id":"…","text":"…","controls":["steer","replace"],"steering":null,"client":null,"automation":null,"display_kind":null}],
 "queue_held":null,
 "prompts":[{"kind":"approval","prompt_id":"…","execution_generation":7,"choices":["once","deny","session","always"],
             "command":"rm -rf build","description":"…","edit":null,"question":null,"multi_select":null,"timeout_s":300}],
 "info":{"desktop_protocol":"hermes-gateway-v1","source":"tui","model":"…","title":"…", "…":"CanonicalSnapshotInfo :124-154"},
 "pending_connection":null,"todo_state":null,
 "open_requests":[{"id":"srq-…","method":"sudo","params":{…}}]}
```
create/resume **subscribe** this connection to the session's event stream (multiple viewers allowed; `programmatic-integration.md:113`). Stop viewing with `session.detach {session_id, subscription_id, end_reason?, reset_to_session_id?}` → `{session_id, subscription_id, detached}` (`tui_gateway/contracts/canonical.py:415-432`).

**`session.resume`** params (`:63-79`): `profile?`, `session_id` (default `""`), `title?`, `latest?` (`cli`|`tui`), `workspace?`, `source?`, `editor?`, `api_key?`, `defer_history`, `omit_messages`, `cols?`, `display_projection` (TS client sets `true` when rendering; `gateway-canonical.ts:68-77`).

**`session.list`** (`:187-234`): params `profile?`, `scope` (`live`|`stored`, default `live`), `limit` (1..200, default 200; `gateway/session_controls.py:699-701`), `title?`, `include_hidden`, `workspace?`, `picker` (bool), `query?` (stored only, 1-200 chars), `cursor?` (stored only; opaque, valid only with same `workspace`/`query`/`include_hidden`).
Result `{"sessions":[{"session_id","id","title","source","started_at","message_count","running","model?","resolved_id?","root_title?",
  picker-only: "preview","last_reply","cwd","git_branch","workspace","last_active_at","pinned"}],"scope":"stored","next_cursor":"<opaque>|null"}` (`next_cursor` absent for live scope).

**`session.history`** (served by authority, `gateway/session_tui_ops.py` handlers; legacy contract) params `{session_id, profile?}` → `{"count":N,"messages":[TranscriptMessage…],"fork_after_row_id":null}`.

**`session.transcript`** (`tui_gateway/contracts/canonical_stored_reads.py:103-169`): params `session_id`, `subagent_id?`, `cursor?`, `limit` (1-500, default 100), `order` (`oldest`|`latest`), `inline_images` → `{"session_id","rows":[{…TranscriptMessage,"row_kind":"message"|"compaction","compacted_messages?","truncated?"}],"next_cursor":"<opaque>|null","reset":bool, "subagent_id?","available?","running?","child_session_id?"}`. Does not subscribe.

**`session.events.since`** (`:360-386`; handler `gateway/session_controls.py:941-958`): params `session_id`, `last_sequence` (int ≥ 0; alias `last_seen`), `replay_epoch?` (the **per-session** epoch string). Result:
```json
{"events":[{"authority_epoch":3,"execution_generation":7,"admission_id":"…","type":"message.delta","session_id":"…",
            "payload":{"text":"Hel","turn_id":"…","segment":0,"offset":0},"replay_epoch":"<hex>","seq":18}],
 "latest_seq":20,"last_sequence":20,"epoch":"<hex>","replay_epoch":"<hex>",
 "truncated":false,"snapshot_required":false,"count":3,"open_requests":[]}
```
If `replay_epoch` ≠ current, or cursor > latest, or ring truncated → `events: []`, `truncated: true`, `snapshot_required: true` → client must `session.resume` (`gateway/session_events.py:214-225`).

**`session.interrupt`** (`:320-327,82-89`): `{session_id, execution_generation, hold_queue?}` → `CanonicalSessionHandle {"ref":{profile_id,session_id},"instance_id","authority_epoch","revision","execution_generation","execution_state":"idle|running|waiting|unknown|terminal"}`. Stale generation → 4001 `stale_generation`.

**`session.steer`** / `session.redirect` (`:330-352`): `{session_id, execution_generation, text, voice_aside?, attachments?[{path,mime}] (steer only)}` → `{"status":"queued|redirected|rejected","text","execution_generation","authority_epoch","delivered?":false}` or `{"voice_stopped":true}`. Don't auto-retry `rejected` unless `delivered:false` (`gateway-internals.md:199-209`).

**`session.active_list`** (authority `gateway/session_active_list.py`; contract `tui_gateway/contracts/sessions.py:267-292`): `{profile?, current_session_id?}` → `{"sessions":[{"current","id","last_active","message_count","model","preview","session_key","source?","started_at","status":"idle|starting|waiting|working|streaming|resuming","title"}]}`. Authority only returns its own statuses: `waiting` (a question open), `working`, `starting`, `idle` (`session_active_list.py:17-28`).

**`session.context_breakdown`** (authority `session_tui_ops.py`): `{session_id, profile?}` → `{"categories":[{"color","id","label","tokens"}],"context_max","context_percent","context_used","estimated_total","context_estimated","context_source","model","context_files":[{label,path,chars,est_tokens,loaded,status}],"prompt_cache":{…}|null}` (OpenRPC `methods` entry).

**`session.account_usage`** (`tui_gateway/contracts/canonical.py:302-344`): `{session_id}` → `{"lines":[str],"nous_lines":[str],"nous_route":bool,"nous_usage":{available,status,plan_name?,renews_at?,…,plan_bar?,topup_bar?}|null}`.
Related: `session.stats {session_id}` → token/latency counters (`canonical.py:262-299`), `session.info {session_id}` → `CanonicalSessionInfo` (`:184-259`).

### 2.6 PROMPT SUBMISSION: `prompt.submit`

Params `CanonicalSubmitParams` (`tui_gateway/contracts/canonical_sessions.py:257-288`): required `session_id`, `text`; optional `submission_id`|`input_id` (client correlation; TS client sends `input_id`, `gateway-canonical.ts:63-66`), `queued`, `interrupt_admission_id`, `attachments[{path,mime}]`, `finite`, `unattended`, `hermes_launched`, `surface`, `voice_context`, `interrupted`, `voice_turn`, `voice_aside`, `display_kind`(`hidden`), `title_preview`, `turn_author`, `api_text`, `model_override{model,provider?,reasoning?}`, `clarify_batch`, `profile?`. (Rewind params `truncate_before_*`/`confirm_*` documented in `programmatic-integration.md:119-137`.)

```json
→ {"jsonrpc":"2.0","id":10,"method":"prompt.submit","params":{"session_id":"…","text":"hello","input_id":"c1"}}
← {"jsonrpc":"2.0","id":10,"result":{"admission_id":"…","ref":{"profile_id":"/opt/data","session_id":"…"},"sequence":5,
   "status":"queued","outcome":null,"authority_epoch":3,"execution_generation":null}}
```
(`AdmissionStatus`, `tui_gateway/contracts/canonical.py:34-43`; status enum `queued|started|unknown|terminal`; first status is `queued` per `tests/gateway/test_unified_gateway_native_live.py:318-319`.) Alternative result `{"voice_stopped":true}`. Busy session: ordinary submit is steered/redirected/queued per `config.get {session_id,key:"busy"}` (`interrupt|steer|queue`); rewinds refuse `4009` (`programmatic-integration.md:133`). Track status with `prompt.receipt {session_id, admission_id, include_result?}`; cancel queued with `prompt.cancel {session_id, admission_id}`.

### 2.7 Event frames: tagging, sequence, cursor

Published by `SessionEvents.publish` (`gateway/session_events.py:162-206`) and stamped by `tui_gateway/event_replay.py:69-92`:
```json
{"jsonrpc":"2.0","method":"event","params":{
  "authority_epoch":3,"execution_generation":7,"admission_id":"…",   // execution stamp; present while a turn is claimed (gateway/session_authority.py:1630-1633), {} otherwise
  "type":"message.delta","session_id":"<public session id>",
  "payload":{…},"replay_epoch":"<per-session hex>","seq":18}}
```
* `seq`: per-session monotonic int assigned server-side (key order on the wire: stamp fields, `type`, `session_id`, `payload`, `replay_epoch`, then `seq` last — `event_replay.py:89-91`).
* Cursor = (`replay_epoch`, `seq`). Ring: 512 events and 4 MiB per session, 64 MiB / 64 sessions process-wide (`event_replay.py:30-36`). Epoch changes when the ring is evicted/released (`session_events.py:117-125,177-181`).
* Per-token types `message.delta`, `reasoning.delta`, `thinking.delta` are coalesced (~33 ms) and don't advance the durable watermark (`event_replay.py:40`, `ws.py:175-181`).
* Fanout overflow for a slow peer: server sends `{"type":"session.replay_gap","session_id":"…","payload":{"replay_epoch":"…","latest_seq":N}}` (no seq) and drops that subscription → re-resume (`session_events.py:182-189`).
* Session-less broadcasts (`skin.changed`, `sessions.changed`, …) have no `session_id`/`seq`.

### 2.8 Full server→client notification list (82, `x-notifications`) + canonical-only events

From OpenRPC `x-notifications`: `agent.print, agent.terminal.output, approval.cancelled, background.complete, billing.step_up.verification, bot_relay.outbox.pending, browser.progress, btw.complete, connection.request, connection.update, cron.changed, display.install.done, display.install.log, display.lease, display.status, error, free_tier.challenge, gateway.ready, groups.changed, message.complete, message.delta, message.interim, message.reaction, message.start, moa.aggregating, moa.phase, moa.progress, moa.reference, model_catalog.changed, notice, notification.clear, notification.show, onboarding.ended, pairing.changed, pane.reveal, pet.changed, pet.generate.progress, pet.hatch.progress, platforms.changed, plugin.card, preview.close, preview.open, preview.restart.complete, preview.restart.progress, projects.changed, prompt.suggestion, reaction, reasoning.available, reasoning.delta, request.cancel, review.summary, session.control.update, session.info, session.reclaimed, session.resume_progress, session.title, session.usage, sessions.changed, setup.ready, skills.changed, skin.changed, status.update, subagent.complete, subagent.progress, subagent.spawn_requested, subagent.start, subagent.thinking, subagent.tool, terminal.close, thinking.delta, tip.show, todo.updated, tool.complete, tool.generating, tool.output_risk, tool.progress, tool.start, voice.interrupted, voice.partial, voice.status, voice.transcript, wake.detected`.

**Not in the generated contract but emitted by the session authority** (`apps/shared/src/gateway-events.ts:32-50`): `approval.request`, `approval.settled`, `clarify.request`, `clarify.settled`, `session.replay_gap`; plugin events `plugin.<plugin_id>.<event>` (`programmatic-integration.md:107`).

Key payloads (contract `tui_gateway/contracts/events.py`; authority emitters noted):

| type | payload | cite |
|---|---|---|
| `message.start` | `{turn_id}` (+ `display_kind, display_text, notification_category, text` for automation turns) | events.py:159-175; session_authority.py:1637-1640; session_automation.py:422-434 |
| `message.delta` | `{text: str\|null, turn_id, segment, offset}` (+`rendered?`,`verbose?`); `null` text = segment boundary; `offset` in UTF-16 code units | events.py:178-202; stream_segments.py:1-75 |
| `message.interim` | `{text, already_streamed, turn_id, segment}` (seals a segment) | events.py:208-219 |
| `message.complete` | authority: `{text, content, admission_id, outcome:"completed"\|"cancelled"\|…, status:"complete"\|"interrupted"\|"error", error_surface?, response_previewed?, response_transformed?, response_reused?, warning?, unsaved?, billing?, failure_reason?, reasoning?, usage?, persisted_turn?{row_ids,complete,user_row_id?,final_assistant_row_id?,user_row_ids?,submission_id}}` | gateway/session_settlement_recovery.py:68-125,128-142; contract events.py:310-339 |
| `tool.generating` | `{name}` | local_viewer_events.py:38; events.py:488-494 |
| `tool.start` | `{tool_id, name, context, tool_call_id, tool_name, args, labels?}` (authority adds `tool_call_id`/`tool_name`, not in contract) | gateway/run_turn_progress.py:97-108; events.py:451-465 |
| `tool.complete` | start fields + `is_error`, `result` (bounded), `result_text?` (verbose), `duration_s?`, `summary?`, `inline_diff?`, `todos?`, `revision?`, `image_path?` | run_turn_progress.py:111-122,1097-1104; events.py:468-485 |
| `tool.progress` | `{tool_id,name,progress,total?,percent?,message?}` | events.py:510-522 |
| `todo.updated` | `{todos:[…], revision}` | events.py:525-532 |
| `status.update` | `{kind, text}` — kinds: status, lifecycle, compacting, goal, loop, heartbeat, process… | events.py:342-349 |
| `error` | `{message, code?, error_surface?}` (session-level, outside a turn) | events.py:136-144 |
| `notice` | `{message}` | events.py:147-153 |
| `session.usage` | usage counters (all optional) | events.py:352-389 |
| `session.title` | `{session_id, title}` | events.py:392-399 |
| `session.info` | `SessionLiveInfo` (open model; authority adds `pending` → TS maps to `pending_submissions`) | events.py:582-585; common.py:75; gateway-canonical.ts:133-137 |
| `agent.print` | `{text}` | events.py:437-445 |
| `reaction` | `{kind}` | events.py:402-408 |
| `subagent.*` | `SubagentEventPayload` (goal, task_count, task_index, subagent_id?, …) | events.py:705-743 |
| `request.cancel` | `{id, method, reason:"timeout"\|"interrupted"\|"shutdown"\|"resolved"\|"session_closed"}` | server_requests.py:522-537; session_server_requests.py:291-305 |
| `approval.request` | `{kind:"approval", prompt_id, execution_generation, command, description, choices:[…], edit?, timeout_s?}` | session_pending_controls.py:19-39 |
| `clarify.request` | `{kind:"clarify", prompt_id, execution_generation, question, choices:[…], multi_select, timeout_s?}` | session_pending_controls.py:41-52 |
| `approval.settled` / `clarify.settled` | `{prompt_id, execution_generation}` | session_pending_controls.py:63-74,94-95 |

Example turn (frames as seen by a subscriber; seq/epoch illustrative):
```jsonc
{"jsonrpc":"2.0","method":"event","params":{"authority_epoch":3,"execution_generation":7,"admission_id":"a1","type":"message.start","session_id":"s1","payload":{"turn_id":"t1"},"replay_epoch":"e1","seq":10}}
{"jsonrpc":"2.0","method":"event","params":{"authority_epoch":3,"execution_generation":7,"admission_id":"a1","type":"reasoning.delta","session_id":"s1","payload":{"text":"Thinking about…"},"replay_epoch":"e1","seq":11}}
{"jsonrpc":"2.0","method":"event","params":{"authority_epoch":3,"execution_generation":7,"admission_id":"a1","type":"tool.generating","session_id":"s1","payload":{"name":"terminal"},"replay_epoch":"e1","seq":12}}
{"jsonrpc":"2.0","method":"event","params":{"authority_epoch":3,"execution_generation":7,"admission_id":"a1","type":"tool.start","session_id":"s1","payload":{"tool_id":"call_1","name":"terminal","context":"ls","tool_call_id":"call_1","tool_name":"terminal","args":{"command":"ls"}},"replay_epoch":"e1","seq":13}}
{"jsonrpc":"2.0","method":"event","params":{"authority_epoch":3,"execution_generation":7,"admission_id":"a1","type":"tool.complete","session_id":"s1","payload":{"tool_id":"call_1","name":"terminal","context":"ls","tool_call_id":"call_1","tool_name":"terminal","args":{"command":"ls"},"is_error":false,"result":"…"},"replay_epoch":"e1","seq":14}}
{"jsonrpc":"2.0","method":"event","params":{"authority_epoch":3,"execution_generation":7,"admission_id":"a1","type":"message.delta","session_id":"s1","payload":{"text":"Hello","turn_id":"t1","segment":0,"offset":0},"replay_epoch":"e1","seq":15}}
{"jsonrpc":"2.0","method":"event","params":{"authority_epoch":3,"execution_generation":7,"admission_id":"a1","type":"message.complete","session_id":"s1","payload":{"text":"Hello","content":"Hello","admission_id":"a1","outcome":"completed","status":"complete"},"replay_epoch":"e1","seq":16}}
```
Exact interleaving/presence of `session.info`/`status.update` frames around a turn — UNCONFIRMED (not traced end-to-end). Whether the execution stamp is still present on the `message.complete` frame (vs cleared before settlement) — UNCONFIRMED (`session_authority.py:1791` clears it; order vs `_publish_completion` not traced).

### 2.9 Canonical methods (62, `x-canonical-methods`)

`a2a.forward, approval.respond, bot_relay.cancel, bot_relay.deliver, bot_relay.settle, clarify.lock, clarify.respond, client.hello, command.observe, config.get, config.set, cron.cancel, cron.recover, cron.status, cron.submit, groups.approve, groups.attachment.download, groups.attachment.upload, groups.create, groups.discard, groups.list_all, groups.peer.invite, groups.peer.register, groups.peer.revoke, groups.retry, image.attach_bytes, inbox.list, inbox.read, kanban.run, profiles.list, prompt.cancel, prompt.history.add, prompt.history.list, prompt.receipt, prompt.replace_queued, prompt.resolve_unknown, prompt.resume_queue, prompt.steer_queued, prompt.submit, rollback.session_diff, runtime.describe, session.account_usage, session.automation, session.create, session.detach, session.events.since, session.export, session.info, session.interrupt, session.list, session.mutate, session.prune, session.redirect, session.resume, session.stats, session.steer, session.transcript, session.worktrees, shell.exec, worker.adopt, worker.persist, worker.register`.
The authority additionally serves legacy-wire methods (`session.history`, `session.context_breakdown`, `session.active_list`, `commands.catalog`, `slash.exec`, `model.options`, …) — full generated list in `apps/docs/content/en/developer-guide/programmatic-integration.md:92-105`; handler table `gateway/session_controls.py:297-378`.

---

## 3. Reasoning (spike 3)

* **Yes, streamed.** Event `reasoning.delta` `{text}` (contract `StreamDeltaPayload {text, rendered?, verbose?}`, `tui_gateway/contracts/events.py:178-205`), emitted by the authority via the agent's `reasoning_callback` (`gateway/local_viewer_events.py:50-54`). Also `reasoning.available` `{text}` = a completed block from non-streaming providers (`local_viewer_events.py:142-148`), and `message.complete.payload.reasoning` = last reasoning text (`gateway/session_settlement_recovery.py:103-104`). `thinking.delta` `{text}` is the **kawaii spinner text** (`""` clears it), not model reasoning (`local_viewer_events.py:44`). Subagent reasoning: `subagent.thinking`.
* Control:
  * Per-session flag `show_reasoning`; set via `config.set {"session_id":"…","key":"show_reasoning","value":"on"|"off"|"1"|"0"|"true"|"false"}` → `{"key":"show_reasoning","value":"1"|"0","scope":"session"}`; read via `config.get` (`gateway/session_busy_controls.py:60-61,111-129,155`). Equivalent to `/reasoning show|hide`.
  * Unset flag → default is `display.show_reasoning` (default **true**) **only when the session was created with `source` `tui` or `gui`**; any other source (e.g. `cli`, the canonical default) → **off** (`local_viewer_events.py:58-85`).
  * The reasoning sink (which makes the agent *request* reasoning from the provider) is installed only if shown or source is `tui`/`gui` (`:50-54`). Whether the provider returns reasoning depends on model + `reasoning` effort (`session.create.reasoning`, config) — UNCONFIRMED per provider.
  * Only for **local-viewer turns** (`Platform.LOCAL` route, i.e. turns submitted over the gateway socket — `gateway/run_turn_progress.py:1261-1267`). Turns that came in from a messaging platform (e.g. Matrix) do not emit these local-viewer events (tool.generating, reasoning, agent.print, sudo/secret prompts) — inferred from `local_viewer_events.py:1-11`; viewing a Matrix session's turns over WS is otherwise UNCONFIRMED.
* **Bridge recommendation:** create sessions with `source: "gui"` (Desktop policy) or `tui`, or explicitly `config.set show_reasoning on` after create/resume.

---

## 4. Server→client questions (spike 7)

### 4.1 Approval (authority: event + method, NOT a JSON-RPC request)

Registration `gateway/session_pending_controls.py:19-39`; called from `gateway/run_turn_runner.py:883-892`; respond `:76-112`.
```jsonc
// event (stamped, in replay ring, also in session.resume "prompts")
{"jsonrpc":"2.0","method":"event","params":{"authority_epoch":3,"execution_generation":7,"admission_id":"a1","type":"approval.request","session_id":"s1",
  "payload":{"kind":"approval","prompt_id":"<request_id>","execution_generation":7,"command":"rm -rf build","description":"recursive delete",
             "choices":["once","deny","session","always"],"timeout_s":300},"replay_epoch":"e1","seq":20}}
// answer
→ {"jsonrpc":"2.0","id":30,"method":"approval.respond","params":{"session_id":"s1","execution_generation":7,"prompt_id":"<request_id>","choice":"once"}}
← {"jsonrpc":"2.0","id":30,"result":{"status":"resolved","prompt_id":"<request_id>"}}      // or "already_resolved"
// every subscriber then gets
{"jsonrpc":"2.0","method":"event","params":{…,"type":"approval.settled","session_id":"s1","payload":{"prompt_id":"<request_id>","execution_generation":7},…}}
```
* `choices`: always `once`,`deny`; `+session` if `allow_session` and not smart-denied; `+always` if `allow_permanent` and not smart-denied; with `edit` present → only `once`,`deny` (`:23-35`). A `choice` not in `choices` → 4001 `invalid_params` (`:106-107`). Capability `session:approve` (`gateway/session_authority.py:1491-1494`). Contract `CanonicalApprovalParams` (`canonical_sessions.py:355-357`), result `PromptResponseResult` (`canonical.py:481-483`).
* Command/description are redacted server-side (`_redact_approval_command`).
* Approval mode default `approvals.mode: "smart"` (guardian LLM may decide without asking) — `hermes_cli/config_defaults.py:1615`.

### 4.2 Clarify (authority: event + method; batch variant is a server request)

```jsonc
{"jsonrpc":"2.0","method":"event","params":{…,"type":"clarify.request","session_id":"s1",
  "payload":{"kind":"clarify","prompt_id":"<clarify_id>","execution_generation":7,"question":"Which branch?","choices":["main","dev"],"multi_select":false,"timeout_s":90},…}}
→ {"jsonrpc":"2.0","id":31,"method":"clarify.respond","params":{"session_id":"s1","execution_generation":7,"prompt_id":"<clarify_id>","answer":"main"}}
← {"jsonrpc":"2.0","id":31,"result":{"status":"resolved","prompt_id":"<clarify_id>"}}
```
* `answer` is a free-text string (choice label or custom text); **empty string = skip** (`canonical.py:474-487`; `session_pending_controls.py:97-105`). Multi-select answer encoding — UNCONFIRMED.
* Settled → `clarify.settled {prompt_id, execution_generation}`. First response wins; detach doesn't cancel (`gateway-internals.md:220-238`).
* **Batch clarify** (only if `prompt.submit` sent `clarify_batch: true`): a JSON-RPC server request
  `{"jsonrpc":"2.0","id":"srq-…","method":"clarify","params":{"session_id":"s1","questions":[{"qid":"q1","question":"…","choices":["a","b"],"multi_select":false}],"answers":null,"owner":null}}` →
  respond `{"jsonrpc":"2.0","id":"srq-…","result":{"answers":{"q1":"a"}}}` (or `{}` to cancel); per-question `clarify.lock` (`tui_gateway/contracts/server_requests.py:36-66`; `gateway/session_clarify_batch.py:29`). Bridge can simply not opt in.

### 4.3 Sudo & secret (true server→client JSON-RPC requests)

Only for local-viewer turns (`gateway/session_sudo_prompt.py:31-56`, `gateway/session_secret_prompt.py:83-108`).
```jsonc
← {"jsonrpc":"2.0","id":"srq-1a2b3c4d5e6f","method":"sudo","params":{"session_id":"s1","command":"apt install foo"}}
→ {"jsonrpc":"2.0","id":"srq-1a2b3c4d5e6f","result":{"value":"<password>"}}            // "" = skip

← {"jsonrpc":"2.0","id":"srq-…","method":"secret","params":{"session_id":"s1","env_var":"OPENWEATHER_API_KEY","prompt":"…","metadata":{…}}}
→ {"jsonrpc":"2.0","id":"srq-…","result":{"value":"<secret>"}}                         // saved to profile .env, never shown to model
```
Contracts `SudoRequestParams {session_id, command}`, `SecretRequestParams {session_id, env_var, prompt, metadata?}`, `ValueResult {value}` (`tui_gateway/contracts/server_requests.py:20-30,248-265`). A response frame gets **no reply** (`gateway/session_controls.py:382-387`). Decline = JSON-RPC error with code `-32601` or `4404` (`session_server_requests.py:22-26,104-106`):
`{"jsonrpc":"2.0","id":"srq-…","error":{"code":-32601,"message":"not supported"}}`. Answer only accepted from a connection subscribed to that session with `session:respond` (`:72-88`).

Other server requests the bridge should decline with `-32601`: `approval` (legacy path only), `device.*`, `display.install.sudo`, `plugin.request`, `preview.*`, `setup_beat`, `terminal.read`, `theme.*`, `tour`, `vault.*`, `window.read`.

### 4.4 No client / nobody answers

| Kind | Timeout (default) | Outcome on timeout | If no viewer attached when asked | Re-delivered on later attach? |
|---|---|---|---|---|
| approval | `approvals.timeout` = **300 s** (`approval/context.py:430-448`; `config_defaults.py:1616`) | **deny / fail closed** ("BLOCKED: Command timed out without user response", `approval/gate.py:1011,1207`) | Still registered & published to ring; waits full timeout (LocalSessionAdapter "sends" OK, `gateway/session_local.py:97-100`) | **Yes**: `session.resume.prompts[]`, `session.events.since` replay of `approval.request`; dropped prompts emit `approval.settled` on next snapshot (`session_pending_controls.py:63-74`) |
| clarify (event form) | `clarify.timeout` or `agent.clarify_timeout` = **90 s**; ≤0 = unlimited (`approval/clarify_gateway.py:281-301`) | treated as timeout/no answer (tool result) | same as approval | **Yes** (same as approval) |
| sudo / secret / batch clarify (`srq-`) | **120 s** (`gateway/session_server_requests.py:29`; `session_sudo_prompt.py:19`; `session_secret_prompt.py:75`) | `""`/None → sudo fails, secret "skipped"; `request.cancel {reason:"timeout"}` | **Not sent at all; returns immediately** (`_ask` returns None if no fanout transports, `session_server_requests.py:242-244`) | **Yes** while still open: `open_requests` in `session.resume`, `session.events.since`, `client.hello` (`:196-206`). Disconnect of the only viewer does not cancel a replayable request (`:94-101`). |

`timeout_s` in prompt payloads appears only for local-viewer turns (`gateway/local_viewer_events.py:248-263`).
Turn interrupt → `request.cancel {reason:"interrupted"}`; all recipients declined/disconnected (non-replayable) → `interrupted` (`session_server_requests.py:270-293`).

### 4.5 Answered by another client

* Approval/clarify: `approval.settled` / `clarify.settled` `{prompt_id, execution_generation}` event to all subscribers; late `*.respond` gets `{"status":"already_resolved"}` (`session_pending_controls.py:76-112`).
* `srq-` requests: on settlement every renderer gets `request.cancel {"id":"srq-…","method":"sudo","reason":"resolved"}` (`session_server_requests.py:296-306`); a late response frame is ignored (no reply).
* Legacy broadcast `approval.cancelled {session_id, stored_session_id, reason, cancelled_count, request_ids}` exists (`events.py:617-635`); whether the authority emits it — UNCONFIRMED (legacy `session_lifecycle`).

---

## 5. Methods refused on the shared gateway

Rule (`tui_gateway/ws_legacy_fallback.py:26-62`, wired at `tui_gateway/ws.py:478-487`): the authority answers; if it says `-32601`, the legacy handler is used **only** if the ticket has the full interactive grant AND the method is not process-global (`process.stop, delegation.pause, reload.mcp, reload.env, agents.list`) AND not a `session.*`/`prompt.*`/`message.*` verb (except `session.most_recent, session.active_list, session.events.stats, session.foreign.list, session.foreign.preview, session.foreign.import`).

Generated "Refused (`-32601`)" list (`programmatic-integration.md:99`): `agents.list, session.activate, session.archive, session.branch, session.branch_stored, session.branch_whole, session.close, session.compress, session.cwd.set, session.delete, session.set_hidden, session.status, session.title, session.undo, session.usage, session.workspace.move` — use `session.resume`/`session.detach`/`session.mutate` (rename/archive/branch…) instead (`programmatic-integration.md:109`; `gateway-internals.md:241-262`).

Refusal frame (`gateway/session_controls.py:467-472`):
```json
{"jsonrpc":"2.0","id":7,"error":{"code":-32601,"message":"unknown method: session.delete — not available on this Hermes backend","data":{"reason":"unknown_method"}}}
```
Other refusals while draining: `4001` with `data.reason: "runtime_draining"`; `config.set key:"model"` → `4001 use_session_mutation_model` (`session_busy_controls.py:52-56`); profile not served on legacy fallback → `4064 "profile unavailable"` `data.reason: profile_unavailable` (`ws_legacy_fallback.py:79-83`).

---

## 6. Version / capability checks for fail-loud startup

1. **Control socket**: `identify` → require `runtime_protocol == 1`, `state == "ready"` (or draining/restart_wait), `capabilities` ⊇ `{"session-authority-v1"}` (Hermes' own client checks exactly these: `hermes_cli/gateway_runtime.py:157-158,182-185`; gateway publishes `session-authority-v1, durable-admission-v1, event-replay-v1` at ready, `gateway/run_runtime.py:711-716`), `authority_epoch` int > 0, `api_origin` loopback http URL with port (`gateway_runtime.py:186-199`). Control protocol itself is `protocol: 1` (`gateway/control_socket.py:34`); `resolve_protocol: 1`.
2. **Ticket reply**: `runtime_protocol == 1`, echoed `profile_id`/`instance_id`.
3. **WS**: server-selected subprotocol must be `hermes-gateway-v1`; first frame must be `event`/`gateway.ready`; check `session_authority: true` and `resumed_handshake: true`.
4. **`runtime.describe`**: require the capability strings the bridge uses (e.g. `durable-admission-v1`, `event-replay-v1`, `session-transcript-v1`, `session-list-picker-v1`, `session-list-cursor-v1`, `client-identity-v1`), and that `session_create.sources` contains the chosen source and `parameters` contains every key sent.
5. **`client.hello`/`client.capabilities`**: confirm `server_requests` contains `sudo`, `secret`, `clarify`.
6. Optional: compare `identify.code_sha` to a pinned known-good SHA (warn only); `install_code_sha ≠ endpoint.code_sha` means the gateway outlived an update (`gateway-internals.md:572`).
7. Contract drift: any unknown param key is refused (`4001 invalid_params` with `fields`, or legacy `4000` "…out of sync (different versions)…"), so schema-test the bridge against the vendored OpenRPC file.

---

## 7. Open items / UNCONFIRMED

* Whether a client frame without `"jsonrpc":"2.0"` is accepted.
* Exact ordering of `session.info`/`status.update` around a turn; whether `message.complete` carries the execution stamp.
* Authority honouring/ignoring `client.capabilities.server_requests:false` for `srq-` requests (code suggests ignored).
* Clarify multi-select answer encoding.
* Whether Matrix-originated sessions can be resumed/viewed over WS and what events they produce (local-viewer events are LOCAL-route only).
* Docker specifics for a deployment: socket in volume vs `/tmp` pointer fallback, uid, `gateway.api_port` pin, `network_mode`.
* Webapp `/api/webapp/socket-ticket` credential requirements for a remote (non-loopback) bridge.
