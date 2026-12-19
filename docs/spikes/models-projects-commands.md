# Hermes v1.0.7: models, projects, slash commands, custom commands, interactive prompts

Source: `NousResearch/hermes-agent` tag **v1.0.7**, read-only at
`/tmp/claude-1000/s/972873912850/scratchpad/src/hermes-agent`. All `path:line` references are relative to
that root (Android/bridge paths are marked as such). Nothing was run. **UNCONFIRMED** marks a claim the
source suggests but no code path or test shows.

Everything below is for the **shared gateway** socket (`/api/ws`, ticketed, bound to `AuthorityConnection`),
as described in `protocol.md` §0 and `sessions-and-matrix.md` §0. Two dispatch layers matter:

* The **authority** answers the methods in `AuthorityConnection.handlers()` (`gateway/session_controls.py:297-363`),
  plus `plugin.<id>.<name>` RPCs (`:458-465`).
* Anything the authority answers `-32601` for falls back to the **legacy sidecar handler**, but only if the
  ticket has the full interactive grant and the method is not `session.*`/`prompt.*`/`message.*` (bar a short
  allowlist) and not process-global (`tui_gateway/ws_legacy_fallback.py:30-62`). `projects.*`,
  `command.resolve`, `model.save_key`, `model.disconnect` all reach the app this way.

---

## 1. Models

### 1.1 Listing: `model.options` (authority)

Handler `gateway/session_config.py:224-238`, registered at `:11-13`. Contract
`tui_gateway/contracts/config_free_tier_control.py:520-526,651-695`.

```jsonc
→ {"jsonrpc":"2.0","id":1,"method":"model.options",
   "params":{"session_id":"s1","explicit_only":true}}      // all optional: profile, session_id,
                                                           // explicit_only, include_unconfigured, refresh, picker_usage (bools)
← {"jsonrpc":"2.0","id":1,"result":{
   "model":"<current model>","provider":"<current provider slug>",
   "providers":[{"slug":"anthropic","name":"Anthropic","models":["…","…"],"total_models":12,
                 "is_current":true,"authenticated":true,"auth_type":"api_key","key_env":"ANTHROPIC_API_KEY",
                 "featured_models":["…"],"capabilities":{"<model>":{"fast":false,"reasoning":true,"reasoning_efforts":["low","high"]}},
                 "pricing":{"<model>":{"input":"$3.00","output":"$15.00","free":false}},
                 "unavailable_models":[],"limit":{"scope":"account","resets_at":"…"},"warning":null}]}}
```

* Unknown keys or non-bool flags → `invalid_params` (`session_config.py:225-228`). Needs `session:read`
  (`:16-33`). With `session_id`, the inventory is layered over that session's live route (`:230-237`).
* `explicit_only: true` "keeps only providers the user explicitly configured — hides ambient/auto-seeded
  credentials from desktop chat pickers" (`hermes_cli/inventory.py:119-122`). Desktop's chat picker
  defaults to `explicitOnly = true` (`apps/desktop/src/lib/model-options.ts:310-335`).
* A normal open reads provider catalogs from disk cache only; `refresh: true` probes every provider and
  busts the cache (`hermes_cli/inventory.py:250-275`). `picker_usage: true` returns only usage rows for
  on-demand providers and builds no catalog (`:263-267`).
* Rows come from `list_authenticated_providers` (`hermes_cli/inventory.py:127-137`): a provider is a row
  because a credential for it exists (env key, OAuth pool, or a `providers:`/custom entry). So **"more than
  one model configured" = the sum of `providers[].models` lengths across returned rows is > 1**. No
  separate "configured models" list exists; this is the desktop's own test (`hasPickerRows`,
  `model-options.ts:340`, body UNCONFIRMED).
* `model_catalog.changed` (`{}`) tells an open picker to re-read `model.options`
  (`tui_gateway/contracts/events.py:974-975`; watch `tui_gateway/change_watcher.py:933`).

### 1.2 Switching a session's model: `session.mutate operation:"model"`

There is **no `slash.model` client method**: `slash.model`/`slash.refine` are internal compute-host route
names (`tui_gateway/host_supervisor.py:30-35`). The picker's legacy `config.set key:"model"` is refused with
`4001 use_session_mutation_model` (`gateway/session_busy_controls.py:52-56`). The desktop rewrites both the
picker and a typed `/model <name> [--provider p]` into `session.mutate`
(`apps/desktop/src/api/canonical-protocol.ts:58-100,283-290,395-401`).

```jsonc
→ {"jsonrpc":"2.0","id":2,"method":"session.mutate","params":{
     "session_id":"s1","request_id":"<uuid>","expected_revision":14,"expected_generation":7,
     "operation":"model","payload":{"model":"claude-sonnet-x","provider":"anthropic"}}}
← {"jsonrpc":"2.0","id":2,"result":{"session_id":"s1","operation":"model","revision":15,"model":"…","provider":"…", …}}
```

* Params `SessionMutateParams {session_id, request_id, expected_revision, operation, payload, expected_generation?}`
  (`tui_gateway/contracts/canonical.py:87-115`); `expected_generation` is required for `model`
  (`persistence/authority/runtime.py:78`).
* Payload keys allowed: `model` (required), `provider`, `confirm`, `reasoning`; all non-empty strings;
  `reasoning` must be a known effort (`persistence/authority/runtime.py:138-144,359-364,74-90`).
  `model: "reset"` returns to the configured default (`gateway/session_mutation_model.py:196-232`).
* **Selection guards** (cost, data policy, large context) answer without committing:
  `{"status":"confirmation_required","confirm_required":true,"confirm":"<sha256>","target_model":…,
  "target_provider":…,"confirm_message":…,"warnings":[{kind,title,message}]}`. Resend the same mutation
  with `payload.confirm = <token>` to apply (`gateway/session_mutation_model.py:382-421`).
* `revision_conflict`/`stale_generation` refusals carry the fresh `revision`/`execution_generation` so the
  client can retry once (`gateway/session_controls.py:1090-1096`). The current `revision` and
  `execution_generation` come from `session.info` (`gateway/session_authority.py:592-599`).
* Other refusals: `model_resolution_failed`, `provider_reauth_required`
  (`gateway/session_mutation_model.py:64-81`); live-turn lease → busy refusal (`session_controls.py:1086-1089`).
* **Scope: per session.** "The canonical model mutation is always session-scoped policy (the authority never
  rewrites config.yaml from it)" (`canonical-protocol.ts:87-90`); `--global`/`--once`/`--refresh` have no
  canonical mutation and are refused (`:58-62`). A session that `follows_profile` keeps the pick only while
  the profile still targets what it targeted at pick time (`session_mutation_model.py:145-153`).
* **Messaging sessions** (Matrix): a `model` mutation is applied as that chat's own `/model` override
  (`gateway/session_mutations.py:278-281`; `gateway/session_messaging_picks.py:21-23`).
* **Announcement:** after a committed `model`/`reasoning`/`workspace`/`edit_policy` mutation every viewer gets
  `session.info` (`gateway/session_mutations.py:492-496` → `gateway/session_local.py:505-539`), whose
  `SessionLiveInfo` carries `model`, `provider`, `reasoning_effort`, `revision`, `execution_generation`
  (`tui_gateway/contracts/common.py:75-84`).
* `session.create` also takes `model`/`provider`/`reasoning` (`tui_gateway/contracts/canonical_sessions.py:31-36`).

### 1.3 Credential-bearing calls (the app must never send)

| Call | Why | Cite |
|---|---|---|
| `model.save_key {slug, api_key, session_id?}` | writes a provider key | `contracts/profiles_vault_complete_foreign_subagents.py:86-97`; handler `tui_gateway/methods_complete.py:362` (legacy fallback) |
| `model.disconnect {slug}` | removes every credential for a provider | same file `:100-112` |
| `session.create {api_key, base_url}` | launch-only key | `contracts/canonical_sessions.py:33-34` |
| `session.resume {api_key}` | re-supplies a launch key | `contracts/canonical_sessions.py:72-73` |

### 1.4 What the Android app should do

* Call `model.options {session_id, explicit_only:true}` when the picker opens; show the picker only if
  total models > 1. Group by provider row; hide `unavailable_models`; show `limit`/`warning` as captions.
* Switch with `session.mutate model` using `revision`/`execution_generation` from the latest `session.info`;
  handle `confirmation_required` with a dialog and resend with `confirm`. Repaint from `session.info`.
* Re-read on `model_catalog.changed`. The **bridge** should refuse `model.save_key`, `model.disconnect` and
  `session.create`/`session.resume` frames carrying `api_key`.

---

## 2. Projects ("folders")

### 2.1 What a project is

A per-profile row in `$HERMES_HOME/projects.db` (`hermes_cli/projects_db.py:1-69`): `projects(id "p_<hex>",
slug, name, description, icon, color, board_slug, primary_path, created_at, archived)` and
`project_folders(project_id, path, label, is_primary, added_at)`. **Folders are optional**: `create_project`
needs only a non-empty `name` (`projects_db.py:222-233`). A project with no folders is a plain grouping.

Session membership (`tui_gateway/project_tree.py:493-503`):
1. `sessions.project_id == ""` → detached ("Home" bucket, `NO_PROJECT_ID="__no_project__"`, `:29-31`).
2. `project_id` naming an active project → that project.
3. NULL / archived / deleted project → **folder inference**: longest project folder that is an ancestor of
   the session's `cwd` or git root (`:359-392`). Leftovers group into auto-projects by git root (`:417-440`).

### 2.2 Methods (all legacy-fallback, `tui_gateway/methods_projects.py`; contracts `tui_gateway/contracts/projects_pets.py`)

| Method | Params | Result | Cite |
|---|---|---|---|
| `projects.list` | `{profile?}` | `{projects:[ProjectInfo], active_id}` (archived included) | `methods_projects.py:87-89`; `projects_pets.py:69` |
| `projects.get` | `{id}` | `{project}` | `:92-94` |
| `projects.create` | `{name, folders?, slug?, primary_path?, description?, icon?, color?, board_slug?, use?}` | `{project}` | `:97-107`; `projects_pets.py:77-90` |
| `projects.update` | `{id, name?, description?, icon?, color?, board_slug?}` (`''` clears icon/color) | `{project}` | `:76-78`; `projects_pets.py:93-104` |
| `projects.add_folder` | `{id, path, label?, is_primary?}` | `{project}` | `:79-81` |
| `projects.remove_folder` / `projects.set_primary` | `{id, path}` | `{project}` | `:82-83` |
| `projects.archive` | `{id, restore?}` | full listing | `:110-114` |
| `projects.delete` | `{id}` | full listing | `:117-120` |
| `projects.set_active` | `{id?}` (null clears) | `{active_id}` | `:123-126` |
| `projects.for_cwd` | `{cwd?}` | `{project, cwd, branch}` | `:129-136` |
| `projects.tree` | `{preview_limit?, session_limit?, per_project_limit?, pinned_ids?}` | `{projects:[ProjectTreeNode], active_id, scoped_session_ids}` | `projects_pets.py:255-312` |
| `projects.project_sessions` | `{project_id, limit?, cursor?, …}` | `{project: ProjectTreeNode}` | `projects_pets.py:315-332` |

`ProjectInfo = {id, slug, name, description, icon, color, board_slug, primary_path, archived, created_at,
folders:[{path,label,is_primary,added_at}]}` (`projects_pets.py:23-45`). Errors: `5061` generic, `5062` no such
project, `5063` bad argument (`methods_projects.py:18-19`). `ProjectTreeNode` nests project → repos → lanes
(branch/worktree/kanban) → session rows, with `isAuto`, `isNoProject`, `sessionCount`, `previewSessions`,
`sessionIds`, paging fields (`projects_pets.py:239-280`).

### 2.3 Putting sessions in projects

* **At create:** `session.create {project_id}` stamps the row; "row metadata only; never enters policy/prompt"
  (`contracts/canonical_sessions.py:27-28`; validated non-empty ≤256 chars, `gateway/session_policy.py:508-511`).
* **Move an existing session:** `session.mutate operation:"sidebar"` with `project_membership`
  (`persistence/authority/runtime.py:284-325,328-346,417-433`):
  ```jsonc
  {"operation":"sidebar","payload":{"project_membership":{"state":"assigned","project_id":"p_1a2b3c4d"}}}
  {"operation":"sidebar","payload":{"project_membership":{"state":"detached"}}}   // stored "" → Home
  {"operation":"sidebar","payload":{"project_membership":{"state":"auto"}}}       // stored NULL → folder inference
  ```
  Unknown or archived `project_id` → `invalid_project` (`gateway/session_mutations.py:266-275`). It is written
  to the whole lineage's `project_id` column and answers `{project_membership, project_id}`
  (`persistence/sqlite/authority/_mutation.py:164-169`). `sidebar` also accepts `title/archived/hidden/pinned/unread`
  (`runtime.py:69`). Desktop does the same edit over REST `PATCH /api/sessions/{id}` and notes it persists
  membership "without moving workspace `cwd`" (`apps/desktop/src/store/portal-projects-sync.ts:1328-1332`;
  `apps/desktop/src/api/sessions.ts:615-648`).
* `session.mutate operation:"workspace" {cwd}` is the other "Move to project": it changes the session's working
  folder, refused mid-turn (`contracts/canonical.py:87-93`; `runtime.py:383-384`). Not needed for grouping.
* `session.list {workspace}` filters by the `hermes -c` rule (git root equal to, or cwd under, the folder),
  **not** by project (`contracts/canonical_sessions.py:189-196`). `session.list` rows do not carry `project_id`
  (`:208-232`); the tree is the way to read membership.

### 2.4 `projects.changed`

`{profiles?, profile_seqs?, full_refresh?, broadcast_id?}` (`{}` = legacy full refresh), sent when
`projects.db` moves (`tui_gateway/contracts/events.py:954-969`; `tui_gateway/change_watcher.py:675-692,929`).
Global `*.changed` broadcasts reach authority sockets: they are registered as live transports after
`gateway.ready` (`tui_gateway/ws.py:976-984`). Whether `projects.changed` fires for a `sidebar` membership
edit (which writes `state.db`, not `projects.db`) — UNCONFIRMED; likely not (`sessions.changed` instead).

### 2.5 Desktop presentation

Sidebar tree from `projects.tree`: explicit projects first (shown even with 0 sessions), then auto (git-root)
projects, then "Home" (`project_tree.py:520-531,29-31`); chat menu "Move to project" with a "New project…" flow
(`apps/desktop/src/store/portal-projects.ts:66`; `i18n/en_projects.ts:34`).

### 2.6 What the Android app should do

Map "folders" to **Hermes projects**; no bridge storage needed. Create with `projects.create {name}` (no
folders), list with `projects.list` or `projects.tree`, move with `session.mutate sidebar project_membership`,
create-inside with `session.create {project_id}`. Rename/colour/icon via `projects.update`; delete/archive via
`projects.delete`/`projects.archive`. Refresh on `projects.changed` and `sessions.changed`. Caveat: a session
whose cwd is under a foldered project's path is auto-filed there unless it is explicitly `detached`.

---

## 3. Slash commands end to end

### 3.1 `commands.catalog` (authority)

`gateway/session_discovery.py:8-35` → `tui_gateway/command_discovery.py:514-558,400-437`. Params
`{session_id?, profile?}` (strings only). With `session_id`, project-local skills of that session's workspace
are included (`session_discovery.py:15-22`). Result (`tui_gateway/contracts/tools_commands.py:236-254`):

```jsonc
{"pairs":[["/help","Show help"],["/my-skill","Invoke …"]],        // every offered row, skills appended
 "sub":{"/reasoning":["low","high", …]},                            // subcommand completions
 "canon":{"/bg":"/background", …},                                  // alias → canonical
 "commands":{"/model":{"argument_mode":"mixed","desktop":"hidden","slash_exec":false}, …},
 "categories":[{"name":"Session","pairs":[[…]]},{"name":"User commands",…},{"name":"Plugin commands",…}],
 "skills":{"/my-skill":{"usage":3,"origin":"local"}},"skill_count":1,
 "plugin_commands":{"hello":"Say hello"},"plugin_busy_commands":["hello"],
 "retired":{"/old":"/old was renamed to /new"},"warning":"","plugin_discovery_error":""}
```

Sources: registry built-ins (hidden if TUI-hidden or `gateway_only`) with `slash_exec` = "the shared
gateway's slash.exec runs it for a local session" (`command_discovery.py:158-174`; `contracts/tools_commands.py:217-223`);
`quick_commands` under "User commands" (`:177-188`); plugin commands (`:191-208`); skills (`:211-225`). Cached
and served stale-while-revalidate (`:526-552`). `complete.slash {text, session_id?}` returns ranked
`{items:[{text,display,meta,kind:"skill"|"command"}], replace_from}` (`:561-612`).

### 3.2 Executing: `slash.exec` and `command.dispatch` (same code)

Both call `execute_command` (`gateway/session_controls.py:553-559`; `gateway/session_commands.py:504-617`).
`slash.exec {session_id, command:"/name args", profile?, ask_owner?, attachments?}`;
`command.dispatch {session_id, name, arg?, profile?}` (`session_commands.py:173-183`;
`contracts/tools_commands.py:285-341`). Order:

1. Quick-command aliases are followed server-side (`_resolve_alias`, `:185-210`); retired names answer their notice.
2. Registry commands get a verdict `read`/`control`/`refused` (`:149-170`). Runnable sets: reads
   `help status context version whoami usage insights profile diff memory kanban billing suggestions bundles skills`
   (`:22-24`); controls `title`, `goal loop review refine debug curator login autoprune pause`, prompt-rewriters
   `plan learn init moa blueprint`, settings `reasoning voice approvals footer busy verbose yolo fast personality`,
   **`approve deny`**, `cron`, `toolsets platforms` (`:25-53`). Everything else → `unsupported_command` with a
   `data.detail` hint (`:455-460`, hints `:117-137`). `/model` (except `--runtime`) is refused here: it is the
   client's picker (`:103-108`).
3. Only **local** sessions run commands: a Matrix/messaging session → `permission_denied` (`:549-550`).
4. Capability: `session:read` for reads, `session:approve` for `/approve` `/deny`, `session:control` for
   other commands, `session:submit` for skills (`:539-542`).

**Results** (`CommandDispatchResult`/`SlashExecResult`, `contracts/tools_commands.py:285-341`):

| `type` | Meaning | Client does |
|---|---|---|
| `exec` | `{output}` text (built-in, quick `exec`, plugin handler) (`session_commands.py:567,617`) | render as a system/notice line; no turn |
| `send` | `{message, display, notice?}`: a prompt-rewriting command (`/plan`, `/goal …`) (`:611-615`) | show `notice`, then **submit `message` itself** via `prompt.submit` (the gateway never submits, `:1-4,612`) |
| `skill` | `{name, message, display, notice?}` (`:266-287`) | submit `message` (expanded SKILL.md) via `prompt.submit`; render `display`, never `message` |
| `prefill` | `{message, notice?}` | put `message` in the composer (`apps/shared/src/slash.ts:152-153`) |
| `alias` | `{target}` | re-run `/target args` (`slash.ts:144-145`) |

`attachments` (capability `slash-exec-attachments-v1`, `session_controls.py:680-683`) is accepted only for
`/review` and `/refine`, whose agent runs inside `slash.exec`; result then has `attachments_used`
(`session_commands.py:165-170,488,616`). A command that asks a choice (`ctx.ask_choice`) sends a `clarify`
server request tagged `owner: <ask_owner>` while `slash.exec` is pending (§5.3).

### 3.3 Other methods

* `command.resolve {name}` → `{canonical, description, category}` or error `4011` (legacy,
  `tui_gateway/methods_tools.py:480-485`).
* `command.observe {session_id, name, arg?}` → `{queued: bool}`: tells the gateway a client ran a recognized
  command itself so plugin `pre_command` hooks fire (`session_commands.py:402-417`).
* `skills.reload {session_id}` → rescans skills, needs `session:control` (`gateway/session_ancillary.py:34,110-135`).
* `skills.changed {}`: a skill root moved; refetch `commands.catalog` (`contracts/events.py:971-972`;
  `change_watcher.py:882-931`).
* `slash.refine`, `slash.model`: internal compute-host routes, not client methods (`host_supervisor.py:30-35`).
  `commands.reload_usage` is an i18n string key, not a method (`gateway/slash_commands.py:1308`).

### 3.4 Client-side vs gateway in the desktop

Desktop's registry marks each command `action` (local handler), `picker`, `rpc`, `exec` (gateway text), or
`unavailable` (`apps/desktop/src/lib/desktop-slash-commands.ts:105-135`). Client-side: `/new /stop /branch /yolo
/reasoning /handoff /profile /skin /title /help /browser /model(picker) /resume(picker) /compress /btw /bg /undo
/retry /steer /queue /rollback /agents /config /history /save /export /import /timestamps /status(rpc
session.status) /skills` (`:216-404`). `/undo /retry /steer /queue` must be client actions because the shared
gateway refuses them as `slash.exec` (`:317-318`). Unknown names fall to `slash.exec`.

### 3.5 What the Android app should do

Fetch `commands.catalog {session_id}` on session open and on `skills.changed`; offer only rows with
`commands[name].slash_exec !== false`, plus skills/plugin/user commands. Run via `slash.exec`; render `exec`
output as a notice; for `send`/`skill` call `prompt.submit` with `message` and show `display`. Implement
`/new`, `/model`, `/title`, `/stop`, `/undo`, `/retry`, `/compress`, `/branch` natively on their canonical verbs.

---

## 4. Custom commands

### 4.1 Skills (`SKILL.md`)

* Location: `$HERMES_HOME/skills/<…>/SKILL.md` (`tools/skills_tool.py:204-208`), plus project-tier skills from
  the session's workspace (`command_discovery.py:520-523`).
* **Every visible, uniquely named skill becomes `/<slugified name>`** unless it collides with a built-in
  (then only `/skill <name>`), is disabled, or fails gates (`agent/skill_commands.py:410-445,460-512`).
* Frontmatter read: `name` (default: dir name), `description` (default: first body line ≤80 chars)
  (`agent/skill_commands.py:399-404`); gates `platforms`, `environments`, `requires_apps`
  (`agent/skill_utils.py:109-111,167-170,177-184`). Others (`version`, `author`, `metadata.hermes.tags`) are
  descriptive (`skills/productivity/weekly-review-planning/SKILL.md:1-12`). **No argument schema**: the text
  after `/skill` is appended as the user's instruction (`agent/skill_commands.py:889-899`). Stacking
  `/a /b do X` loads up to 5 skills (`:902-916`).
* Execution: a `skill` directive the client submits as a normal turn (§3.2). No custom UI.

### 4.2 Quick commands (`config.yaml quick_commands`)

```yaml
quick_commands:
  disk:    {type: exec,  command: "df -h /", description: "Disk usage"}
  restart: {type: alias, target: "/gateway restart"}
```
`exec` runs a shell command in the session's cwd with a 30 s timeout and returns text; `alias` rewrites to
another slash command (`apps/docs/content/en/user-guide/configuration.mdx:3064-3084`;
`gateway/session_commands.py:213-250`). Listed under "User commands" (`command_discovery.py:177-188`).

### 4.3 Plugins (`~/.hermes/plugins/<name>/plugin.yaml` + `__init__.py register(ctx)`)

Must be installed and enabled (`hermes plugins enable`); project-local plugins are not loaded by the gateway
(`apps/docs/content/en/user-guide/features/plugins.md:21-25,97-101`). Manifest fields
`hermes_cli/plugins_manifest.py:33-39`. API on `ctx`:

* `register_command(name, handler, description, args_hint, argument_mode, busy_policy)`: `/name`, handler
  `fn(raw_args) -> str|None`; may not shadow a built-in; `busy_policy="dispatch"` runs mid-turn
  (`hermes_cli/plugins_context.py:543-562`). Result to the client is `{type:"exec", output}`.
* `ask_choice(question, choices)` from a sync command handler: becomes a `clarify` server request to the
  session's viewers (§5.3) (`plugins_context.py:512-516`; `gateway/plugin_command_choice.py:66-83`).
* `post_card(card)` → event **`plugin.card`** `{plugin_id, card_id, text, directive?: {name, attrs:{str:str}}}`
  (`contracts/events.py:420-434`). Needs the `conversation.cards` capability granted in the plugin's profile;
  ≤2000 chars text, ≤16 attrs, 6 cards/min per session; stored as a transcript note with no model turn
  (`hermes_cli/plugin_cards.py:1-11,26`; `gateway/plugin_cards.py:1-44`; `gateway/session_completion_notes.py:125-145`).
* `emit_to_session(session_id, event, payload)` → event type **`plugin.<plugin_id>.<event>`** with the plugin's
  dict payload, replayable (`hermes_cli/plugin_rpc.py:45-52`; `hermes_cli/plugin_events.py:96-121`).
* `register_rpc(name, handler)` → client-callable method **`plugin.<plugin_id>.<name>`** (capability
  `plugin-rpc-v1`; open params, `session_id` authorizes first; result = handler JSON; `-32601` = not loaded)
  (`hermes_cli/plugin_rpc.py:35-42`; `contracts/canonical.py:458-471`; `session_controls.py:458-465`).
* `request_client(session_id, name, payload, timeout≤max)` → server request **`plugin.request`**
  `{plugin, name, payload}`; answer `{ok:true, value}` or `{ok:false, error}`
  (`hermes_cli/plugin_rpc.py:55-75`; `contracts/server_requests.py:412-432`; `gateway/session_plugin_rpc.py:69-96`).
  Intended for "the desktop half of the same plugin".

### 4.4 What the Android app should do

User-defined commands need no app changes: skills, quick commands and plugin commands all appear in
`commands.catalog` and run through `slash.exec`. For rich UI, the native hooks are: render `plugin.card`
(text + a whitelisted `directive.name` → native component with `attrs`); subscribe to
`plugin.<id>.<event>` for plugins the app knows; call `plugin.<id>.<name>` RPCs; answer `plugin.request`
for known `(plugin, name)` pairs, else `{ok:false, error:"unsupported"}`. A small "hermes-android" plugin
could thus drive native cards. Note `plugin.card`/`plugin.*` payloads are message content, so push stays IDs-only.

---

## 5. Interactive prompts (Hermes → client)

Base shapes, timeouts and settle rules for approval, clarify, sudo and secret are in `protocol.md` §4; not
repeated. Additions and the complete list:

| Prompt | Transport | Payload | Answer | Cite |
|---|---|---|---|---|
| Approval | **event** `approval.request` | `{kind:"approval", prompt_id, execution_generation, command, description, choices, timeout_s?, edit?}`; `choices` ⊂ `once deny session always` | `approval.respond {session_id, execution_generation, prompt_id, choice}` → `{status:"resolved"|"already_resolved"}`; settle `approval.settled` | `gateway/session_pending_controls.py:19-39,76-112` |
| Clarify | **event** `clarify.request` | `{kind:"clarify", prompt_id, execution_generation, question, choices, multi_select, timeout_s?}` | `clarify.respond {…, answer}`; `""` = skip; free text allowed; settle `clarify.settled` | `:41-52,93-101`; `contracts/canonical.py:474-487` |
| Batch clarify / plugin `ask_choice` | server request `clarify` (`srq-…`) | `{session_id, questions:[{qid, question, choices, multi_select}], answers, owner?}` | `{answers:{qid: string}}`; `clarify.lock` per question | `contracts/server_requests.py:36-66`; `plugin_command_choice.py:74-83` |
| Sudo | server request `sudo` | `{session_id, command}` | `{value}` | `protocol.md` §4.3 |
| Secret | server request `secret` | `{session_id, env_var, prompt, metadata?}` | `{value}` (saved to `.env`) | `protocol.md` §4.3 |
| Plugin request | server request `plugin.request` | `{session_id, plugin, name, payload}` | `{ok, value?, error?}` | `contracts/server_requests.py:412-432` |
| Withdrawal | **event** `request.cancel` | `{id, method, reason}` (`timeout`/`interrupted`/`resolved`/…) | clear that card | `contracts/server_requests.py:530-537` |

* **Approval `edit`:** only for ACP editor sessions' file-change proposals; then `choices` is `once`/`deny` only
  and only `once` applies the edit (`gateway/session_local_editor.py:37-50`; `session_pending_controls.py:33-35`).
  The app does not create editor sessions, so it should not see it.
* The legacy `approval` server request also has sandbox kinds `access` (`path`, `access`) and `network`
  (`host`, `label`) with `risk`, and `deny` may carry `reason` (`contracts/server_requests.py:187-238`).
  On the authority these arrive as the `approval.request` event; whether the event carries `kind/path/host` —
  UNCONFIRMED (`register` copies only command/description/edit, `session_pending_controls.py:27-35`).
* **Multi-select answers:** the clarify tool accepts a JSON array string (`'["a","b"]'`) or a single typed
  answer (`tools/clarify_tool.py:36-47`). That the event path's `answer` reaches this parser — UNCONFIRMED.
* No plan-approval, file-pick or generic confirm prompt exists on the authority. `/plan` is a prompt rewrite
  (`session_commands.py:34`), and model-switch confirmation is the `confirmation_required` result (§1.2).
  Desktop-only server requests (`device.*`, `display.install.sudo`, `preview.*`, `terminal.read`,
  `window.read`, `theme.*`, `tour`, `setup_beat`, `vault.*`) should be declined (`protocol.md` §4.3).

### 5.1 What the Android app should do

Render approval/clarify cards from events (and from `session.resume` `prompts[]`), answer approvals through
the signed REST endpoint, clarify through `clarify.respond`. Answer `sudo`/`secret` only if the user types
it; decline unknown server requests with `-32601`. Clear cards on `*.settled` and `request.cancel`.

---

## 6. Surprises and risks

1. **Approval bypasses over the WS proxy.** The bridge blocks only `approval.respond`
   (`bridge/internal/proxy/proxy.go:22-24`, in this repo). But on the authority:
   * `slash.exec`/`command.dispatch` `/approve [session|always]` and `/deny` resolve the waiting approval with
     `session:approve` (`gateway/session_commands.py:39-41,540,602-605`), and a `quick_commands` alias can
     point at them, resolved server-side (`:185-210`);
   * `/yolo` and `/approvals off` are runnable setting commands (`:37-38`);
   * `config.set key:"yolo"` and `config.set key:"approvals.mode"` write approval policy
     (`gateway/session_tui_config.py:18,190-208`; `gateway/session_busy_controls.py:64`);
   * `session.create {yolo:true}` (`contracts/canonical_sessions.py:39`).
   The AGENTS.md rule "approvals go only through the signed REST endpoint" needs the bridge to refuse these
   too. Alias resolution means a name denylist on `slash.exec` is not airtight; safest is an allowlist of
   commands the app may send, or refusing `quick_commands` aliases (UNCONFIRMED whether the bridge can read them).
   **Resolved** (bridge `internal/proxy/commands.go`, `contract/slash-commands.json`): `slash.exec` passes
   only reviewed registry names and their registry aliases, which Hermes resolves before any quick command
   (`execute_command` → `_resolve_alias` runs only while `resolve_command(name) is None`), with read-only
   argument forms where a command's other forms write. A skill passes only when that socket's last
   `commands.catalog` for the session lists it under `skills` and no category, `canon`, `commands` or
   `plugin_commands` entry shares its normalized name. `command.dispatch` stays refused.
2. Credential methods `model.save_key`/`model.disconnect` and `api_key` params pass the proxy today (§1.3).
3. Commands do not run on Matrix sessions (`permission_denied`); only local sessions (`session_commands.py:549-550`).
4. Projects and their CRUD ride the legacy fallback, which depends on the ticket's full interactive grant and
   is not part of the canonical contract; `projects.*` could change faster than canonical methods.
5. Skill directives make the **client** submit the expanded skill body as the turn's `text`; the persisted user
   row then holds that body. How desktop re-renders it from history — UNCONFIRMED.
