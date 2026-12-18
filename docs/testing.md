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
- `internal/fakegateway` is an in-process Hermes v1.0.7 gateway: control socket with tickets,
  WebSocket with the same handshake, replay, sessions, prompts, approvals and clarify. Its tests
  run Hermes' own control-socket vectors and check that it serves only methods and events listed
  in the vendored upstream OpenRPC contract (`contract/upstream/hermes`).
- `internal/api` tests drive the whole bridge end to end over the fake: pairing, signed requests,
  the proxied WebSocket, refused approvals and a gateway restart.
- `go test ./internal/auth -run Vectors -update-vectors` regenerates
  `contract/examples/signing/vectors.json`, which the Android tests also check.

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

## End to end on an emulator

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
| `/slow` | Streams a long reply slowly, so Stop can be tried |
| `/fail` | Ends the turn with an error |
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
