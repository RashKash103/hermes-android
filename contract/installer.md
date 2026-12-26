# The installer contract

How the app adds, removes and turns on or off Hermes' MCP servers and plugins. The phone signs
each change with its approval key (biometrics), and the bridge audits it, like the other admin
edits. What carries the change out is the **installer**, which the bridge's config names:

- `hermes` (the default): the bridge asks Hermes itself, through the gateway methods the official
  clients use. The change is made in place and takes effect as each method says.
- `plugin:<name>`: the bridge calls `plugin.<name>.install` on a Hermes plugin you provide. Use it
  when Hermes' config is deployed from elsewhere (a config repository, say), where a change made in
  place would be overwritten: the plugin can propose the change there instead, for review.

The installer is chosen in config only, never discovered: a plugin can't make itself the installer.

## Request

`POST /v1/hermes/install`, signed with the approval key. The same object is the `params` of
`plugin.<name>.install`.

| field | for | |
| --- | --- | --- |
| `kind` | all | `mcp`, `plugin`, `hermes` (Hermes' own keys), `voice` (Hermes' voice settings) or `endpoint` (a custom model endpoint) |
| `action` | all | `add`, `remove`, `enable` or `disable`; for a plugin also `keys` (set an installed plugin's keys); for `hermes` only `keys`; for `voice` only `set`; for `endpoint` `add` (which also changes one) or `remove` |
| `name` | `mcp`, `plugin`, `endpoint` | the server's or plugin's name, as Hermes lists it; an endpoint's is 1-32 lower-case letters, digits or `-` (`hermes` and `voice` take none) |
| `settings` | `voice` `set` | `{"voice.voice_chat_mode": "gpt-live"}`: up to 24 of the settings on `voice_settings.json`, each to one of its choices or a plain voice name (never a path, an address or a command) |
| `url` | `mcp` `add`, `endpoint` `add` | an HTTP MCP server's URL; an endpoint's address, https only, with no user, query or fragment |
| `label`, `api_mode`, `models`, `context_length` | `endpoint` `add` | optional: its name in the picker (up to 48 characters); `chat_completions`, `anthropic_messages` or `codex_responses` (left out, Hermes works it out); up to 64 model names; 0 or 1024 to 10,000,000 tokens |
| `clear_key` | `endpoint` `add` | optional: drop the key it has |
| `command`, `args` | `mcp` `add` | a stdio MCP server's command and arguments (instead of `url`) |
| `source` | `plugin` `add` | a git URL, or `owner/repo`, to install from |
| `ref` | `plugin` `add` | optional: a tag, branch or commit |
| `key` | `mcp` `add`, `endpoint` `add` | optional: the server's or endpoint's API key (one line, up to 4 KiB); an endpoint changed without one keeps the one it has |
| `key_env` | `mcp` `add` with `command` and `key` | optional: the variable the server reads its key from |
| `keys` | `plugin` `add` (optional), `plugin` `keys`, `hermes` `keys`, `voice` `set` (optional, Hermes' own) | `{"NAME": "value"}`: up to 16, each one line up to 4 KiB |

A plugin's keys go only under variables its manifest asks for (`requires_env`, `optional_env`), and
never under one Hermes reads itself: a model provider's key, a chat platform's token, a switch such
as `HERMES_YOLO_MODE`, or the process's own (`PATH`, `LD_*`). That list,
`bridge/internal/hermesplugin/hermes-android/reserved_env.txt`, is generated from Hermes' source by
`scripts/reserved-env.py`; the bridge checks names against it, and so does Hermes' side before it
saves one. The `hermes` installer saves them through the hermes-android plugin's
`set_plugin_keys`, which only the bridge may call, to Hermes' `.env`, as `hermes plugins install`
does when it prompts. The app's socket can read `plugin.hermes-android.plugin_keys` (`{name}`):
which keys a plugin asks for, and whether each is set, never a value.

Hermes' own keys (`kind: hermes`) are the one exception to that rule, and only for a fixed list of
providers' API keys that the user chose: speech (`VOICE_TOOLS_OPENAI_KEY`, `ELEVENLABS_API_KEY`,
`GEMINI_LIVE_API_KEY`), model providers (OpenAI, Gemini, xAI, Groq, Mistral, DeepInfra, MiniMax)
and tools (web search, scraping, browsers, image generation). The list is
`bridge/internal/hermesplugin/hermes-android/hermes_keys.txt`, one `group NAME` per line. Never on
it: an address (`*_URL`, `*_BASE_URL`), a switch, the approval judge's key (`AUXILIARY_*`),
`HERMES_*`, a GitHub or Google account credential, a messaging token, or Hermes' own access; a test
holds the list to that, and to names Hermes reads. The `hermes` installer saves them through the
plugin's `set_hermes_keys`, which only the bridge may call. The app's socket can read
`plugin.hermes-android.hermes_keys` (no params): `{keys: [{name, group, set, fingerprint?}]}`.

Every key has a fingerprint, safe to show: the first 32 bits of the SHA-256 of its UTF-8 bytes, as
two groups of four lower-case hex digits (`sk-test` is `f3ab-f2a6`). The app shows it before sending
a key, the audit log records it, and an installer plugin receives it with the ciphertext, to show
in its pull request: so the key a change carries can be matched to the one typed, without either
showing the key.

A key goes no further than the bridge in the clear, and never into the audit log:
- The `hermes` installer hands it to Hermes, which keeps it in its own `.env`: as the server's
  bearer token (HTTP), or through `mcp.servers.set_api_key` (stdio, under `key_env` if given).
- An installer plugin never sees it. The bridge encrypts it with [age](https://age-encryption.org)
  to the post-quantum public key in `HERMES_BRIDGE_KEY_RECIPIENT`, and sends instead:
  - `key_name`: the variable it's stored under, `MCP_<NAME>_API_KEY` (the name in capitals, with
    `-` and `.` as `_`), or for an endpoint `CUSTOM_ENDPOINT_<NAME>_API_KEY`;
  - `key_age`: the armored ciphertext;
  - `key_fingerprint`: its fingerprint.

  A plugin's `keys`, and Hermes' own, go the same way, as `sealed_keys`:
  `[{"name": "NAME", "age": "...", "fingerprint": "abcd-ef01"}]`, one per key, sorted by name.

  The plugin can store that anywhere, a config repository included. Without a public key, the
  bridge refuses requests that carry a key.

Keep the matching private key only where Hermes starts. There, `hermes-android-bridge decrypt-keys
--identity FILE [--prefix MCP_] --out FILE DIR` decrypts each `NAME.age` file in DIR. A file name
may carry a path before NAME, up to its last `..`, as a mounted ConfigMap's keys do. It writes
`export NAME='value'` lines for a shell to source before running Hermes. Only names with an
allowed prefix are taken, so a stored key can't replace an unrelated variable. With
`--plugin-keys`, a plugin's keys are taken too, from `secrets/plugins/<plugin>/NAME.age`
(`secrets..plugins..<plugin>..NAME.age` in a ConfigMap), under any name not on the reserved list.
With `--hermes-keys`, Hermes' own are taken too, from `secrets/hermes/NAME.age`
(`secrets..hermes..NAME.age`), only names on `hermes_keys.txt`. With `--endpoint-keys`, model
endpoints' keys are taken too, from `secrets/endpoints/NAME.age` (`secrets..endpoints..NAME.age`),
only `CUSTOM_ENDPOINT_<NAME>_API_KEY`. A file that doesn't decrypt is reported and skipped.

## Result

```json
{"status": "applied" | "proposed" | "failed", "message": "...", "url": "https://..."}
```

- `applied`: Hermes has the change now. `message` says anything left to do (a restart, a key to set).
- `proposed`: the change awaits review elsewhere; `url` is where (a pull request, say).
- `failed`: nothing changed; `message` says why.

The bridge answers 200 with the result for `applied` and `proposed`, and 409 `not_applied` with the
message for `failed`.

`GET /v1/hermes/installer` (device key) says which installer is configured, so the app can say
whether a change applies now or goes for review:

```json
{"installer": "hermes" | "plugin:<name>", "mcp_toggle": false, "keys": true, "voice_keys": true, "endpoints": true}
```

`endpoints` is whether the bridge takes `kind: endpoint`; an older one leaves it out.

`keys` is whether a new server may carry a key.

`voice_keys` is whether a `voice` request may carry `keys` too (Hermes' own, as `kind: hermes`
takes), so a provider and its key are one change; an older bridge refuses them.

`mcp_toggle` is whether `enable` and `disable` work for MCP servers: Hermes has no call for that,
so the `hermes` installer refuses them; an installer plugin may support them.

## The `hermes` installer

What the bridge calls, in Hermes v1.0.8 (all served in serve mode):

| request | Hermes |
| --- | --- |
| `mcp` `add` | `mcp.servers.add` with `config` `{url}` or `{command, args}`, then `reload.mcp` `{confirm: true}` |
| `mcp` `remove` | `mcp.servers.remove`, then the same reload |
| `plugin` `add` | `plugins.manage` `{action: install, identifier: source, ref, enable: true}` |
| `plugin` `remove` | `plugins.manage` `{action: remove, name}` |
| `plugin` `enable`/`disable` | `plugins.manage` `{action: toggle, key: name, enable}` |
| `plugin` `keys` | `plugin.hermes-android.set_plugin_keys` `{name, values}` |
| `hermes` `keys` | `plugin.hermes-android.set_hermes_keys` `{values}`; Hermes uses a new key from its next restart |
| `endpoint` `add` | `plugin.hermes-android.set_endpoint` `{name, base_url, label?, api_mode?, models, context_length?, key?, clear_key?}` |
| `endpoint` `remove` | `plugin.hermes-android.remove_endpoint` `{name}` |

The reload is one-time consent, from the signed request, to reconnecting MCP. The bridge never
sends `always`, which would turn that confirmation off for good. A plugin is installed without
capability consent, so any capabilities it declares stay pending until granted on Hermes' side.

None of these methods passes the WebSocket proxy: only this signed endpoint reaches them.

## The hermes-android plugin as installer

With `HERMES_BRIDGE_INSTALLER=plugin:hermes-android`, the plugin that ships with the bridge does no
installing itself. It runs the command in `HERMES_ANDROID_INSTALLER_COMMAND`, which is set in
Hermes' environment where it's deployed, so Hermes can't change it. The command gets the request
(with `key_name` and `key_age`, never `key`) as JSON on stdin, and prints the result as its last
line of output. That keeps a setup's own way of storing config out of this repository. Without the
variable, every request fails.

## Writing an installer plugin

Register an RPC named `install` in a Hermes plugin (`ctx.register_rpc("install", handler)`), and
set `HERMES_BRIDGE_INSTALLER=plugin:<plugin id>` on the bridge. The handler gets the request
above as its params and returns the result. Return `failed` with a message for anything it won't
do; an exception reaches the app as `failed` with the exception's message. A `url` must be https,
or the bridge drops it. Keep the plugin's own credentials (a token for the config repository, say)
in Hermes' environment, never in the request or the result.

## Voice settings

`kind: voice`, `action: set` changes Hermes' voice settings: how calls run (`voice.voice_chat_mode`),
each live engine's voice, where Hermes' own voice comes from (`tts.provider` and that provider's
voice) and how Hermes hears (`stt.provider`, `stt.language`). Only the settings on
`bridge/internal/hermesplugin/hermes-android/voice_settings.json`, each to one of its choices or a
plain voice name; nothing that runs a command (`stt` `local_command`, `tts` command providers) and
nothing about approvals. The bridge checks them, and so does the plugin. They aren't secret, so an
installer plugin gets them as they are. The `hermes` installer saves them through the plugin's
`set_voice_settings`, which only the bridge may call, merged into `config.yaml` as Hermes' dashboard
saves. The app's socket can read `plugin.hermes-android.voice_settings` (no params):
`{settings: [{key, group, label, value, default, choices?, suggest?, when?, language?}], managed}`.

## Model endpoints

`kind: endpoint` adds, changes or removes a custom model endpoint: a server that speaks OpenAI's
Chat Completions, Anthropic's Messages or OpenAI's Responses API, beyond Hermes' own providers. The
user chose this exception to the rule that the phone sets no address. Its limits:

- It is always `providers.app-<name>` in Hermes' `config.yaml`, the shape Hermes' dashboard writes,
  so it can never take over one of Hermes' own providers.
- Its address is https, with no user, query or fragment.
- Its key is kept only as `CUSTOM_ENDPOINT_<NAME>_API_KEY` (in Hermes' `.env`, or sealed for an
  installer plugin), which only that entry's `key_env` reads; no plugin may take that prefix
  (`reserved_env.txt`), and Hermes keeps every `key_env` variable out of its terminal. A key never
  follows an endpoint to another host: a change of host needs the key again, or `clear_key`.
- Models are optional. `set_endpoint` asks the endpoint for its list (`/v1/models`) as it saves
  it, into Hermes' own caches, and says `{saved, found: n}`, or `{saved, probe_error}` when it
  didn't answer (still saved); the picker asks again when it refreshes (`model.options` with
  `refresh: true`). When the endpoint answers, its list is the picker's (with a key, Hermes takes it
  over the typed ones); typed models are for an endpoint that doesn't. Hermes reads each model's
  context window from that list unless `context_length` is set, which counts for all its models.

The `hermes` installer saves through the plugin's `set_endpoint` and `remove_endpoint`, which only
the bridge may call. The app's socket can read `plugin.hermes-android.endpoints` (no params):
`{endpoints: [{id, name, label, base_url, api_mode, models, context_length, key: {set, fingerprint?}, editable}], managed}`,
every endpoint Hermes has; only the phone's own (`editable`) can be changed from it.

An endpoint may also carry `price_input` and `price_output`: what the user typed its models cost,
dollars per million tokens as text ("0.6", up to 9999.9999, 4 decimals), both or neither. Hermes has
no setting for a price, so it's kept in the entry as `app_pricing` (Hermes ignores it, with a
warning in its log) and only the app's picker shows it, for models the endpoint doesn't price
itself; Hermes' Usage counts only the endpoint's own prices. A change without them drops them.

`plugin.hermes-android.endpoint_prices` (no params, the app's socket may read it):
`{prices: {<provider id>: {<model>: {input, output, cache, free}}}, defaults: {<provider id>: {input, output, cache, free}}}`,
per million tokens: `defaults` is the price typed for an endpoint, and `prices` comes from each
https endpoint's own `/v1/models` (`pricing.prompt`/`completion`, as OpenRouter shapes it), through
Hermes' metadata cache. Hermes counts these in Usage but leaves them out of its picker for
`providers.*` endpoints; the app adds them to models Hermes left unpriced. Each endpoint's key goes
only to its own address.
