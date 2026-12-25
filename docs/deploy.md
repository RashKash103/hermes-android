# Deploying the bridge

The bridge must run **in the Hermes pod**, as the gateway's UID, with the Hermes data volume
mounted: the gateway answers its control socket (`$HERMES_HOME/gateway.sock`) only for a peer
with its own UID, and redeems tickets only from loopback. A separate Deployment cannot work
([spike 1](spikes/README.md)).

## Image

`ghcr.io/rashkash103/hermes-android-bridge`, built by `.github/workflows/bridge.yml` for
`linux/amd64` and `linux/arm64`, signed with keyless cosign:

```sh
cosign verify ghcr.io/rashkash103/hermes-android-bridge:<tag> \
  --certificate-identity-regexp 'https://github.com/RashKash103/hermes-android/.github/workflows/bridge.yml@.*' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

## Sidecar

Add a container next to `hermes` in the Deployment (pin the image by digest):

```yaml
- name: android-bridge
  image: ghcr.io/rashkash103/hermes-android-bridge:<version>@sha256:<digest>
  args: ["serve"]
  ports:
    - name: bridge
      containerPort: 8080
  env:
    - name: HERMES_HOME
      value: /opt/data
    - name: HERMES_BRIDGE_DB
      value: /var/lib/android-bridge/bridge.db   # its own volume, below
    - name: HERMES_BRIDGE_PUBLIC_URL
      value: https://hermes-bridge.<your-tailnet>.ts.net   # what the phone dials
    - name: HERMES_BRIDGE_AUTH
      value: none   # over a VPN only; see "Reaching the bridge" for oidc, token or basic
    # Only if Hermes talks to more than one Matrix DM: which one is the app's Main thread.
    # - name: HERMES_BRIDGE_MAIN_KEY
    #   value: "agent:main:matrix:dm:!roomid:example.org"
    # Push, for approvals, questions and finished runs (needs the plugin below).
    # - name: FCM_SERVICE_ACCOUNT_FILE
    #   value: /secrets/fcm/service-account.json
    # - name: UNIFIEDPUSH_ALLOWED_HOSTS
    #   value: ntfy.example.com   # your distributor's host; https only. "*" (any host) is for development
    # Installs from the app's Plugins & MCP screen (contract/installer.md). By default Hermes makes
    # each change in place. To have changes proposed elsewhere instead (a config repository, say),
    # point this at the plugin and set HERMES_ANDROID_INSTALLER_COMMAND in Hermes' own environment:
    # - name: HERMES_BRIDGE_INSTALLER
    #   value: plugin:hermes-android
    # The post-quantum age public key (age-keygen -pq) API keys are encrypted to for an installer
    # plugin. Keep the private key for decrypt-keys, where Hermes starts; never here.
    # - name: HERMES_BRIDGE_KEY_RECIPIENT
    #   value: age1pq1...
  securityContext:
    allowPrivilegeEscalation: false
    readOnlyRootFilesystem: true
    capabilities:
      drop: ["ALL"]
  # TCP, not /healthz: readiness is the whole pod's, and /healthz fails while Hermes is down.
  readinessProbe:
    tcpSocket: { port: bridge }
  livenessProbe:
    tcpSocket: { port: bridge }
    periodSeconds: 30
  resources:
    requests: { cpu: 10m, memory: 32Mi }
    limits: { memory: 128Mi }
  volumeMounts:
    - name: data
      mountPath: /opt/data
    - name: android-bridge          # the bridge's own, mounted in no other container
      mountPath: /var/lib/android-bridge
```

and the bridge's volume next to Hermes' in the pod (a small PersistentVolumeClaim, 100Mi is
plenty):

```yaml
volumes:
  - name: android-bridge
    persistentVolumeClaim:
      claimName: hermes-android-bridge
```

The pod-level `runAsUser: 10000` applies to the sidecar too, which is what the control socket
requires. Hermes also gives the bridge a session only when `HERMES_HOME` itself is owned by that
user, not just group-owned. A volume's root directory usually belongs to `root` (`fsGroup` sets
only its group), so check it: `stat -c '%u' /opt/data` in the `hermes` container should print
Hermes' UID. If it doesn't, change the owner of that one directory once, from a pod allowed to
run as root, with Hermes stopped. Until then `/healthz` reports the gateway `unavailable` and the
bridge logs `authenticated runtime bootstrap unavailable`. To find the Main thread the bridge reads Hermes' session routing (`state.db`, falling
back to `sessions/sessions.json`) read-only; the sidecar never writes to Hermes' files.

The bridge's database (paired phones' public keys, push targets, the audit log) goes on its
own volume, mounted only in the sidecar. On Hermes' data volume the agent, which runs as the
same UID with shell tools, could write it: a prompt-injected command that got approved could
add a phone of its own, a lasting way in from outside the pod. Mount the FCM service account
the same way, in the sidecar only. Moving an existing database: stop the pod, copy
`android-bridge/bridge.db` from the data volume to the new one, and delete the old copy.

The bridge listens as soon as it starts, before the gateway answers, so it never holds a
shared pod unready. Until it reaches a compatible gateway, every route behind the sign-in
answers 503 `gateway_unavailable` and `/healthz` reports `"gateway": "unavailable"`. It keeps
retrying, every 15 seconds at first and then once a minute, and logs why. Once ready, `/healthz`
reports `"gateway": "connected"`. A gateway whose protocol the bridge doesn't understand also
leaves it at 503, with an error in the log, rather than exiting.

## The Hermes plugin (inbox, notifications and voice notes)

The inbox and push notifications need the `hermes-android` Hermes plugin, which ships inside the
bridge image. It uses Hermes' `on_session_prompt`, `on_session_prompt_settled` and
`on_session_end` hooks to tell the bridge, by ID only, which prompts are open and which turns
ended. It never sends a command, a question, an answer or any message text, and it can't answer
or change a prompt. Without it the bridge still works; it logs that the plugin is missing, and the
app shows no inbox and gets no notifications.

Install it with an init container that uses the bridge image (the same digest as the sidecar), so
the plugin always matches the bridge:

```yaml
initContainers:
  # after sync-config
  - name: install-android-plugin
    image: ghcr.io/rashkash103/hermes-android-bridge:<version>@sha256:<digest>
    args: ["install-plugin", "/opt/data/plugins"]
    securityContext:
      allowPrivilegeEscalation: false
      readOnlyRootFilesystem: true
      capabilities:
        drop: ["ALL"]
    volumeMounts:
      - name: data
        mountPath: /opt/data
```

Then enable it in the Hermes config, next to any plugins already listed:

```yaml
plugins:
  enabled:
    - hermes-android
```

The plugin also turns voice notes into text: holding the mic in the app records one, and
`plugin.hermes-android.transcribe` runs it through Hermes' own speech-to-text, the same `stt`
settings Matrix voice messages use. It takes the audio's bytes (never a path), writes them to a
temporary file it deletes after, and returns only the text, which the app then sends as a message.
Without the plugin, or with no `stt` provider, the app says so and dictation (tap the mic) still
works, since it runs on the phone.

Memory writes Hermes staged for review are approved through the plugin too:
`plugin.hermes-android.memory_verdict` runs Hermes' own `/memory approve|reject` for one write, with
no session (since v1.0.7 that slash command needs a live one). Only the bridge calls it, after a
request signed with the approval key; the WebSocket proxy never passes it from the phone. Without
the plugin, approving or rejecting a write from the app fails.

Routines (scheduled jobs) read the same way: Hermes keeps each run as its own session, and
`plugin.hermes-android.cron_runs` lists one job's runs (session IDs and start times, read-only from
Hermes' state database), so the app shows them as one timeline and keeps them out of the thread
list. Without the plugin the Routines page still lists, pauses and removes jobs.

It also gives the agent a `show_artifact` tool (toolset `hermes-android`, on by default only for
the CLI's toolsets, which gateway sessions use; messaging platforms don't get it). The agent hands
over a dashboard, document, web page, diagram, chart, image or table, and the app draws the call as
a card that opens full screen. A dashboard is JSON sections (stat tiles, charts, tables, notes, lists,
progress, a timeline, cover-art galleries, a calendar, forms) that the app draws as native Material
UI, with no WebView.

Hermes takes the app's threads for its desktop app's, whose system prompt sends pages to a preview pane,
and lists a plugin's tools by one line each. So the plugin adds a short section to the system prompt of
threads the app opened (by the client name the app gives; other clients' threads don't get it) that
says to use `show_artifact`, to keep the preview pane for pages the user asks for, and to ask when a
request could be either. Hermes freezes the prompt when a thread starts, so a thread keeps the
section it began with.

A picture the user sends shows in their message. Hermes keeps it in its store of message inputs
(`native-inputs/<sha256>/` under its document cache) and saves the message with an `@image:` line. The
phone keeps its own copy of a picture it sent. Others come through `plugin.hermes-android.input_image`,
which reads only files in that store whose bytes still match their folder's hash.

A page or picture the agent opens with `desktop_preview` is a card in the thread; Open shows it full
screen, read through `plugin.hermes-android.preview_file`, so only from Hermes' working and scratch
folders. A page starts offline. When it asks for a site, the app names it and the user can allow it for
that page (its exact content, until the app restarts). The app then fetches for the page: https reads
only, without cookies, and never an address on the phone's own network, whatever name or redirect leads
there. A page is one file: scripts, styles and pictures beside it aren't loaded, so inline them.

A form sends what the user fills in to the dashboard's thread as their own message, through the
bridge's message endpoint, so it is checked like anything they type (no slash commands, no bare
"yes" to an open approval) and Hermes' approvals apply to whatever it does next. The message holds
only what the form showed: its title, each label and the answer. The app follows the turn by the
plugin's ID-only broadcasts and shows Hermes' reply in a status panel; the dashboard then refreshes.
Opened outside a thread (from the Library, or a pin made there), a kept dashboard's form sends to the
thread Hermes last showed it in, which the plugin notes beside its records (`artifact-threads.json`,
thread ids only), so a skill's script rewriting the record keeps it. A dashboard with no such thread
sends to the thread its forms used before on that phone, or the first time to a new one.

The tool checks the input, names the artifact and keeps its newest
version in `$HERMES_HOME/hermes-android/artifacts` (at most 200, oldest dropped first); it sends
nothing anywhere. The app reads that copy with `plugin.hermes-android.artifact`, so a pinned or open
artifact shows a revision made in any thread, a scheduled job's included, without a model call.
`plugin.hermes-android.artifacts` lists what's kept (ids, titles, kinds and times, no content) for
the app's Library tab. From there `archive_artifact` puts one away, or back, and `delete_artifact`
removes its record. An archived artifact is still kept and still refreshes where it's pinned or open;
it returns to the Library when Hermes revises it. Deleting leaves a dashboard's refresh script in
`$HERMES_HOME/scripts`, and a skill's own artifact comes back the next time the skill writes it.

### Live dashboards

A dashboard can have a script that redraws it, so its figures are current whenever it's open, with
no model turn. The agent registers one with `show_artifact`'s `refresh`, or a skill's script writes
it in the artifact's record (below):

```
"refresh": {"script": "air.py", "every": 300,
            "inputs": [{"key": "city", "label": "City", "options": ["Oslo", "Lisbon"], "default": "Oslo"},
                       {"key": "since", "label": "Since", "type": "date"}],
            "keys": [{"name": "WEATHER_KEY", "prompt": "An API key from weather.example, for the forecast"}]}
```

- `script` is a file in `$HERMES_HOME/scripts`, where Hermes keeps scheduled jobs' scripts: `.sh`
  runs with bash, anything else with Python. It prints the dashboard's JSON within 20 seconds. Printing
  nothing means it wrote the artifact's file itself.
- `every` is how many seconds a copy stays fresh (30 to 86400, 300 unless given).
- `inputs` are filters (at most 8; `text`, `date`, `number` or `select`), shown as chips. The script
  reads what the user picked from `HERMES_DASHBOARD_INPUTS`, a JSON object of strings.
- `keys` are environment variables holding API keys the script needs (at most 4). When the agent
  registers the script, the user is asked for any not saved yet with the masked card Hermes uses for
  a skill's keys: the app takes the value with biometrics, Hermes saves it in its `.env`, and the
  model never sees it. As with a skill's keys, a key some plugin already uses is given to the script
  without asking. A name Hermes reads itself (a model provider's key, a chat platform's token) is refused, and a key's value is taken out of what the script prints.

The app shows the kept copy at once and calls `plugin.hermes-android.refresh_artifact`, which runs
the script if that copy is older than `every`; so does the thread list for pinned dashboards, and an
open one repeats it while on screen. The refresh button runs it sooner. The result becomes the kept
copy that pins and the home-screen widget show; what a filter draws goes only to the phone that asked.
The widget runs it too, every half hour and on its refresh button, through the bridge's
`POST /v1/artifacts/<id>/refresh`, which calls the same method. If one fails, the old copy stays, with the reason above it.

The phone sends an artifact's id and values for the filters it declares, and is never told the
script's name; the bridge refuses anything else in the call. The plugin checks the values, passes
them as data, and runs the script under Hermes' own rules for a scheduled job's script: only from
that folder, nothing that restarts the gateway, model providers' keys kept out of its environment,
secrets out of its output. The agent can schedule such a script without asking, so registering one
here adds nothing to what it may do.

### Progress trackers

The plugin's `show_progress` tool (same toolset) lets the agent keep a progress tracker over a
thread: a title, steps (done, active, pending, skipped, failed) or a percentage, a status (running,
paused, waiting, done, cancelled, failed) and a short note. Calls update the tracker by its
`progress_id`, a part at a time, and it can move back as well as forward. The app floats it above
the composer, amber while it waits on the user (when the thread also goes under "Needs you"); a
finished, cancelled or failed tracker folds into a summary card where it ended. The agent can hide
it too.

The plugin keeps each tracker in `$HERMES_HOME/hermes-android/progress/<ref>.json` (`ref` is a hash of
the id; at most 100, concluded ones dropped after 30 days) and broadcasts `progress.updated` with
the ref, the thread's ID and the status word, nothing else. The app reads trackers with
`plugin.hermes-android.progress` (by ref, by thread, or every current one).

A tracker the user pins shows on the thread list of each paired phone, and on their lock screens as
an Android 16 progress notification, a segment per step. Pins are refs in the user's state on the
bridge. The bridge pushes `progress` (the ref and thread ID, never the title or steps) when one
changes, at most every 20 seconds while its status holds, and the phone reads the tracker from
`GET /v1/progress/{ref}`, which reads the plugin's file like the artifact endpoint does. Only a
pinned tracker shows; the rest stay in their thread.

### Artifacts a skill keeps

A skill can keep a dashboard (or any artifact) up to date itself, with no model call: a release
tracker whose script redraws a "Releases" dashboard each time its list changes, say. Its script
writes the artifact where the plugin keeps them, replacing the file atomically (write a temporary
file in the same directory, then rename it):

```
$HERMES_HOME/hermes-android/artifacts/<id>.json
{"id": "<id>", "title": "Releases", "kind": "dashboard", "content": "<the dashboard's JSON, as a string>",
 "version": 7, "updated_at": 1797700000, "owner": "<the skill's name>"}
```

`id` is 1 to 64 letters, digits, `-` or `_`, and matches the file name; `kind` is one of
`show_artifact`'s kinds; `version` goes up by one each time (the app shows the newest); `owner`
says it belongs to the skill. A dashboard may also carry `refresh` (above), which the skill's script
must write each time. The skill's instructions tell the agent to show it with
`show_artifact` and just its `id`, no content: the plugin then answers from the file, and refuses a
`show_artifact` that would write content over an artifact with an `owner`. A form on it arrives in
the thread as the user's message (`Form "<title>" on the dashboard "<title>": ...`), for the skill's
instructions to handle like a request typed in.

The app's Dashboard home-screen widget shows a pinned dashboard that has an id: its figures, a
gallery's covers counting down to their dates, or its first list. It reads it through the bridge
(`POST /v1/artifacts/<id>/refresh`, which reruns a live dashboard's script and otherwise serves the
plugin's file), with covers from the phone's own picture cache.

A dashboard's pictures (cover art in a gallery) come through `plugin.hermes-android.image`, never
straight to the phone, which would tell an image's server the user's address. The plugin fetches
https only, from public addresses only (it connects to the address it checked, and checks every
redirect), takes at most 1.5 MB of PNG, JPEG, GIF or WebP, and keeps what it fetched in
`$HERMES_HOME/hermes-android/images` (at most 300). Hermes' pod needs outbound https for covers to
show; without it, tiles show their title's first letter. Turn it off with `hermes tools` like any toolset.

`install-plugin` replaces only `plugins/hermes-android`. It is the one thing the bridge image
writes to Hermes' files, and only from the init container. Once Hermes is up, the bridge logs
`inbox watcher following Hermes`.

## Network and sign-in

The bridge can be reached two ways. Either way every request is also signed by the phone's
Keystore key, so a sign-in alone is not enough.

**Over a VPN only.** Expose port 8080 to the VPN (for example a Tailscale operator Service) and
set `HERMES_BRIDGE_AUTH` to `none`. The bridge won't start with it unset, so one exposed with
its sign-in forgotten doesn't start open.

**Through a reverse proxy, with a sign-in.** The app supports the same methods as the Hermes
web app, chosen with `HERMES_BRIDGE_AUTH`:

| `HERMES_BRIDGE_AUTH` | Settings | The app sends |
| --- | --- | --- |
| `oidc` | `HERMES_BRIDGE_OIDC_ISSUER`, `HERMES_BRIDGE_OIDC_CLIENT_ID`, optionally `HERMES_BRIDGE_OIDC_SCOPES` (default `openid profile offline_access`) and `HERMES_BRIDGE_OIDC_BEARER` (`id_token`, the default, or `access_token`) | `Authorization: Bearer <token>`, refreshed in the background |
| `token` | `HERMES_BRIDGE_TOKEN_FILE`: a file holding a random token of 32+ characters | `Authorization: Bearer <token>` |
| `basic` | `HERMES_BRIDGE_HTPASSWD_FILE`: one `user:hash` line from `htpasswd -nB user` | `Authorization: Basic …` |

The bridge checks the credential itself, and pins each phone to the user who paired it. The
OIDC check needs only the issuer's public keys, which the bridge fetches from
`{issuer}/.well-known/openid-configuration`; it holds no client secret.

### OIDC with Authentik (or any OpenID Connect provider)

1. In Authentik, create an **OAuth2/OpenID provider** for the app:
   - Client type **Public**.
   - Redirect URI `io.github.rashkash103.hermes:/oauth2redirect` (strict).
   - Scopes `openid`, `profile` and `offline_access`, so the app stays signed in.
   - Bind it to an application that only you can use: in Authentik an application with no
     policy bindings admits every user in the directory. List yourself in
     `HERMES_BRIDGE_OIDC_SUBJECTS` as well (step 3), so the bridge refuses anyone else too.
   The issuer is `https://<authentik>/application/o/<application slug>/`. Give it exactly so,
   trailing `/` included: the bridge compares it with what the provider announces.
2. Route a hostname to the bridge Service on port 8080. The bridge checks the token itself, as
   the Hermes web app does with `dashboard.oauth`, so no auth middleware is required; still
   rate-limit the route at the proxy, and add forward auth (below) if your proxy can pass the
   app's bearer token through.
3. Set on the bridge:

   ```yaml
   - name: HERMES_BRIDGE_PUBLIC_URL
     value: https://hermes-bridge.example.com
   - name: HERMES_BRIDGE_AUTH
     value: oidc
   - name: HERMES_BRIDGE_OIDC_ISSUER
     value: https://auth.example.com/application/o/hermes-android/
   - name: HERMES_BRIDGE_OIDC_CLIENT_ID
     value: <client id from step 1>
   # Who may sign in: your user's `sub` (in Authentik, the user's hashed ID by default; a
   # refused sign-in logs the subject it saw). Comma or space separated.
   - name: HERMES_BRIDGE_OIDC_SUBJECTS
     value: <your sub>
   ```

4. NetworkPolicy: allow ingress to port 8080 from the reverse proxy only, and egress to the
   issuer over HTTPS. If the issuer's hostname resolves inside the cluster, that egress goes to
   the proxy or the Authentik Service rather than the public internet.

**Optional: forward auth as well.** If the proxy also runs forward auth (for example an
Authentik proxy outpost), it must accept the app's bearer token rather than redirect to a
login page: add the app's OAuth2 provider to the proxy provider's trusted OIDC providers, and
keep the outpost from replacing the `Authorization` header (leave "Send HTTP-Basic
Authentication" off). If it only accepts access tokens, set `HERMES_BRIDGE_OIDC_BEARER=access_token`.

The pairing code carries the sign-in method, so the app signs in before its first request
even when the proxy answers everything else with a login redirect.

Push needs egress to `fcm.googleapis.com` and `oauth2.googleapis.com`, or to your
UnifiedPush server. A push carries IDs only, and the app fetches what it shows from the bridge.
UnifiedPush pushes are also encrypted for the phone (WebPush, RFC 8291), so the push server sees
only ciphertext. The foss app needs a UnifiedPush distributor, such as ntfy, installed. Keep `API_SERVER_ENABLED=false` on Hermes; the bridge does not use the
HTTP API server.

The bridge also tells phones when Hermes goes and comes back (`status`, state `down` or `up`,
and nothing else): `down` as it stops on SIGTERM, or once Hermes hasn't answered for about half a
minute, and `up` when it can reach Hermes again. The app shows no notification for it. It says
"Hermes is restarting" instead of a connection error, and reconnects as soon as `up` arrives. A
crash or a lost node can't say `down`, so then the app falls back to its usual retrying. If no
`up` has come 10 minutes after a `down`, the app posts one notification, "Hermes is still down",
cleared when `up` arrives (Settings > Notices and updates turns it off).

### A client certificate (mutual TLS)

The proxy may also ask for a client certificate, on top of the sign-in. The app offers one from
Android's credential store: under **Client certificate**, on the pairing screen and in
Settings, choose an installed certificate, or install one from a `.p12` file first. The key
stays in the credential store; the app keeps only its name. Every request and the WebSocket
offer it. Keep the route's DNS record unproxied if a CDN would otherwise end TLS before your
proxy, since it wouldn't pass the certificate on.

## Pairing a phone

```sh
kubectl -n hermes exec -it deploy/hermes -c android-bridge -- hermes-android-bridge pair
```

This prints a QR code and a code valid for five minutes, once. Scan it in the app, or with the
system camera. Other commands: `devices`, `revoke <device-id>`, `audit`, `version`. A phone revoked here loses
its open connection within 30 seconds; one removed in the app's Devices screen loses it at once.

After the first phone, you rarely need this: in the app, **Settings › Devices › Add a phone**
shows the same kind of code for the next phone, and **Remove** unpairs one you no longer use.
Both ask for biometrics, as an approval does: a new phone can approve too. Only the user who made
an invite can pair with it, signed in to the bridge as themselves. Phones paired as one user share
their settings through the bridge (`/v1/state`), so a new phone starts where the old one was;
threads and folders already live in Hermes. Each phone keeps its own keys: they never leave the
Keystore, so nothing that can approve is copied. Invites and removals are in the audit log, which
every paired phone can read in Settings → Activity.

## Upgrading Hermes

The bridge's rules come from the Hermes source at the version it was built against (v1.0.7):
the methods and parameters the app socket allows (`bridge/internal/proxy/policy.go`,
`params.go`), the commands it passes (`commands.go`, `contract/slash-commands.json`), the
approval words it refuses (`approval_words.go`) and how Hermes reads a message as a command
(`commandText`). The bridge's start-up check covers only the protocol number, so before moving
to a new Hermes version:

1. Regenerate the approval words:
   `python3 scripts/approval-words.py <hermes-agent checkout> <version>`.
   Regenerate the variables a plugin's key may not use, so a new Hermes setting can't be set from
   the phone: `python3 scripts/reserved-env.py <hermes-agent checkout> <version>`.
2. Re-read the notes in `docs/spikes` against the new source, and check each allowed method's
   parameters and each allowed command for anything that could answer or turn off an approval.
3. Run the bridge's tests, and the app against the new Hermes (`scripts/real-hermes.sh`).

## Hermes configuration

For scheduled job output to appear in the Main thread, set `cron.mirror_delivery: true` in the
Hermes config ([spike 8](spikes/README.md#required-hermes-config-change)).
