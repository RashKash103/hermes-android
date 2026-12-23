#!/usr/bin/env bash
# Runs what CI runs (.github/workflows/bridge.yml, android.yml, e2e.yml) on this machine, so a push
# goes up already green. What doesn't depend on the rest runs at once: the bridge's checks, the
# app's Gradle checks, and booting the emulators. Then the end-to-end test runs the debug app and
# the minified one side by side, each on its own emulator. They are the hermes_ci AVD and a twin
# of it (made here the first time), which match CI's (Pixel 7, API 36, google_apis, x86_64): wiped
# and cold, on their own ports, so another emulator can stay open. It stops only what it started.
#
#   scripts/ci-local.sh            everything
#   scripts/ci-local.sh bridge     some parts: bridge, android or e2e (several may be given)
#
# Each part's output goes to its own log, named as it starts; a failing part's tail is shown at the
# end. HERMES_CI_EMULATORS=1 runs the two end-to-end passes one after the other on one emulator.
#
# Needs: Go, golangci-lint, yq, Python 3, JDK 21, the Android SDK with the hermes_ci AVD.
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
parts=("$@")
[ ${#parts[@]} -gt 0 ] || parts=(bridge android e2e)
for part in "${parts[@]}"; do
  case "$part" in
    bridge | android | e2e) ;;
    *) echo "Unknown part: $part (bridge, android or e2e)" >&2; exit 2 ;;
  esac
done
want() { [[ " ${parts[*]} " == *" $1 "* ]]; }

export JAVA_HOME=${JAVA_HOME_21:-/home/linuxbrew/.linuxbrew/opt/openjdk@21}
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
avd=${HERMES_CI_AVD:-hermes_ci}
port=${HERMES_CI_PORT:-5580}
emulators=${HERMES_CI_EMULATORS:-2}
logs=$(mktemp -d "${TMPDIR:-/tmp}/hermes-ci.XXXXXX")
started=$SECONDS

step() { printf '\n== %s\n' "$*"; }
note() { printf '%s  %s\n' "$(date +%T)" "$*"; }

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

# One Gradle run for all of it, so Gradle overlaps what it can; with e2e, the apps it installs too.
android() {
  cd "$root/android"
  step "android: unit tests, coverage, screenshots, lint, builds"
  local apps=()
  if want e2e; then apps=(assembleFossMinified :faketasker:assembleDebug); fi
  ./gradlew --console=plain \
    testFossDebugUnitTest testFcmDebugUnitTest createFossDebugUnitTestCoverageReport \
    testFossDebugScreenshotTestDefaultTestSuite lintFossDebug lintFcmDebug \
    assembleFossDebug assembleFcmDebug assembleFossRelease "${apps[@]}"
  step "android: coverage floors"
  python3 -I ../scripts/app-coverage-floor.py
}

e2e_apps() {
  cd "$root/android"
  step "e2e: building the debug and minified apps"
  ./gradlew --console=plain assembleFossDebug assembleFossMinified :faketasker:assembleDebug
}

# The CI AVD's twin, for the second emulator: the same device and image, none of its data.
twin() {
  local name=${avd}_2 home=$HOME/.android/avd
  [ -f "$home/$name.ini" ] && return 0
  mkdir -p "$home/$name.avd"
  sed -e "s/^AvdId=.*/AvdId=$name/" -e "s/^avd.ini.displayname=.*/avd.ini.displayname=$name/" \
    "$home/$avd.avd/config.ini" > "$home/$name.avd/config.ini"
  printf 'avd.ini.encoding=UTF-8\npath=%s\npath.rel=avd/%s.avd\ntarget=android-36\n' "$home/$name.avd" "$name" > "$home/$name.ini"
}

emulator_pids=()
emulator_serials=()
stop_emulators() {
  local serial pid
  for serial in "${emulator_serials[@]}"; do adb -s "$serial" emu kill > /dev/null 2>&1 || true; done
  for pid in "${emulator_pids[@]}"; do
    for _ in $(seq 1 30); do kill -0 "$pid" 2> /dev/null || break; sleep 1; done
    kill "$pid" 2> /dev/null || true
  done
}

start_emulator() { # index avd
  local p=$((port + 2 * $1))
  if grep -q "^emulator-$p" <<<"$(adb devices)"; then
    echo "emulator-$p is already running; set HERMES_CI_PORT to use other ports." >&2
    exit 1
  fi
  "$sdk/emulator/emulator" -avd "$2" -port "$p" -wipe-data -no-window -no-snapshot -no-audio -no-boot-anim \
    -gpu swiftshader_indirect > "$logs/emulator-$1.log" 2>&1 &
  emulator_pids+=($!)
  emulator_serials+=("emulator-$p")
}

# Waits for emulator [index] to boot, then readies it as CI's runner does.
ready_emulator() {
  export ANDROID_SERIAL=emulator-$((port + 2 * $1))
  step "e2e: booting $ANDROID_SERIAL (wiped, cold, like CI)"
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
}

e2e_debug() { # emulator index
  ready_emulator "$1"
  E2E_PORT=$((18090 + 2 * $1)) bash "$root/scripts/e2e.sh"
}

e2e_minified() {
  ready_emulator "$1"
  E2E_PORT=$((18090 + 2 * $1)) E2E_PACKAGE=io.github.rashkash103.hermes.foss.minified \
    bash "$root/scripts/e2e.sh" "$root/android/app/build/outputs/apk/foss/minified/app-foss-minified.apk"
}

# Runs a part in the background, its output in its own log.
declare -A job_pid job_start
launch() { # name command...
  local name=$1
  shift
  note "$name: started, log $logs/$name.log"
  ( set -euo pipefail; "$@" ) > "$logs/$name.log" 2>&1 &
  job_pid[$name]=$!
  job_start[$name]=$SECONDS
}

failed=()
finish() { # name
  if wait "${job_pid[$1]}"; then
    note "$1: passed in $((SECONDS - job_start[$1]))s"
  else
    note "$1: FAILED after $((SECONDS - job_start[$1]))s"
    failed+=("$1")
  fi
}

trap stop_emulators EXIT
note "logs in $logs"

if want e2e; then
  twin
  start_emulator 0 "$avd"
  [ "$emulators" = 1 ] || start_emulator 1 "${avd}_2"
fi
if want bridge; then launch bridge bridge; fi
if want android; then
  launch android android
elif want e2e; then
  launch android e2e_apps
fi

if want android || want e2e; then
  # The apps come from that Gradle run, and Gradle won't run twice at once on one project.
  finish android
fi
if want e2e; then
  if [ ${#failed[@]} -gt 0 ]; then
    note "e2e: skipped, as the app's checks or builds failed"
  elif [ "$emulators" = 1 ]; then
    launch e2e-debug e2e_debug 0
    finish e2e-debug
    launch e2e-minified e2e_minified 0
    finish e2e-minified
  else
    launch e2e-debug e2e_debug 0
    launch e2e-minified e2e_minified 1
    finish e2e-debug
    finish e2e-minified
  fi
fi
if want bridge; then finish bridge; fi

for name in "${failed[@]}"; do
  printf '\n== %s failed; the end of %s:\n' "$name" "$logs/$name.log"
  tail -n 40 "$logs/$name.log"
done
if [ ${#failed[@]} -gt 0 ]; then
  printf '\nCI failed here (%s) after %ss.\n' "${failed[*]}" "$((SECONDS - started))"
  exit 1
fi
printf '\nAll of CI passed here, in %ss.\n' "$((SECONDS - started))"
