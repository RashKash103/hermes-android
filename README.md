# hermes-android

A native Android client for a self-hosted [Hermes Agent](https://github.com/NousResearch/hermes-agent),
and the small bridge that connects it to the agent's gateway.

```
 phone ──TLS (VPN, or a reverse proxy with a sign-in)──▶ bridge ──loopback──▶ Hermes gateway
 (Compose app)    signed requests, WS        (sidecar)   tickets    (same pod)
```

- **`android/`**: the app. Kotlin, Jetpack Compose, Material 3 Expressive, minSdk 36.
  Two flavors: `fcm` (push through Firebase) and `foss` (UnifiedPush only).
- **`bridge/`**: a Go service that runs as a second container in the Hermes pod. It pairs
  devices, verifies their request signatures, mints gateway tickets over the control socket,
  relays the gateway's JSON-RPC WebSocket, and sends push notifications.
- **`contract/`**: what the two share: the bridge's OpenAPI description, the push payload
  schema, signing test vectors, and the vendored upstream Hermes gateway contract.
- **`docs/`**: [spike findings](docs/spikes/README.md), [deployment](docs/deploy.md),
  [testing](docs/testing.md) and [releasing](docs/releasing.md).

## Status

| Milestone | Scope | State |
| --- | --- | --- |
| M0 | Protocol spikes, bridge placement | Done |
| M1 | Pairing, one streaming thread with tool cards | Done |
| M2 | Thread list, history, search, cache, Main thread, folders | Done: the list and the last 40 threads opened stay readable offline, saying how old the copy is; also archive a thread, or hide one you rarely open (it stays under Hidden and in search, on every phone) |
| M3 | Approvals, questions, inbox, push | Done: approve or answer from the notification too; sudo passwords and secrets from the thread, with biometrics; review the memory writes Hermes staged (remember with biometrics, or discard) |
| M4 | Stop/steer, slash commands, models, usage | Done: Stop, Steer, slash commands and skills, models, usage, thinking, subagents (read, steer, stop) |
| M5 | Share sheet, attachments, voice, widget, offline outbox | In: share text, photos and files to a new thread; attach photos and files in the composer; Quick Settings tile and app shortcut for a new thread, and a launcher shortcut and widget button for a temporary one; offline outbox; dictation (tap the mic) and voice notes Hermes transcribes (hold it); home-screen widgets: Hermes (what needs you, Main, recent threads, new thread and dictate buttons) and Dashboard (a pinned dashboard's figures, covers counting down, or list) |
| M6 | PR cards, routines, scheduled deliveries | In: a GitHub pull request a reply links to shows as a card (open, draft, merged or closed, its size and its checks), read by Hermes with its own GitHub access, so the phone and the bridge hold no GitHub credential; a routine run's notification opens that run on a page of its own over its routine, rather than the run's thread of instructions |
| — | Thread tools | In: edit a message, ask again, or branch a thread from any reply; background processes (list, stop); checkpoints (see what changed, restore with biometrics); goal, loop and heartbeat controls; find in a thread; tap the context meter to see what fills the window; scheduled jobs (see when each runs and how its last run went, pause, resume, remove); `/btw` side questions while Hermes works; export a thread as Markdown; starred models, first in the picker on every phone; select part of a reply to ask about it; a message left without a reply offers Check and Send again; read a reply aloud with the phone's own text-to-speech; diagrams, charts, SVG and web pages in replies open full screen, rendered on the phone with no network access; dashboards drawn as native Material UI (stat tiles, charts, tables, timelines, cover-art galleries, calendars, and forms that send what you fill in to Hermes and follow it to its reply), dashboards a skill's script keeps current itself (a release tracker, say), and documents, pages, charts and tables Hermes hands over with the plugin's `show_artifact` tool, versioned when it revises them; pin any of them to the top of Threads, on every paired phone, where it opens at its newest version; progress trackers Hermes keeps with `show_progress`, floating above the composer with their steps, amber while waiting on you, pinnable to Threads and to the lock screen |
| — | Foldables and tablets | Done: list and thread side by side when unfolded (a subagent as a third pane), one pane folded; folding keeps the open thread and draft |
| — | Hermes itself | In: usage, memory and soul (edits behind biometrics), plugins and MCP servers (turn on or off, remove); add MCP servers and plugins, with keys, by URL or from Hermes' plugin catalog (searched on the phone, each pinned to the catalog's commit), applied or proposed through a pluggable installer; set a plugin's keys from the phone, never one Hermes reads itself; see what each phone changed; voice setup a step at a time, with a sample of each speaking voice before it's saved; watch Hermes' desktop, read-only (full screen, zoom, save a picture to Photos), also from a thread where Hermes works on it |
| — | Keeping current | In: release builds find, download and install new releases from GitHub, checked against `SHA256SUMS`; a notice when the bridge is older than the app, saying what waits on it; a notification when Hermes has been down 10 minutes |

## Security model

- The Hermes gateway never leaves the pod. Only the bridge talks to it, over loopback, with
  single-use tickets from the control socket.
- The bridge is reachable only over a VPN, or through a reverse proxy with a sign-in: OpenID
  Connect (Authentik, Keycloak, …), a shared token, or a username and password, the same
  methods the Hermes web app offers. The bridge checks the sign-in too and ties each phone to
  the user who paired it ([deploy.md](docs/deploy.md#network-and-sign-in)).
- Each phone holds two P-256 keys in the Android Keystore. Every request is signed with the
  device key; approvals are signed with a second key that needs biometrics
  for each use. The bridge refuses approvals sent any other way and logs every one.
- Push messages carry IDs only. The phone fetches the content over the authenticated channel.
- The bridge holds no model, GitHub or Google account credentials.
- Restoring a checkpoint rewrites files and can undo a turn, so it is signed with the approval key
  like an approval, and logged; the socket only lists checkpoints and shows their diffs.
- Diagrams, charts and web pages from replies render in a WebView that loads only the app's
  bundled renderers: a content security policy refuses every network request, there is no file
  access and no JavaScript bridge, and HTML runs in a sandboxed frame.

## Quick start (no Hermes needed)

```sh
# Terminal 1: a fake gateway that speaks the Hermes protocol.
cd bridge && go run ./cmd/fake-hermes -dir /tmp/fake-hermes

# Terminal 2: the bridge, reachable from the Android emulator as 10.0.2.2.
cd bridge && HERMES_HOME=/tmp/fake-hermes HERMES_BRIDGE_DB=/tmp/bridge.db \
  HERMES_BRIDGE_LISTEN=127.0.0.1:18080 HERMES_BRIDGE_PUBLIC_URL=http://10.0.2.2:18080 HERMES_BRIDGE_AUTH=none \
  go run ./cmd/hermes-android-bridge serve

# Terminal 3: a pairing code, then install the app.
cd bridge && HERMES_HOME=/tmp/fake-hermes HERMES_BRIDGE_DB=/tmp/bridge.db \
  HERMES_BRIDGE_PUBLIC_URL=http://10.0.2.2:18080 go run ./cmd/hermes-android-bridge pair
cd android && ./gradlew installFossDebug
```

Pairing needs a fingerprint enrolled on the device (Settings → Security). Debug builds accept
plain HTTP only to `10.0.2.2` and `localhost`. See [docs/testing.md](docs/testing.md) for the
prompt keywords the fake understands.

## License

Apache-2.0. `contract/upstream/hermes/` is from Hermes Agent and keeps its MIT license.
