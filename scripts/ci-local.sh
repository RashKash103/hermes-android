#!/usr/bin/env bash
# Runs what CI runs (.github/workflows/bridge.yml, android.yml, e2e.yml) on this machine, so a push
# goes up already green. The end-to-end part boots the hermes_ci AVD, which matches CI's emulator
# (Pixel 7, API 36, google_apis, x86_64), wiped and cold, on its own port so another emulator can
# stay open; it stops only the emulator it started.
#
#   scripts/ci-local.sh            everything
#   scripts/ci-local.sh bridge     one part: bridge, android or e2e (several may be given)
#
# Needs: Go, golangci-lint, yq, Python 3, JDK 21, the Android SDK with the hermes_ci AVD.
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
parts=("$@")
[ ${#parts[@]} -gt 0 ] || parts=(bridge android e2e)
export JAVA_HOME=${JAVA_HOME_21:-/home/linuxbrew/.linuxbrew/opt/openjdk@21}
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
avd=${HERMES_CI_AVD:-hermes_ci}
port=${HERMES_CI_PORT:-5580}
serial=emulator-$port

step() { printf '\n== %s\n' "$*"; }

bridge() {
  cd "$root/bridge"
  step "bridge: go mod tidy -diff, contract, vet"
  go mod tidy -diff
  yq . ../contract/bridge-api.yaml > /dev/null
  go vet ./...
  step "bridge: tests with coverage floors"
  go test -race -count=1 -coverprofile=coverage.out ./...
  ../scripts/coverage-floor.sh coverage.out
  step "bridge: fuzz the app socket's frame checks (60 s)"
  go test ./internal/proxy -run '^$' -fuzz FuzzFromApp -fuzztime 60s
  step "bridge: the Hermes plugin"
  python3 -m unittest discover -s internal/hermesplugin/hermes-android -t internal/hermesplugin/hermes-android
  step "bridge: golangci-lint"
  golangci-lint run ./...
}

android() {
  cd "$root/android"
  step "android: unit tests, coverage floors, screenshots, lint, builds"
  ./gradlew --console=plain testFossDebugUnitTest testFcmDebugUnitTest
  ./gradlew --console=plain createFossDebugUnitTestCoverageReport
  python3 -I ../scripts/app-coverage-floor.py
  ./gradlew --console=plain testFossDebugScreenshotTestDefaultTestSuite
  ./gradlew --console=plain lintFossDebug lintFcmDebug
  ./gradlew --console=plain assembleFossDebug assembleFcmDebug assembleFossRelease
}

emulator_pid=
stop_emulator() {
  [ -n "$emulator_pid" ] || return 0
  adb -s "$serial" emu kill > /dev/null 2>&1 || true
  for _ in $(seq 1 30); do kill -0 "$emulator_pid" 2> /dev/null || return 0; sleep 1; done
  kill "$emulator_pid" 2> /dev/null || true
}

e2e() {
  cd "$root/android"
  step "e2e: building the debug and minified apps"
  ./gradlew --console=plain assembleFossDebug assembleFossMinified
  step "e2e: booting $avd as $serial (wiped, cold, like CI)"
  if grep -q "^$serial" <<<"$(adb devices)"; then
    echo "$serial is already running; set HERMES_CI_PORT to use another port." >&2
    return 1
  fi
  "$sdk/emulator/emulator" -avd "$avd" -port "$port" -wipe-data -no-window -no-snapshot -no-audio -no-boot-anim \
    -gpu swiftshader_indirect > "${TMPDIR:-/tmp}/hermes-ci-emulator.log" 2>&1 &
  emulator_pid=$!
  trap stop_emulator EXIT
  export ANDROID_SERIAL=$serial
  adb wait-for-device
  for _ in $(seq 1 180); do
    [ "$(adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ] && break
    sleep 2
  done
  [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] || { echo "The emulator didn't boot." >&2; return 1; }
  # What android-emulator-runner's disable-animations does.
  for s in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb shell settings put global "$s" 0
  done
  cd "$root"
  bash scripts/enroll-fingerprint.sh
  bash scripts/e2e.sh
  E2E_PACKAGE=io.github.rashkash103.hermes.foss.minified bash scripts/e2e.sh android/app/build/outputs/apk/foss/minified/app-foss-minified.apk
}

for part in "${parts[@]}"; do
  case "$part" in
    bridge | android | e2e) (set -euo pipefail; "$part") ;;
    *) echo "Unknown part: $part (bridge, android or e2e)" >&2; exit 2 ;;
  esac
done
printf '\nAll of CI passed here.\n'
