# Testing

Everything runs without a Hermes install or model credentials.

## Bridge (`bridge/`)

```sh
go vet ./...
go test -race ./...
golangci-lint run ./...
```

- Unit tests cover signing, the store, push senders (against the shared schema in `contract/`),
  config and the CLI.
- `internal/fakegateway` is an in-process Hermes v1.1.1 gateway: control socket with tickets,
  WebSocket with the same handshake, replay, sessions, prompts, approvals and clarify. Its tests
  run Hermes' own control-socket vectors and check that it serves only methods and events listed
  in the vendored upstream OpenRPC contract (`contract/upstream/hermes`).
- `internal/api` tests drive the whole bridge end to end over the fake: pairing, signed requests,
  the proxied WebSocket, refused approvals and a gateway restart.
- `go test ./internal/auth -run Vectors -update-vectors` regenerates
  `contract/examples/signing/vectors.json`, which the Android tests also check.
- `internal/proxy/fuzz_test.go` fuzzes the app socket's frame checks: whatever the bridge
  forwards must come out the same when checked again, never answer a server request and never
  name a method outside the allowlist. Its seeds run with every `go test`; CI fuzzes it for a
  minute, and `go test ./internal/proxy -run '^$' -fuzz FuzzFromApp -fuzztime 5m` runs longer.
- `scripts/coverage-floor.sh coverage.out` (after `go test -coverprofile=coverage.out ./...`)
  fails below the coverage floors: 70% overall without the fake gateway, more for the packages
  that guard approvals, sign-in and the socket. CI runs it.

## Android (`android/`)

```sh
./gradlew testFossDebugUnitTest                      # JVM + Robolectric
./gradlew testFossDebugScreenshotTestDefaultTestSuite  # Compose screenshots
./gradlew updateFossDebugScreenshotTestDefaultTestSuite # accept new screenshots
./gradlew lintFossDebug
```

- **Unit tests**: sign-in (methods, the OIDC flow against a mock provider, token refresh and
  sealed storage), the JSON-RPC engine, the transcript reducer, the thread repository (with a
  scripted gateway: buffering during catch-up, replay after reconnect, missing threads), the
  signing scheme against the shared vectors, the bridge client against MockWebServer, and the
  WebSocket connection against a mock gateway (signed upgrade, hello fallback, heartbeat,
  401, reconnect).
- **UI tests** run on Robolectric with `createComposeRule` (`ui/**/*ScreenTest.kt`).
- **Screenshot tests** render the `@PreviewTest` functions in `src/screenshotTest` with Layoutlib
  and compare them with the references in `src/screenshotTestDefaultFossDebug/reference`.
  After an intended UI change, update the references and review the new images in the diff.
- Sample data shared by previews and tests is in `ui/preview/SampleThreads.kt`.
- **Coverage floors**: `./gradlew createFossDebugUnitTestCoverageReport` then
  `python3 ../scripts/app-coverage-floor.py` fails when the reducer and repositories, the RPC
  engine, sign-in or the bridge client drop below their floors. Screens are covered by the
  screenshot tests instead, which JaCoCo doesn't count.

## All of CI, locally

`scripts/ci-local.sh` runs what the `bridge`, `android` and `e2e` workflows run, with the same
coverage floors, fuzzing and lint. What doesn't wait on the rest runs at once: the bridge's checks,
one Gradle run for the app's tests, screenshots, lint and builds, and booting two emulators. Then
the end-to-end loop runs the debug app and the minified one side by side, on the `hermes_ci` AVD
and its twin `hermes_ci_2` (made from it the first time): the same device as CI's emulator
(Pixel 7, API 36, `google_apis`, x86_64), wiped, cold-booted with swiftshader and with animations
off. They run on their own ports (5580 and 5582), so an emulator you have open stays as it is, and
it stops only the ones it started. Each part's output goes to its own log; the script names them,
prints how long each part took, and shows the end of any that failed. Run it before pushing;
`scripts/ci-local.sh e2e` (or `bridge`, `android`) runs some parts, and `HERMES_CI_EMULATORS=1`
runs the two end-to-end passes on one emulator, one after the other.

GitHub splits the same way: `android` runs its tests, screenshots and lint, debug builds and
release build as four jobs at once, and `e2e` the debug and minified apps as two.

Create the AVD once (the system image is `system-images;android-36;google_apis;x86_64`):

```sh
avdmanager create avd -n hermes_ci -k 'system-images;android-36;google_apis;x86_64' -d pixel_7
```

A day-to-day emulator (a Play Store image, a different device) lays the screen out differently:
a row CI finds under the New thread button can be clear of it there.

## End to end on an emulator

`scripts/e2e.sh` runs the whole loop without a person: it builds and starts fake-hermes and the
bridge, installs the debug app, pairs it by deep link, reads a streamed reply and answers an
approval with biometrics. It needs an emulator with a fingerprint, which
`scripts/enroll-fingerprint.sh` enrolls through Settings (PIN 1111). The `e2e` workflow runs both
on an Android 16 emulator; on failure it uploads a screenshot, the screen's text and the logs.

```sh
android/gradlew -p android assembleFossDebug
ANDROID_SERIAL=emulator-5554 scripts/enroll-fingerprint.sh
ANDROID_SERIAL=emulator-5554 scripts/e2e.sh
```

A full run takes about half an hour. While working on a few screens, run only their steps:
`E2E_ONLY` is a pattern over the steps' titles (the `== ` lines it prints), case ignored. After the
setup each picked step starts from its own screen (`start_of` in the script), and a step that
needs another's screen or data (`prev`, `needs_of`) brings it along. It takes a few minutes, on an
emulator that's already running: no need to wipe it first.

```sh
ANDROID_SERIAL=emulator-5554 E2E_ONLY="voice setup|on this phone" scripts/e2e.sh
```

A new step is a function after the others, with its title in `STEPS`; give it a start in
`start_of` (the default is the "Plan the garden" thread) and, if it uses what an earlier step made,
an entry in `needs_of`. GitHub runs every step on each push.

To try things by hand instead:

Run fake-hermes and the bridge as in the [README](../README.md#quick-start-no-hermes-needed),
then on an emulator with a fingerprint enrolled:

```sh
adb shell locksettings set-pin 1111          # then enroll in Settings, using:
adb emu finger touch 1                       # repeat until enrollment completes
adb shell am start -a android.intent.action.VIEW \
  -d "'hermesbridge://pair?v=1&url=http%3A%2F%2F10.0.2.2%3A18080&code=<code>'"
```

The fake gateway starts with two threads. One is a Matrix DM, and it writes
`sessions/sessions.json` for it, so a bridge whose `HERMES_HOME` is the fake's `-dir` pins it as
Main. History comes back through `display_projection`, so a reopened thread keeps its tool and
thinking cards (tool output is left out, as Hermes leaves it out).

The fake gateway offers three models (`model.options`): `fake-model`, `fake-model-large` (with
reasoning levels, and a cost warning that needs confirming, like Hermes' selection guards) and
`other/mini`. `fake-model-old` is listed as unavailable and must not show in the picker.

The fake gateway reacts to keywords in the prompt. Don't start a message with one: the bridge
refuses messages that begin with `/`, because a messaging session would run them as commands.

| Keyword | Behaviour |
| --- | --- |
| `/tool` | Runs a `terminal` tool call before replying |
| `/think` | Streams reasoning first |
| `/clarify` | Asks "Which branch?" with choices `main` and `dev` |
| `/approve` | Requests approval for a command |
| `/sudo` | Sends a `sudo` server request |
| `/secret` | Sends a `secret` server request for `OPENWEATHER_API_KEY` |
| `/slow` | Streams a long reply slowly, so Stop can be tried |
| `/hold` | Keeps working until a file named `release` is in the `-dir` folder (two minutes at most) |
| `/fail` | Ends the turn with an error |
| `/vanish` | Starts the turn, then drops it without a reply, as a restart mid-turn would; restart the bridge to make the app read the thread again, and it shows "No reply". Sent again, it's answered |
| `/remember <text>` | Stages a memory write under `<dir>/pending/memory`, as Hermes does with `memory.write_approval` on; the thread list then shows it under "Needs you" |
| `/artifacts` | Replies with a Mermaid diagram, a Vega-Lite chart, an SVG and an HTML page; the HTML tries a fetch and says whether it got out (it must say offline) |
| `/dashboard` | Calls `show_artifact` with a dashboard of every section type: tiles, a note, stacked and area charts, a table, progress, a list, a timeline. Each call is a newer version (the success rate goes up by one), from any thread, so a pinned or open copy shows it |
| `/live` | Calls `show_artifact` with a "City air" dashboard that has a script of its own: opening it, its refresh button and its filters (City, Since) redraw it with no turn. "Reading N" counts the runs; a copy stays fresh for 5 minutes, and a filtered view isn't kept |
| `/pane` | Opens a page in the preview pane (`desktop_preview`): a card whose Open shows it full screen, offline, asking to load from `api.station.example`, which never answers |
| `/releases` | Acts as a skill's script that keeps a "Releases" dashboard (owner `release-tracker`), then shows it with `show_artifact` and just its id; the card loads it from the plugin's copy: a gallery of covers counting down to their dates (the fake draws a gradient for each image URL), a calendar, and a "Track a release" form. Sending the form adds the release, redraws the dashboard and replies "Added …", so an open copy and the Dashboard widget update |
| `/progress` | Calls `show_progress`: a "Ship the fix" tracker with four steps that moves through them during the turn, then waits on the user ("Which branch should it go to?"). `/progress back` reopens step two; `/progress done` finishes it, which folds into a summary card. Each change is broadcast as `progress.updated` (ref, thread, status) and kept where the plugin keeps it, so `GET /v1/progress/{ref}` serves it |
| `/show` | Calls the plugin's `show_artifact` tool with a Markdown document; a second `/show` in the thread is version 2 |
| `/control` | Starts a goal and a loop; `session.control` pauses, resumes, stops and clears them |
| `/checkpoint` | Records a checkpoint as if the agent were about to patch a file; `rollback.list`/`diff` show it, and a whole-tree restore (REST, approval key) undoes that turn |
| `/serve` | Starts a background process that prints a line a second for two minutes; `process.list` lists it and `process.kill` stops it |
| `/delegate` | Runs one subagent of four tool steps before the reply; add `/slow` for five seconds a step, time to open it, steer it or stop it |
| `/events` | Sends every event a phone can receive (subagents, todos, cards, previews, reactions, notifications...) with contract-shaped payloads, then suggests a reply |

Restarting the bridge exercises the app's reconnect and replay; restarting fake-hermes drops its
sessions, which exercises the missing-thread path.

### With a sign-in

Run the bridge with `HERMES_BRIDGE_AUTH=basic` and `HERMES_BRIDGE_HTPASSWD_FILE` pointing at a
`user:bcrypt-hash` line, and add `&auth=basic` to the pairing link (`hermes-android-bridge pair`
prints the full link with it). The app asks for the username and password before pairing; a wrong
one shows "The bridge didn't accept that sign-in". Changing the password and restarting the bridge
sends the paired app to "Sign in again". OIDC is covered by unit tests against a mock provider
(`OidcClientTest`, `SignInManagerTest`, and `userauth` on the bridge); on a device it needs a real
provider with the redirect URI `io.github.rashkash103.hermes:/oauth2redirect`.

## Against a real Hermes, with a model (local only)

`scripts/real-hermes.sh up` runs the pinned Hermes image and the bridge the way the pod does: the
bridge shares Hermes' network namespace, and only the bridge's port is published, on 127.0.0.1.
Both containers are read-only with every capability dropped, and approvals stay `manual`.

- The model key goes in `~/.config/hermes-sandbox/deepseek.env` (one line, `DEEPSEEK_API_KEY=...`,
  mode 600). Keep it outside the repo. Docker reads it into the Hermes container only; the bridge
  never sees it.
- Build the bridge image first: `docker build -t hermes-android-bridge:dev bridge`.
- Bridge settings (`HERMES_BRIDGE_*`) go in `~/.local/state/hermes-sandbox/bridge/bridge.env`; the
  state directory is `/state` inside the container.
- Keep model calls few and short, and run `scripts/real-hermes.sh down` when done. CI never runs
  this with a key.
- `HERMES_SANDBOX_APPROVAL_TIMEOUT=20` makes approvals expire after 20 seconds instead of Hermes'
  300, to watch a card time out.

What it has shown so far (Hermes v1.0.7, `deepseek-v4-flash`):

- identify omits capabilities until the gateway is `ready`; the bridge now waits rather than
  failing.
- Hermes' own `desktop_project switch` refuses a project with no folder on disk ("project has no
  folder"), so it can't file chats into folders made in the app.
  The app files them itself: `llm.oneshot` (one completion, no tools) picks the folder.
- `session.list scope=stored` leaves out threads still open elsewhere or left unended by a crash
  (`gateway/session_listing.py`); the All list also reads `projects.tree` previews, as Hermes'
  own sidebar does.
