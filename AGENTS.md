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

See [docs/testing.md](docs/testing.md) for the emulator loop.

## Rules

- The Hermes gateway must stay inside its pod. Do not add anything that exposes it.
- Push payloads carry IDs only (`contract/push-payload.schema.json`); never message text.
- The bridge must not hold model-provider, GitHub or Google account credentials.
- Approvals go only through the signed REST endpoint with the approval key; the WebSocket
  proxy refuses `approval.respond`. Keep it that way.
- Never commit `google-services.json`, keystores, or `HANDOFF.md`.
- Hermes protocol facts come from the source at the pinned version. When the deployed version
  changes, re-check `docs/spikes` and the vendored contract before relying on them.
- UI follows Material 3 Expressive: `MaterialExpressiveTheme`, expressive motion, `LoadingIndicator`
  rather than spinners, shapes from `MaterialShapes`. Icons are Material Symbols Rounded vector
  drawables in `res/drawable`.
- Update screenshot references only for intended UI changes, and look at them.
