# Releasing

A version tag releases both halves:

```sh
git tag -a v0.2.0 -F notes.txt && git push origin v0.2.0
```

`notes.txt` starts with the version on its own line, then a blank line, then the release notes in
Markdown: what changed, for the person updating. They become the GitHub release's text and the
app's "What's new". Without them, GitHub writes its own, from pull requests.

- **bridge.yml** publishes `ghcr.io/rashkash103/hermes-android-bridge:0.2.0` (and `:0.2`), signed
  with cosign.
- **release.yml** builds the signed `foss` and `fcm` APKs and publishes them as a GitHub release
  with `SHA256SUMS`. A tag with a suffix (`v0.2.0-rc1`) is marked as a pre-release.

Tag a commit whose `android` and `e2e` runs passed on main: the release workflow builds, but
doesn't test. The e2e workflow runs the minified build (the release as R8 shrinks it, debug-signed,
allowed plain HTTP to the emulator's host), so shrinking problems show up there first.

## In-app updates

Release builds look for a newer release once a day (Settings > Notices and updates, on by default)
and when the app comes to the front, at most every 6 hours. They ask only
`api.github.com/repos/RashKash103/hermes-android/releases/latest`, skipping drafts and
pre-releases. Update downloads the APK for the installed flavor (`hermes-<version>-<flavor>.apk`)
from the release, from GitHub's own hosts only, checks it against the release's `SHA256SUMS`, and
hands it to Android's package installer, which asks before installing. Android installs it only if
it's signed with the same key. Debug and minified builds never check.

The app also compares the bridge's version (`GET /v1/about`) with its own. When the bridge is
older, it lists what won't work until the bridge is updated, from `BridgeFeatures.ADDED` in
`data/Updates.kt`. Add a line there when a release's app needs that release's bridge.

## Versions

The tag sets the app's version: `v1.2.3` gives versionName `1.2.3` and versionCode `1002003`
(`major * 1000000 + minor * 1000 + patch`). Android refuses an update with a lower versionCode, so
tags only go up. Builds without a tag are `0.1.0-dev`.

## The signing key

The release key is a PKCS12 keystore kept outside the repository by the maintainer. The
workflow reads it from repository secrets:

| Secret | Value |
| --- | --- |
| `HERMES_RELEASE_KEYSTORE` | the keystore, base64 |
| `HERMES_RELEASE_STORE_PASSWORD` | its password (the key shares it) |
| `HERMES_RELEASE_KEY_ALIAS` | the key's alias |

Set them from files so nothing is printed:

```sh
base64 -w0 release.jks | gh secret set HERMES_RELEASE_KEYSTORE
gh secret set HERMES_RELEASE_STORE_PASSWORD < store-password
gh secret set HERMES_RELEASE_KEY_ALIAS < key-alias
```

The workflow checks each APK against the certificate's SHA-256 (`SIGNING_CERT_SHA256` in
release.yml), so a different key fails the release instead of shipping APKs that installed copies
won't accept as an update.

**Keep a backup of the keystore and its password.** Android only installs an update signed with
the same key; without it, every phone has to uninstall the app (losing its pairing) to move to a
build signed with a new one.

To build a signed APK locally, point Gradle at the key through the same variables:

```sh
HERMES_VERSION=v0.2.0 HERMES_RELEASE_KEYSTORE_FILE=/path/to/release.jks \
HERMES_RELEASE_STORE_PASSWORD=... HERMES_RELEASE_KEY_ALIAS=... ./gradlew assembleFossRelease
```

Without them a release build is unsigned.
