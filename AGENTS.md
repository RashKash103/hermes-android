# Notes for agents

## Layout

- `android/`: the app (`io.github.rashkash103.hermes`). Gradle with a version catalog;
  JDK 21. Flavors `fcm` and `foss`; most work and tests target `fossDebug`.
  - `core/signing`: Keystore keys and the request-signing scheme.
  - `core/rpc`: JSON-RPC engine and the WebSocket connection to the bridge.
  - `core/bridge`: the bridge's REST endpoints and pairing invites.
  - `data`: the transcript reducer (pure), thread repository, settings.
  - `ui`: Compose screens; `ui/theme` is the Material 3 Expressive theme.
- `bridge/`: Go module `github.com/RashKash103/hermes-android/bridge`.
  `cmd/hermes-android-bridge` is the service and CLI; `cmd/fake-hermes` runs the fake gateway.
- `contract/`: shared fixtures. Change these with both sides' tests in mind.
- `docs/spikes/`: how Hermes v1.0.7 behaves, with source citations. Read before touching the
  protocol.

## Commands

```sh
cd bridge && go vet ./... && go test -race ./... && golangci-lint run ./...
cd android && ./gradlew testFossDebugUnitTest testFossDebugScreenshotTestDefaultTestSuite lintFossDebug
```

Before pushing, `scripts/ci-local.sh` runs all of CI here, the e2e on an emulator like CI's. See
[docs/testing.md](docs/testing.md) for the emulator loop.

## Rules

- The Hermes gateway must stay inside its pod. Do not add anything that exposes it.
- Push payloads carry IDs only (`contract/push-payload.schema.json`); never message text.
- The bridge must not hold model-provider, GitHub or Google account credentials.
- Approvals go only through the signed REST endpoint with the approval key. The WebSocket proxy
  allows only the methods in `bridge/internal/proxy/policy.go`: nothing that answers or turns off
  an approval (`approval.respond`, `/approve` or `/yolo` by command or message, `config.set` of the
  approval mode, a bare "yes" while an approval is open). The app socket may answer a server request only for the
  `device.*` requests Hermes sent it (`bridge/internal/proxy/device.go`): the phone mints and checks
  those grants itself; and for the `plugin.request`s of this app's own plugin's phone tools
  (`phonetools.go`), whose answers only that tool reads; every other request it may only decline. Add a method only after checking in the
  Hermes source that it can't do either, and that serve mode serves it
  (`tests/hermes_cli/serve_handler_ledger.json`, see docs/spikes/README.md); update `scripts/approval-words.py` and `scripts/reserved-env.py` output with Hermes.
- A plugin's keys from the phone go only under names its manifest declares and Hermes never reads
  (`reserved_env.txt`); saving them (`set_plugin_keys`) is the bridge's, never the app socket's.
  The one exception is Hermes' own keys on `hermes_keys.txt`, a fixed list of providers' API keys
  the user chose (speech, model providers, tools); saving those (`set_hermes_keys`) is the bridge's
  alone too. Never add an address (`*_URL`), a switch, `AUXILIARY_*` (the approval judge),
  `HERMES_*`, a GitHub or Google account credential, a messaging token or Hermes' own access to it,
  and add any other name only when the user asks.
- The one address the phone may set is a custom model endpoint's, as the user chose
  (contract/installer.md, `endpoints.py`): https only, always `providers.app-<name>` so it can't
  replace one of Hermes' own providers, its key only as `CUSTOM_ENDPOINT_<NAME>_API_KEY`, and never
  sent to a host it wasn't entered for. Saving one (`set_endpoint`) is the bridge's alone.
- Tasker's plugin receiver (`TaskerFireReceiver`) is exported, as Tasker needs: it sends a message
  only for an action carrying this app's signature (`TaskerSigner`), and answers only a run waiting
  on its random id (docs/tasker.md). Hermes runs only the Tasker tasks the user listed by name.
- Never commit `google-services.json`, keystores, or `HANDOFF.md`.
- Hermes protocol facts come from the source at the pinned version. When the deployed version
  changes, re-check `docs/spikes` and the vendored contract before relying on them.
- UI follows Material 3 Expressive: `MaterialExpressiveTheme`, expressive motion, `LoadingIndicator`
  rather than spinners, shapes from `MaterialShapes`. Icons are Material Symbols Rounded vector
  drawables in `res/drawable`.
- Update screenshot references only for intended UI changes, and look at them.
- The mascot is a pixel turtle in `ui/mascot`, drawn in `TurtleSprites.kt`. The launcher,
  monochrome and notification icons are a flat turtle drawn by `scripts/turtle-icons.py`: change
  it there and rerun the script, rather than editing those drawables. Don't make either resemble
  another product's mascot.
