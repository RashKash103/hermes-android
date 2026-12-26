#!/usr/bin/env bash
# End to end: the app on an emulator against the real bridge and the fake Hermes gateway.
#
#   scripts/e2e.sh [app.apk]
#   E2E_PACKAGE=io.github.rashkash103.hermes.foss.minified scripts/e2e.sh app-foss-minified.apk
#
# Needs a booted emulator with a fingerprint enrolled (scripts/enroll-fingerprint.sh), Go, and
# adb; set ANDROID_SERIAL to pick the emulator. The APK defaults to the foss debug build. It
# pairs the app by deep link, opens a thread, sends a message and reads the streamed reply, then
# answers an approval with biometrics through the bridge's signed endpoint, then opens a routine's
# runs. On failure it leaves a screenshot, the screen's text and the logs in $E2E_OUT (default: a
# temporary directory).
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
apk=${1:-$root/android/app/build/outputs/apk/foss/debug/app-foss-debug.apk}
# The stand-in for Tasker (android/faketasker), for the Tasker steps.
tasker_apk=${E2E_TASKER_APK:-$root/android/faketasker/build/outputs/apk/debug/faketasker-debug.apk}
out=${E2E_OUT:-$(mktemp -d)}
work=$(mktemp -d)
port=${E2E_PORT:-18090}
package=${E2E_PACKAGE:-io.github.rashkash103.hermes.foss.debug}
pids=()

cleanup() {
  for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
  rm -rf "$work"
}
trap cleanup EXIT

# adb, through a device that drops off for a moment: under load (two emulators starting their
# first WebView at once) adb can call the emulator offline for a second or two. A command that
# failed while the device was away runs again once it's back; any other failure stands.
adb() {
  local rc
  for _ in 1 2 3; do
    command adb "$@" && return 0
    rc=$?
    [ "$(command adb get-state 2>/dev/null)" = device ] && return "$rc"
    echo "adb: the device dropped off; waiting for it" >&2
    timeout 60 "$(type -P adb)" wait-for-device || return "$rc"
    sleep 1
  done
  return "$rc"
}

# The screen's UI tree. Straight to stdout where that works, else through a file (some
# emulators give nothing on /dev/tty, or nothing while the UI isn't idle yet).
dump() {
  local xml
  xml=$(adb exec-out uiautomator dump /dev/tty 2>/dev/null | grep -o '<hierarchy.*</hierarchy>' || true)
  if [ -z "$xml" ]; then
    adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
    xml=$(adb exec-out cat /sdcard/window.xml 2>/dev/null || true)
  fi
  printf '%s' "$xml"
}

# Keeps the screen on and gets past the lock screen, entering the PIN (1111) if one is set.
unlock() {
  adb shell svc power stayon true >/dev/null 2>&1 || true
  adb shell settings put system screen_off_timeout 1800000 >/dev/null 2>&1 || true
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
  sleep 1
  if grep -q 'mDreamingLockscreen=true\|isKeyguardShowing=true\|mShowingLockscreen=true' <<<"$(adb shell dumpsys window 2>/dev/null)"; then
    adb shell input swipe 540 1800 540 500 200
    sleep 1
    adb shell input text 1111
    adb shell input keyevent KEYCODE_ENTER
    sleep 2
  fi
}

# Waits up to two minutes for a readable UI tree, as a just-booted emulator may not give one.
wait_for_ui() {
  for _ in $(seq 1 60); do
    grep -q '<node' <<<"$(dump)" && return 0
    sleep 2
  done
  echo "No readable UI tree after two minutes." >&2
  return 1
}

fail() {
  echo "FAIL: $*" >&2
  mkdir -p "$out"
  adb exec-out screencap -p > "$out/failure.png" 2>/dev/null || true
  dump | grep -o '\(text\|content-desc\)="[^"]\+"' > "$out/screen.txt" || true
  adb logcat -d -t 2000 > "$out/logcat.txt" 2>/dev/null || true
  cp "$work"/*.log "$out/" 2>/dev/null || true
  echo "Screenshot, screen text and logs: $out" >&2
  exit 1
}

# Waits until a node's text or description contains $1 (a fixed string), up to $2 seconds.
wait_for() {
  local deadline=$((SECONDS + ${2:-30}))
  while ((SECONDS < deadline)); do
    grep -qF -- "$1" <<<"$(dump)" && return 0
    sleep 1
  done
  fail "\"$1\" didn't show within ${2:-30}s"
}

# Taps the first node whose text or description is exactly $1.
tap() {
  local bounds
  bounds=$(dump | grep -o "<node[^>]*\(text\|content-desc\)=\"$1\"[^>]*>" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ') || true
  [ -n "$bounds" ] || fail "nothing to tap called \"$1\""
  # shellcheck disable=SC2086 # split into the four coordinates
  set -- $bounds
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
}

# Types $1 (adb's %s for a space) into the focused field, and checks the field then holds exactly
# that: on a cold emulator the first key can be lost before the field takes input. Retypes up to
# three times, clearing what went in.
type_text() {
  local want=${1//%s/ } attempt
  for attempt in 1 2 3; do
    adb shell input text "$1"
    sleep 1
    grep -qF "text=\"$want\"" <<<"$(dump)" && return 0
    echo "typing \"$want\" didn't take (attempt $attempt); clearing and retyping" >&2
    adb shell input keyevent KEYCODE_MOVE_END
    for _ in $(seq $((${#want} + 8))); do adb shell input keyevent KEYCODE_DEL; done
  done
  fail "couldn't type \"$want\""
}

# Waits for $1, touching the emulator's fingerprint sensor meanwhile, for a biometrics prompt.
confirm_until() {
  local deadline=$((SECONDS + ${2:-60}))
  until grep -qF -- "$1" <<<"$(dump)"; do
    ((SECONDS < deadline)) || fail "\"$1\" didn't show within ${2:-60}s"
    adb emu finger touch 1 >/dev/null 2>&1 || true
    sleep 2
  done
}

# Lets the app read the phone's location, and puts the phone at 37.4220,-122.0840. The emulator's
# `geo fix` reaches GPS only while something listens; Android's test providers hold a place for
# every provider instead (the shell may mock locations once allowed to).
fake_location() {
  adb shell pm grant "$package" android.permission.ACCESS_FINE_LOCATION
  adb shell appops set com.android.shell android:mock_location allow
  for p in gps fused network; do
    adb shell cmd location providers add-test-provider "$p" >/dev/null 2>&1 || true
    adb shell cmd location providers set-test-provider-enabled "$p" true
    adb shell cmd location providers set-test-provider-location "$p" --location 37.4220,-122.0840 --accuracy 10
  done
}

# Scrolls down until something called $1 is on screen (a list longer than the phone).
scroll_to() {
  local screen last='' from to way
  # Down to the bottom of the page, then back up: a step may start scrolled past it.
  for way in down up; do
    [ "$way" = down ] && from=1600 to=800 || from=800 to=1600
    last=
    for _ in $(seq 12); do
      screen=$(dump)
      grep -q "\(text\|content-desc\)=\"$1\"" <<<"$screen" && return
      # The same screen after a swipe: the end of the page.
      [ "$screen" = "$last" ] && break
      last=$screen
      adb shell input swipe 540 $from 540 $to 300
      sleep 1
    done
  done
  fail "\"$1\" never scrolled into view"
}

# Waits until the node called $1 is in the same place on two looks a second apart (a page still
# laying out moves it under the tap).
settle() {
  local where last='' deadline=$((SECONDS + ${2:-20}))
  while ((SECONDS < deadline)); do
    where=$(dump | grep -o "<node[^>]*\(text\|content-desc\)=\"$1\"[^>]*>" | head -1 | grep -o 'bounds="[^"]*"') || true
    [ -n "$where" ] && [ "$where" = "$last" ] && return
    last=$where
    sleep 1
  done
  fail "\"$1\" kept moving"
}

# Scrolls down until some node's text holds $1 (scroll_to wants the whole text).
scroll_until() {
  local screen last=
  for _ in $(seq 12); do
    screen=$(dump)
    grep -qF -- "$1" <<<"$screen" && return
    # The same screen after a swipe: the bottom of the page.
    [ "$screen" = "$last" ] && break
    last=$screen
    adb shell input swipe 540 1600 540 800 300
    sleep 1
  done
  fail "\"$1\" never scrolled into view"
}

# Closes the on-screen keyboard if it's open; it stays up after Send and can cover what's
# below the transcript (Back with no keyboard would leave the screen instead).
hide_keyboard() {
  if grep -q 'mInputShown=true' <<<"$(adb shell dumpsys input_method)"; then
    adb shell input keyevent KEYCODE_BACK
    sleep 1
  fi
}

# Leaves the screen that shows $1 (a fixed string only it has) with Back, once the keyboard is down:
# an open keyboard takes the first Back. A press that changed nothing is reported with what had the
# focus, then made once more.
leave() {
  local attempt
  for _ in $(seq 10); do
    grep -q 'mInputShown=true' <<<"$(adb shell dumpsys input_method)" || break
    sleep 1
  done
  for attempt in 1 2; do
    adb shell input keyevent KEYCODE_BACK
    for _ in 1 2 3 4 5; do
      sleep 1
      # An empty dump says nothing about the screen.
      grep -qF 'text="' <<<"$(dump)" && ! grep -qF -- "$1" <<<"$(dump)" && return 0
    done
    echo "Back didn't leave \"$1\" (attempt $attempt):" \
      "$(adb shell dumpsys input_method | grep -o "mInputShown=[a-z]*" | tr "\n" " ")" \
      "$(adb shell dumpsys window | grep mCurrentFocus | tr -s "\n " " ")" >&2
  done
  fail "Back doesn't leave \"$1\""
}

# Long-presses the row called $1.
long_press() {
  local row
  row=$(dump | grep -o "<node[^>]*text=\"$1\"[^>]*>" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ') || true
  [ -n "$row" ] || fail "no \"$1\" row to long-press"
  # shellcheck disable=SC2086 # split into the four coordinates
  set -- $row
  adb shell input swipe $((($1 + $3) / 2)) $((($2 + $4) / 2)) $((($1 + $3) / 2)) $((($2 + $4) / 2)) 800
}
# Renames the long-pressed row's thread to $1 (adb's %s for a space).
rename_to() {
  wait_for 'text="Rename"' 15
  tap "Rename"
  wait_for 'text="Title"' 15
  adb shell input keyevent KEYCODE_MOVE_END
  for _ in $(seq 40); do adb shell input keyevent KEYCODE_DEL; done
  type_text "$1"
  tap "Rename"
}

echo "== Building the bridge and the fake gateway"
(cd "$root/bridge" && go build -o "$work/bridge" ./cmd/hermes-android-bridge && go build -o "$work/fake-hermes" ./cmd/fake-hermes)
mkdir -p "$work/home"
export HERMES_HOME=$work/home HERMES_BRIDGE_DB=$work/bridge.db HERMES_BRIDGE_AUTH=none \
  HERMES_BRIDGE_LISTEN=127.0.0.1:$port HERMES_BRIDGE_PUBLIC_URL=http://10.0.2.2:$port
"$work/fake-hermes" -dir "$work/home" > "$work/fake.log" 2>&1 &
pids+=($!)
sleep 1
"$work/bridge" serve > "$work/bridge.log" 2>&1 &
pids+=($!)
for _ in $(seq 1 30); do grep -q '"connected"' <<<"$(curl -sf "http://127.0.0.1:$port/healthz")" && break; sleep 1; done
grep -q '"connected"' <<<"$(curl -sf "http://127.0.0.1:$port/healthz")" || fail "the bridge didn't reach the fake gateway"

echo "== Installing the app"
adb uninstall "$package" >/dev/null 2>&1 || true
# The stand-in for Tasker first: it declares the permission to run tasks, which -g then grants.
[ -f "$tasker_apk" ] || fail "no stand-in for Tasker at $tasker_apk (gradlew :faketasker:assembleDebug)"
adb install -r "$tasker_apk" >/dev/null
adb install -r -g "$apk" >/dev/null
adb reverse --remove-all >/dev/null 2>&1 || true
unlock
wait_for_ui || fail "the emulator gave no readable screen"

echo "== Pairing by deep link"
code=$("$work/bridge" pair | sed -n 's/^Code: *//p')
[ -n "$code" ] || fail "bridge pair printed no code"
url=$(python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "http://10.0.2.2:$port")
adb shell am start -a android.intent.action.VIEW -d "'hermesbridge://pair?v=1&url=$url&code=$code'" "$package" >/dev/null
wait_for 'text="Pair"' 30
tap "Pair"
wait_for "Plan the garden" 60

# The steps, each a function, run in order by the runner below (E2E_ONLY runs a few). Each ends
# with return 0: a closing check like `grep ... && fail` returns 1 when it passes.
STEPS=()
STEPS+=("A message and its streamed reply")
step_0() {
tap "Plan the garden"
wait_for "Message Hermes" 30
tap "Message Hermes"
# Digits only: the on-screen keyboard autocorrects words.
type_text "7731"
tap "Send"
wait_for "You said: 7731" 60
return 0
}

STEPS+=("A ::preview page inside the reply, and a prompt it sends")
step_1() {
tap "Message Hermes"
type_text "7735%s/preview"
tap "Send"
wait_for "Lisbon is sunny today" 60
hide_keyboard
# The page is read through the plugin and drawn in place; its button sends a visible message.
wait_for "21°C" 30
# The frame grows once the page reports its height: tap the button once it stays put.
settle "Tomorrow"
tap "Tomorrow"
wait_for "You said: And tomorrow?" 60
return 0
}

STEPS+=("The preview pane: a page Hermes opened, offline until a site is allowed")
step_2() {
tap "Message Hermes"
type_text "7737%s/pane"
tap "Send"
wait_for "You said: 7737" 60
hide_keyboard
wait_for "station.html" 30
tap "Open"
wait_for "Station report" 30
wait_for "api.station.example" 30
tap "Allow"
# Drawn again with the site allowed; it never answers, so the page says so and nothing more is asked.
wait_for "No reading" 30
sleep 2
if grep -qF "api.station.example" <<<"$(dump)"; then fail "the allowed site was asked for again"; fi
tap "Close"
return 0
}

STEPS+=("An approval, answered with biometrics")
step_3() {
tap "Message Hermes"
type_text "7732%s/approve"
tap "Send"
wait_for "Allow once" 60
hide_keyboard
tap "Allow once"
deadline=$((SECONDS + 60))
until grep -qF "You said: 7732" <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the approved turn didn't finish"
  adb emu finger touch 1 >/dev/null 2>&1 || true
  sleep 2
done
return 0
}

STEPS+=("A progress tracker over the composer, pinned")
step_4() {
tap "Message Hermes"
type_text "7733%s/progress"
tap "Send"
# The fake moves through its steps, then waits on the user: the dock says what it asks.
wait_for "Which branch should it go to?" 60
hide_keyboard
tap "Which branch should it go to?"
wait_for 'text="Open the pull request"' 15
tap "Pin"
wait_for 'text="Unpin"' 30
adb shell input keyevent KEYCODE_BACK
sleep 1
hide_keyboard
for _ in 1 2 3; do
  grep -qF 'text="Search threads"' <<<"$(dump)" && break
  adb shell input keyevent KEYCODE_BACK
  sleep 1
done
wait_for 'text="Search threads"' 30
# Waiting on the user, so under "Needs you"; and pinned, so on the list too.
wait_for "Needs you" 30
wait_for 'text="Ship the fix"' 30
# Back in, unpin it and finish it: it folds into a card, and leaves the list as it was for what
# follows (on a short screen, the rows below would be pushed out of reach).
tap "Which branch should it go to?"
wait_for "Message Hermes" 30
tap "Which branch should it go to?"
tap "Unpin"
wait_for 'text="Pin"' 30
adb shell input keyevent KEYCODE_BACK
sleep 1
tap "Message Hermes"
type_text "7734%s/progress%sdone"
tap "Send"
wait_for "Merged and deployed" 60
return 0
}

STEPS+=("A live dashboard, redrawn by its own script with no turn")
step_5() {
hide_keyboard
tap "Message Hermes"
type_text "7736%s/live"
tap "Send"
wait_for 'text="City air"' 60
wait_for "You said: 7736" 60
hide_keyboard
tap "City air"
# Opening it runs the script; the card's copy said "Reading 0".
wait_for "Reading 1 for Oslo" 30
tap "Refresh"
wait_for "Reading 2 for Oslo" 30
tap "City: Oslo"
wait_for 'text="Apply"' 15
tap "Lisbon"
tap "Apply"
wait_for "Reading 3 for Lisbon" 30
wait_for 'text="City: Lisbon"' 15
tap "Close"
sleep 1
return 0
}

STEPS+=("A thread opened again: its dashboard is still a card, and a working one shows the turtle")
step_6() {
hide_keyboard
tap "Message Hermes"
# /hold works until the "release" file is there: however slow the emulator, the turtle can be seen.
type_text "7738%s/hold"
tap "Send"
sleep 2
hide_keyboard
for _ in 1 2 3; do
  grep -qF 'text="Search threads"' <<<"$(dump)" && break
  adb shell input keyevent KEYCODE_BACK
  sleep 1
done
wait_for 'content-desc="Working"' 60
touch "$work/home/release"
deadline=$((SECONDS + 60))
while grep -qF 'content-desc="Working"' <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the thread still shows as working"
  sleep 2
done
# The thread is still open, so Hermes' list has no reply for it: the row shows the one seen here.
wait_for "You said: 7738" 30
# Hermes stores the call behind its tool_call bridge, so this reads it from the stored thread.
adb shell am force-stop "$package"
adb shell monkey -p "$package" 1 >/dev/null 2>&1
wait_for 'text="Plan the garden"' 60
tap "Plan the garden"
wait_for "You said: 7738" 60
# The phone's own copy shows first; give Hermes' history time to replace it.
sleep 4
for _ in 1 2 3 4 5 6; do
  grep -qF 'text="City air"' <<<"$(dump)" && break
  adb shell input swipe 540 900 540 1700 300
  sleep 1
done
wait_for 'text="City air"' 10
return 0
}

STEPS+=("Repeat on a loop, built in a sheet and sent as /loop")
step_7() {
tap "More options"
tap "Repeat on a loop"
wait_for 'text="Each time, Hermes should"' 15
tap "Each time, Hermes should"
type_text "Water%sthe%stomatoes"
hide_keyboard
tap "Every hour"
tap "Start loop"
wait_for "Loop every 1 h" 30
wait_for "Loop started: Water the tomatoes" 30
return 0
}

STEPS+=("A thread's menu asks twice before unpairing, as Settings does")
step_8() {
tap "More options"
tap "Unpair this phone"
wait_for 'text="Unpair this phone?"' 15
tap "Keep paired"
sleep 1
grep -qF 'text="Unpair this phone?"' <<<"$(dump)" && fail "the unpair dialog stayed after Keep paired"
grep -qF 'Message Hermes' <<<"$(dump)" || fail "Keep paired left the thread"
return 0
}

STEPS+=("A picture shared in, shown in the message, and again from Hermes once this phone's copy is gone")
step_9() {
# A file in the app's own storage, shared by file://: a shell intent can't grant a content:// read.
# run-as needs a debuggable app, so the minified one skips this.
if adb shell run-as "$package" true >/dev/null 2>&1; then
  python3 - "$work/ticket.png" <<'PY'
import struct, sys, zlib
w, h = 64, 48
rows = b"".join(b"\0" + b"".join(bytes([x * 4, y * 5, 160]) for x in range(w)) for y in range(h))
def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
open(sys.argv[1], "wb").write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
                              + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))
PY
  adb push "$work/ticket.png" /data/local/tmp/e2e-ticket.png >/dev/null
  adb shell "cat /data/local/tmp/e2e-ticket.png | run-as $package sh -c 'cat > files/e2e-ticket.png'"
  hide_keyboard
  adb shell am start -a android.intent.action.SEND -t image/png \
    --eu android.intent.extra.STREAM "file:///data/data/$package/files/e2e-ticket.png" \
    -n "$package/io.github.rashkash103.hermes.MainActivity" >/dev/null
  wait_for "e2e-ticket" 30
  sleep 3
  tap "Message Hermes"
  type_text "7740"
  hide_keyboard
  tap "Send"
  wait_for 'content-desc="Picture you sent"' 30
  wait_for "You said: 7740" 60
  # Hermes saved it as an @image line; reopened with the phone's copy gone, the picture comes from Hermes.
  adb shell am force-stop "$package"
  adb shell run-as "$package" rm -rf files/chat-images files/threads
  adb shell monkey -p "$package" 1 >/dev/null 2>&1
  wait_for 'text="Search threads"' 60
  # Its saved copy of the list went too: the rows come once Hermes answers.
  wait_for 'text="7740"' 60
  tap "7740"
  wait_for "You said: 7740" 60
  wait_for 'content-desc="Picture you sent"' 30
  ! grep -qF '@image:' <<<"$(dump)" || fail "the message shows its @image line"
  # Opened, it fills the screen in a viewer; a tap hides its controls and another brings them back.
  # (adb's taps are too far apart for a double-tap, so zoom is left to the previews.)
  tap "Picture you sent"
  wait_for 'content-desc="Close"' 15
  adb shell input tap 540 1200
  sleep 2
  ! grep -qF 'content-desc="Close"' <<<"$(dump)" || fail "a tap didn't hide the viewer's controls"
  adb shell input tap 540 1200
  wait_for 'content-desc="Close"' 15
  tap "Close"
  wait_for "You said: 7740" 15
else
  echo "   (skipped: run-as needs a debuggable app)"
fi
return 0
}

STEPS+=("Ask Hermes about text selected in another app")
step_10() {
hide_keyboard
adb shell am start -a android.intent.action.PROCESS_TEXT -t text/plain \
  --es android.intent.extra.PROCESS_TEXT "'Ferry leaves 07:40 from pier 3'" \
  -n "$package/io.github.rashkash103.hermes.AskHermes" >/dev/null
# The dump is XML: the quote mark shows as &gt;.
wait_for "&gt; Ferry leaves 07:40 from pier 3" 30
# The draft isn't sent: Back leaves it.
hide_keyboard
# The assistant: Android offers Hermes for long-press power once it handles ACTION_ASSIST. Made the
# assistant, the app opens a new thread when Android sends it.
grep -qF "$package" <<<"$(adb shell cmd package query-activities -a android.intent.action.ASSIST)" ||
  fail "Android doesn't offer Hermes as the assistant"
adb shell cmd role add-role-holder android.app.role.ASSISTANT "$package" >/dev/null 2>&1 || true
adb shell am start -a android.intent.action.ASSIST --ez android.intent.extra.ASSIST_INPUT_HINT_KEYBOARD true \
  -n "$package/io.github.rashkash103.hermes.MainActivity" >/dev/null
wait_for 'text="Message Hermes"' 30
grep -qF "Ferry leaves" <<<"$(dump)" && fail "the assistant opened the old draft rather than a new thread"
hide_keyboard
return 0
}

STEPS+=("A routine's runs as one timeline")
step_11() {
hide_keyboard
# Back to the thread list, and no further: Back there would leave the app.
for _ in 1 2 3; do
  grep -qF 'text="Search threads"' <<<"$(dump)" && break
  adb shell input keyevent KEYCODE_BACK
  sleep 1
done
wait_for 'text="Search threads"' 30
return 0
}

STEPS+=("Search finds what was said, not just titles")
step_12() {
tap "Search threads"
type_text "7738"
hide_keyboard
wait_for 'text="In messages"' 30
wait_for "Plan the garden · Hermes" 15
tap "Clear search"
wait_for 'text="Search threads"' 15
return 0
}

STEPS+=("A routine's whole instruction, and one-offs kept apart")
step_13() {
# Routines is a tab of its own.
tap "Routines"
wait_for "Morning brief" 30
# Hermes' list sends only 100 characters; the plugin's cron_jobs gives the rest. Closed, the card
# draws only its first lines (screen readers still get it all), with Show all under them.
wait_for "stay silent if there" 15
tap "Show all"
wait_for 'text="Show less"' 15
# One-offs wait, closed, at the end of the page.
grep -qF "Dentist reminder" <<<"$(dump)" && fail "a one-off shows before its section is opened"
scroll_to "Show one-offs, 2"
tap "Show one-offs, 2"
scroll_to "Dentist reminder"
scroll_to "Check the parcel"
return 0
}

STEPS+=("A place for an arrival routine, read from where the phone is")
step_14() {
fake_location
scroll_to "Add a place"
tap "Add a place"
wait_for 'text="Place"' 15
tap "Place"
type_text "Home"
tap "Hermes should"
type_text "I%sam%shome"
hide_keyboard
tap "Use where I am now"
wait_for "Got it" 30
tap "Save"
# Saved, it's listed under When you arrive, which may sit below the screen's edge.
sleep 2
scroll_until "Home · within 250 m"
# Back to the top, for the morning brief's runs.
for _ in 1 2 3 4 5 6; do adb shell input swipe 540 700 540 1900 300; done
wait_for "Morning brief" 15
tap "Morning brief"
# The newest run's reply, through the plugin's cron_runs and the run's transcript.
wait_for "Clear skies" 30
wait_for "nothing new" 10
return 0
}

STEPS+=("Runs stay out of Recent")
step_15() {
# Back to the list of routines, where the tabs show again, then to Threads.
adb shell input keyevent KEYCODE_BACK
wait_for 'text="Library"' 15
tap "Threads"
wait_for 'text="Search threads"' 30
# Pull to refresh: the list reads the runs (and judges which are silent) on the device.
adb shell input swipe 540 700 540 1700 400
sleep 3
grep -qF 'text="Morning brief"' <<<"$(dump)" && fail "a routine's run is listed as a thread"
return 0
}

STEPS+=("Archive a thread, and put it back")
step_16() {
# Swipe it toward the start: it leaves the list, and the snackbar offers Undo.
row=$(dump | grep -o '<node[^>]*text="Plan the garden"[^>]*>' | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ') || true
[ -n "$row" ] || fail "no Plan the garden row to swipe"
# shellcheck disable=SC2086 # split into the four coordinates
set -- $row
y=$((($2 + $4) / 2))
# Away from the edges: a swipe from the edge is the system's Back gesture.
adb shell input swipe 880 "$y" 160 "$y" 400
wait_for 'text="Undo"' 15
sleep 1
grep -qF 'text="Plan the garden"' <<<"$(dump)" && fail "the archived thread is still listed"
# Archived threads, from the top bar: there it is, and it goes back.
tap "Archived threads"
wait_for 'text="Plan the garden"' 30
tap "Put back in Threads"
wait_for "Back in Threads" 15
adb shell input keyevent KEYCODE_BACK
wait_for 'text="Search threads"' 15
wait_for 'text="Plan the garden"' 30
return 0
}

STEPS+=("Hide a thread, find it under Hidden, and show it again")
step_17() {
row=$(dump | grep -o '<node[^>]*text="Plan the garden"[^>]*>' | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ') || true
[ -n "$row" ] || fail "no Plan the garden row to long-press"
# shellcheck disable=SC2086 # split into the four coordinates
set -- $row
adb shell input swipe $((($1 + $3) / 2)) $((($2 + $4) / 2)) $((($1 + $3) / 2)) $((($2 + $4) / 2)) 800
wait_for 'text="Hide"' 15
tap "Hide"
wait_for 'text="Hidden · 1"' 15
grep -qF 'text="Plan the garden"' <<<"$(dump)" && fail "the hidden thread is still listed"
scroll_to "Hidden · 1"
tap "Hidden · 1"
scroll_to "Plan the garden"
row=$(dump | grep -o '<node[^>]*text="Plan the garden"[^>]*>' | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ') || true
# shellcheck disable=SC2086 # split into the four coordinates
set -- $row
adb shell input swipe $((($1 + $3) / 2)) $((($2 + $4) / 2)) $((($1 + $3) / 2)) $((($2 + $4) / 2)) 800
wait_for 'text="Show in the list"' 15
tap "Show in the list"
sleep 2
grep -qF 'Hidden · ' <<<"$(dump)" && fail "the Hidden section stayed after showing its only thread"
adb shell input swipe 540 800 540 1700 300
wait_for 'text="Plan the garden"' 15
return 0
}

STEPS+=("Rename a thread and pin it, as Hermes' own sidebar does")
step_18() {
long_press "Plan the garden"
rename_to "Tomato%sbeds"
wait_for 'text="Tomato beds"' 30
long_press "Tomato beds"
wait_for 'text="Pin"' 15
tap "Pin"
wait_for 'content-desc="Pinned"' 30
long_press "Tomato beds"
wait_for 'text="Unpin"' 15
tap "Unpin"
sleep 2
grep -qF 'content-desc="Pinned"' <<<"$(dump)" && fail "the thread still shows as pinned"
# Back to its old name, which later steps look for.
long_press "Tomato beds"
rename_to "Plan%sthe%sgarden"
wait_for 'text="Plan the garden"' 30
return 0
}

STEPS+=("Mark a thread unread; opening it reads it again, in Hermes")
step_19() {
long_press "Plan the garden"
wait_for 'text="Mark as unread"' 15
tap "Mark as unread"
wait_for 'content-desc="Unread"' 30
tap "Plan the garden"
# Earlier steps wrote here too: the thread opens at its newest message.
wait_for 'text="You said: 7738 /hold"' 30
return 0
}

STEPS+=("Compress the thread, then start it over, with the turtle")
step_20() {
tap "More options"
wait_for 'text="Compress"' 15
tap "Compress"
wait_for 'text="Compress this thread?"' 15
tap "Compress"
# Hermes says how big the context was, and how big it is now if it got smaller.
wait_for 'text="Done"' 60
grep -qF 'tokens' <<<"$(dump)" || fail "the compress dialog doesn't show the context size"
tap "Done"
tap "More options"
wait_for 'text="Start over"' 15
tap "Start over"
wait_for 'text="Start this thread over?"' 15
tap "Start over"
wait_for 'text="A fresh start"' 60
tap "Done"
sleep 2
grep -qF "7738 /hold" <<<"$(dump)" && fail "the thread kept its conversation after starting over"
return 0
}

STEPS+=("Call Hermes on the thread; the emulator's mic is silent, so it listens until hung up")
step_21() {
adb shell pm grant "$package" android.permission.RECORD_AUDIO
tap "Call Hermes"
wait_for 'text="Listening"' 30
# Its notification, which keeps the mic with the screen off.
grep -qF "Hermes" <<<"$(adb shell dumpsys notification --noredact | grep -A3 "pkg=$package" | grep -i "call")" ||
  echo "(no call notification found in dumpsys; not fatal)" >&2
tap "Mute"
wait_for 'content-desc="Unmute"' 15
tap "Hang up"
wait_for 'text="Call ended"' 15
tap "Close"
sleep 1
grep -qF 'content-desc="Hang up"' <<<"$(dump)" && fail "the call screen stayed after closing it"
tap "Threads"
wait_for 'text="Plan the garden"' 30
# Read by now: opened above, and the dot goes once Hermes has it.
for _ in $(seq 15); do grep -qF 'content-desc="Unread"' <<<"$(dump)" || break; sleep 1; done
grep -qF 'content-desc="Unread"' <<<"$(dump)" && fail "the thread still shows as unread after it was opened"
return 0
}

STEPS+=("The Library tab: a dashboard Hermes kept")
step_22() {
tap "Library"
# The plugin's artifact list, through the bridge. The filter picked above didn't change what's kept.
wait_for 'text="City air"' 30
tap "City air"
# The kept copy, Oslo's, not the Lisbon filter's. Its reading number depends on time: a copy older
# than the dashboard's five minutes runs again on opening, as it does on a slow emulator.
wait_for " for Oslo" 30
tap "Close"
wait_for 'text="Library"' 15
return 0
}

STEPS+=("A dashboard in the Library, archived, restored and deleted")
step_23() {
# Put away, back again, then deleted from Hermes for good.
tap "More for City air"
wait_for 'text="Archive"' 15
tap "Archive"
wait_for 'content-desc="Archived artifacts"' 15
tap "Archived artifacts"
wait_for "1 archived" 15
tap "More for City air"
wait_for 'text="Restore"' 15
tap "Restore"
sleep 2 # back from the archived view, which has the same card
wait_for 'content-desc="More for City air"' 15
tap "More for City air"
wait_for 'text="Delete"' 15
tap "Delete"
wait_for "Delete for good?" 15
tap "Delete"
deadline=$((SECONDS + 20))
while grep -qF "City air" <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the deleted dashboard is still in the library"
  sleep 1
done
return 0
}

STEPS+=("A picture made by Hermes' image tool, kept in the Library and saved to Photos")
step_24() {
tap "Make a picture"
wait_for 'text="Describe it"' 15
tap "Describe it"
type_text "A%sturtle%sreading"
hide_keyboard
tap "Wide"
tap "Make it"
wait_for 'text="Save to Photos"' 60
tap "Save to Photos"
wait_for "Saved to Photos" 15
grep -q "hermes-p_" <<<"$(adb shell content query --uri content://media/external/images/media --projection _display_name)" \
  || fail "the picture isn't in Photos"
tap "Close"
wait_for 'text="Pictures"' 15
return 0
}

STEPS+=("Memory to review, from Settings")
step_25() {
tap "Settings"
# The Hermes section sits below This phone's: on a small screen, below the fold.
wait_for 'text="Appearance"' 15
scroll_to "Memory to review"
tap "Memory to review"
# The Memory screen's own count, which Settings doesn't show.
wait_for "to review" 15
adb shell input keyevent KEYCODE_BACK
sleep 2
return 0
}

STEPS+=("Hermes' usage, what it learned, and its plugins")
step_26() {
scroll_to "Memory &amp; learning"
tap "Memory &amp; learning"
wait_for "Constellation" 30
# The skills list is under the constellation and the memory cards.
scroll_to "release-tracker"
tap "release-tracker"
# The skill's own text, read with learning.detail through the bridge.
wait_for "Track game, movie and TV releases." 30
adb shell input keyevent KEYCODE_BACK
sleep 1
adb shell input keyevent KEYCODE_BACK
# Settings keeps its scroll position, so its header may be off screen: scroll_to checks instead.
sleep 2
scroll_to "Usage"
tap "Usage"
wait_for "list-price estimate" 30
scroll_to "Cost by model"
# Hermes' insights: when you talk to it, in the phone's time, and where.
scroll_to "Longest streak"
scroll_to "Where you talk to Hermes"
adb shell input keyevent KEYCODE_BACK
sleep 2
return 0
}

STEPS+=("Hermes' kanban board, read-only")
step_27() {
scroll_to "Board"
tap "Board"
wait_for "Water the tomatoes" 30
wait_for "Waiting for your answer" 15
tap "Show done"
wait_for "Plan the garden" 15
adb shell input keyevent KEYCODE_BACK
sleep 2
return 0
}

STEPS+=("Hermes' desktop, to watch: a picture that keeps coming, and nothing to click")
step_28() {
scroll_to "Desktop"
tap "Desktop"
wait_for "Watching only" 30
wait_for "desktop, as of" 30
# The picture says when it was grabbed; a few seconds on, it's a newer one.
first=$(dump | grep -o 'desktop, as of [0-9:]*' | head -1)
sleep 3
second=$(dump | grep -o 'desktop, as of [0-9:]*' | head -1)
[ -n "$second" ] && [ "$first" != "$second" ] || fail "the desktop's picture isn't live ($first, then $second)"
# Full screen, turned to landscape, and back; then the picture saved to Photos.
tap "Full screen"
wait_for "Close full screen" 15
tap "Close full screen"
wait_for "Save picture" 15
tap "Save picture"
wait_for "Saved to Photos." 15
adb shell input keyevent KEYCODE_BACK
# Settings keeps its scroll position, so its header may be off screen: scroll_to checks instead.
sleep 2
scroll_to "Plugins &amp; MCP"
tap "Plugins &amp; MCP"
wait_for "41 tools" 30
return 0
}

STEPS+=("Sign Hermes in to an OAuth MCP server: the browser comes back to the phone")
step_29() {
# A wiped emulator's Chrome opens on its first-run pages and a notifications prompt; skip both.
adb shell am set-debug-app --persistent com.android.chrome >/dev/null
adb shell "echo '_ --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line"
adb shell pm grant com.android.chrome android.permission.POST_NOTIFICATIONS
wait_for 'text="Sign-in needed"' 15
tap "calendar"
wait_for "Hermes needs you to sign in" 15
tap "Sign in"
# The fake provider approves at once: Chrome lands on the app's loopback, which hands Hermes the code.
wait_for "go back to Hermes" 60
adb shell input keyevent KEYCODE_BACK
# Back in the app, it reconnects and hands Hermes the code: the sheet closes on its own.
deadline=$((SECONDS + 60))
while screen=$(dump); grep -qF 'text="Sign in to calendar"' <<<"$screen" || grep -qF 'text="Sign-in needed"' <<<"$screen"; do
  grep -qF 'text="Try again"' <<<"$screen" && fail "the sign-in failed: $(grep -o 'text="[^"]*"' <<<"$screen" | head -8 | tr '\n' ' ')"
  ((SECONDS < deadline)) || fail "the server still needs a sign-in"
  sleep 1
done
return 0
}

STEPS+=("An MCP server, added with biometrics")
step_30() {
tap "Add"
wait_for "Add to Hermes" 15
tap "Name"
sleep 1
type_text "weather"
tap "URL or command"
sleep 1
type_text "https://weather.example/mcp"
hide_keyboard
wait_for 'text="Add server"' 15
tap "Add server"
deadline=$((SECONDS + 60))
until grep -qF "Hermes has weather now." <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the MCP server wasn't added"
  adb emu finger touch 1 >/dev/null 2>&1 || true
  sleep 2
done
wait_for 'text="weather"' 15
return 0
}

STEPS+=("A plugin from Hermes' catalog, installed with biometrics")
step_31() {
tap "Thousands of plugins, MCP servers among them, each pinned to a fixed version."
wait_for "Spotify" 30
tap "Search plugins"
sleep 1
type_text "forecast"
wait_for "Forecasts for any city" 15
hide_keyboard
tap "Weather"
# Its own page, with the README Hermes fetched at the pinned commit (below its pictures).
wait_for 'text="Install"' 15
scroll_until "Nothing to set"
for _ in 1 2 3 4; do adb shell input swipe 540 800 540 1700 200; done
sleep 1
tap "Install"
deadline=$((SECONDS + 60))
until grep -qF "Installed weather." <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the catalog plugin wasn't installed"
  adb emu finger touch 1 >/dev/null 2>&1 || true
  sleep 2
done
tap "Back to the catalog"
wait_for 'text="Plugin catalog"' 15
adb shell input keyevent KEYCODE_BACK
return 0
}

STEPS+=("Searching what's installed")
step_32() {
tap "Search what's installed"
sleep 1
type_text "notes"
wait_for "notes-sync" 15
grep -qF 'text="Plugins"' <<<"$(dump)" || fail "the Plugins header went with the search"
tap "Clear"
hide_keyboard
return 0
}

STEPS+=("A plugin's key, set with biometrics")
step_33() {
scroll_to "notes-sync"
tap "notes-sync"
wait_for 'text="Keys"' 15
tap "Keys"
wait_for 'text="NOTES_SYNC_TOKEN"' 30
# One Hermes reads itself is named, with no field to type it into.
grep -qF "OPENAI_API_KEY: Hermes reads it itself" <<<"$(dump)" || fail "the reserved key isn't explained"
tap "NOTES_SYNC_TOKEN"
sleep 1
adb shell input text "tok-e2e"
hide_keyboard
tap "Save"
deadline=$((SECONDS + 60))
until grep -qF "Saved notes-sync" <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the plugin's key wasn't saved"
  adb emu finger touch 1 >/dev/null 2>&1 || true
  sleep 2
done
# Hermes has it now: the sheet says so, without the value.
sleep 2
tap "notes-sync"
wait_for 'text="Keys"' 15
tap "Keys"
wait_for 'text="Set"' 30
grep -qF "tok-e2e" <<<"$(dump)" && fail "the key's value came back to the phone"
adb shell input keyevent KEYCODE_BACK
sleep 1
adb shell input keyevent KEYCODE_BACK
return 0
}

STEPS+=("Hermes' soul, edited with biometrics")
step_34() {
sleep 2
scroll_to "Soul"
tap "Soul"
wait_for "Be direct" 30
wait_for 'text="Edit"' 15
tap "Edit"
wait_for "Saving asks for biometrics" 15
# Focus the field, append to the soul and save behind the fingerprint. Save sits in the top bar,
# above the keyboard, so the keyboard stays up: Back here would cancel the edit.
tap "You are Hermes Agent. Be direct: match the length of your reply to the weight of the ask."
sleep 1
adb shell input keyevent KEYCODE_MOVE_END
adb shell input text "%sBe%skind."
wait_for "Be kind." 15
tap "Save"
deadline=$((SECONDS + 60))
until grep -qF "New threads use it" <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the soul wasn't saved"
  adb emu finger touch 1 >/dev/null 2>&1 || true
  sleep 2
done
# Out of the editor, showing the saved text. Settings' own row ends in a full stop.
wait_for 'text="Edit"' 15
wait_for "Be kind." 15
leave "personality and standing instructions\""
return 0
}

STEPS+=("An API key for Hermes, with its fingerprint, saved with biometrics")
step_35() {
scroll_to "API keys"
tap "API keys"
wait_for 'text="ElevenLabs"' 30
tap "ElevenLabs"
wait_for 'text="ELEVENLABS_API_KEY"' 15
# The field has the keyboard as the sheet opens. A password field shows dots, so type_text can't
# check it: the fingerprint below does.
sleep 1
adb shell input text "sk-test"
wait_for "Fingerprint f3ab-f2a6" 15
tap "Save"
deadline=$((SECONDS + 60))
until grep -qF "Set · f3ab-f2a6" <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the key wasn't saved"
  adb emu finger touch 1 >/dev/null 2>&1 || true
  sleep 2
done
grep -qF "sk-test" <<<"$(dump)" && fail "the key's value shows on screen"
# The keyboard may still be up: leave takes it down first.
leave "Providers' keys Hermes uses"
wait_for 'text="API keys"' 15
return 0
}

STEPS+=("Voice setup: GPT-Live for calls with its key, one change saved with biometrics")
step_36() {
scroll_to "Voice"
tap "Voice"
wait_for 'text="How should calls with Hermes run?"' 30
# Picking GPT-Live opens its own voice and key, and nothing of the other engines'.
tap "GPT-Live"
wait_for 'text="Needs a key"' 15
# Its key field comes after its voices.
scroll_to "OpenAI, for voice"
grep -qF "Grok's voice" <<<"$(dump)" && fail "another engine's settings show"
tap "OpenAI, for voice"
# A password field shows dots, so type_text can't check it: the fingerprint does.
sleep 1
adb shell input text "sk-test"
wait_for "Fingerprint f3ab-f2a6" 15
tap "Next"
wait_for 'text="What turns your speech into text?"' 15
wait_for "GPT-Live hears and speaks for itself" 10
tap "Next"
wait_for 'text="What should Hermes sound like?"' 15
# Edge's saved voice, played by Hermes before anything is saved; then stopped.
tap "Hear en-US-AriaNeural"
wait_for 'text="Stop"' 30
tap "Stop"
wait_for 'text="Hear en-US-AriaNeural"' 10
tap "Review"
wait_for 'text="Ready to save?"' 15
wait_for "New key, fingerprint f3ab-f2a6" 10
tap "Save 2 changes"
# The biometric prompt covers the button, so touch until the setup ends on what it did.
confirm_until "the new key from its next restart" 60
tap "Done"
wait_for 'text="Voice"' 15
# Opened again, it reads back Hermes' saved values: GPT-Live picked, with its key set.
tap "Voice"
wait_for 'text="How should calls with Hermes run?"' 30
scroll_to "OpenAI, for voice is set"
wait_for 'text="f3ab-f2a6"' 10
leave "How Hermes talks and listens"
wait_for 'text="Voice"' 15
return 0
}

STEPS+=("Seven taps on the app's version turn on developer options, with the turtle gallery")
step_37() {
scroll_to "App"
for _ in $(seq 7); do tap "App"; sleep 0.3; done
scroll_to "Developer options"
tap "Developer options"
wait_for 'text="Turtle gallery"' 15
tap "Turtle gallery"
wait_for 'text="Every animation the turtle plays"' 15
wait_for 'text="Worried"' 15
adb shell input keyevent KEYCODE_BACK
wait_for 'text="Turn off developer options"' 15
tap "Turn off developer options"
sleep 2
scroll_to "App"
grep -qF 'text="Developer options"' <<<"$(dump)" && fail "developer options stayed on after turning them off"
return 0
}

STEPS+=("Unpairing asks twice, and backing out keeps the phone paired")
step_38() {
scroll_to "Unpair this phone"
tap "Unpair this phone"
wait_for 'text="Unpair this phone?"' 10
tap "Continue"
wait_for 'text="Type unpair to confirm"' 10
# Unpair does nothing until the word is typed: tapping it leaves the dialog open.
tap "Unpair"
sleep 1
grep -qF 'text="Type unpair to confirm"' <<<"$(dump)" || fail "Unpair worked without typing unpair"
tap "Keep paired"
sleep 1
grep -qF 'Type unpair to confirm' <<<"$(dump)" && fail "the confirmation stayed open"
grep -qF 'text="Unpair this phone"' <<<"$(dump)" || fail "backing out of unpairing left Settings"
return 0
}

STEPS+=("Activity: what this phone did")
step_39() {
sleep 2
scroll_to "What your phones approved, changed and installed."
tap "What your phones approved, changed and installed."
# How Hermes asks heads the log: the fake's per-tool rules, strictest first.
wait_for 'text="How Hermes asks"' 30
wait_for 'text="send_message(target=telegram:*)"' 15
scroll_to "Added an MCP server"
wait_for "Changed Hermes" 15
wait_for "This phone" 15
adb shell input keyevent KEYCODE_BACK
return 0
}

STEPS+=("Hermes on this phone: it asks, biometrics allow it, and the bundled bash runs the command")
step_40() {
sleep 2
# This phone's section sits near the top of Settings; Activity left it scrolled to the end.
for _ in 1 2 3 4; do adb shell input swipe 540 700 540 1900 150; done
scroll_to "Hermes on this phone"
tap "Hermes on this phone"
wait_for "Ask each time" 15
tap "Ask each time"
wait_for 'content-desc="Chosen"' 15
adb shell input keyevent KEYCODE_BACK
sleep 2
tap "Threads"
wait_for 'text="Search threads"' 30
tap "Plan the garden"
wait_for "Message Hermes" 30
tap "Message Hermes"
type_text "7741%s/phone%secho%sphone-7741"
hide_keyboard
tap "Send"
wait_for "Hermes wants to use this phone" 60
wait_for "echo phone-" 15
tap "Allow once"
deadline=$((SECONDS + 60))
until grep -qF "Your phone said: phone-7741" <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the phone didn't run Hermes' command"
  adb emu finger touch 1 >/dev/null 2>&1 || true
  sleep 2
done
return 0
}

STEPS+=("Hermes asks where you are: the phone says why, and shares only after biometrics")
step_41() {
fake_location
hide_keyboard
wait_for "Message Hermes" 30
tap "Message Hermes"
type_text "7742%s/where%sTo%sfind%scoffee%snearby"
hide_keyboard
tap "Send"
wait_for "Hermes wants to know where you are" 60
wait_for "To find coffee nearby" 15
tap "Share my location"
deadline=$((SECONDS + 60))
until grep -qF "You're at 37.4220, -122.0840" <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the phone didn't share its location"
  adb emu finger touch 1 >/dev/null 2>&1 || true
  sleep 2
done
# No is an answer too, and Hermes hears it.
tap "Message Hermes"
type_text "7743%s/where%sAgain"
hide_keyboard
tap "Send"
wait_for "Hermes wants to know where you are" 60
tap "Don't share"
wait_for "Your phone didn't share it: The user didn't share their location." 30
return 0
}

STEPS+=("Hermes sets an alarm in the Clock app, after biometrics")
step_42() {
hide_keyboard
wait_for "Message Hermes" 30
tap "Message Hermes"
type_text "7801%s/alarm%s7%s45%sWake%sup"
hide_keyboard
tap "Send"
wait_for "Hermes wants to set an alarm for 07:45" 60
tap "Set the alarm"
confirm_until "Phone alarm:" 60
grep -qF "clock" <<<"$(dump)" || fail "the alarm wasn't set in the Clock app"
return 0
}

STEPS+=("Hermes reads the calendar and adds an event to it")
step_43() {
adb shell pm grant "$package" android.permission.READ_CALENDAR
adb shell pm grant "$package" android.permission.WRITE_CALENDAR
# The emulator has no calendar: a local one, as a sync adapter may make it.
if ! grep -q "_id=" <<<"$(adb shell content query --uri content://com.android.calendar/calendars --projection _id)"; then
  adb shell "content insert --uri 'content://com.android.calendar/calendars?caller_is_syncadapter=true&account_name=e2e&account_type=LOCAL' --bind account_name:s:e2e --bind account_type:s:LOCAL --bind name:s:E2E --bind calendar_displayName:s:E2E --bind calendar_access_level:i:700 --bind ownerAccount:s:e2e --bind visible:i:1 --bind sync_events:i:1 --bind isPrimary:i:1"
fi
local cal at
cal=$(adb shell content query --uri content://com.android.calendar/calendars --projection _id | grep -o "_id=[0-9]*" | head -1 | cut -d= -f2)
# 20 hours from now on the phone's clock: inside the two days /calendar reads.
at=$(( ($(adb shell date +%s | tr -d '\r') + 72000) * 1000 ))
adb shell content insert --uri content://com.android.calendar/events --bind calendar_id:i:"$cal" --bind title:s:Standup7802 \
  --bind dtstart:l:"$at" --bind dtend:l:$((at + 1800000)) --bind eventTimezone:s:UTC
hide_keyboard
wait_for "Message Hermes" 30
tap "Message Hermes"
type_text "7802%s/calendar"
hide_keyboard
tap "Send"
wait_for "Hermes wants to read your calendar" 60
tap "Let Hermes read it"
confirm_until "Standup7802" 60
tap "Message Hermes"
type_text "7803%s/addevent%sDentist7803"
hide_keyboard
tap "Send"
wait_for "to your calendar" 60
tap "Add it"
confirm_until "Phone add_calendar_event:" 60
grep -q "title=Dentist7803" <<<"$(adb shell content query --uri content://com.android.calendar/events --projection title)" ||
  fail "the event isn't in the calendar"
return 0
}

STEPS+=("Hermes asks for a photo, and gets the one picked")
step_44() {
# A picture in the gallery: the screen as it is.
adb shell screencap -p /sdcard/Pictures/e2e-photo.png
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/e2e-photo.png >/dev/null
sleep 2
hide_keyboard
wait_for "Message Hermes" 30
tap "Message Hermes"
type_text "7804%s/photo%sYour%splant"
hide_keyboard
tap "Send"
wait_for "Hermes wants a photo" 60
tap "Choose a photo"
# The system's photo picker: the newest picture is first.
local deadline=$((SECONDS + 30)) bounds
until bounds=$(dump | grep -o '<node[^>]*content-desc="Photo[^"]*"[^>]*>' | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ') && [ -n "$bounds" ]; do
  ((SECONDS < deadline)) || fail "the photo picker showed no photo"
  sleep 1
done
# shellcheck disable=SC2086 # split into the four coordinates
set -- $bounds
adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
wait_for "Got a photo: image/jpeg" 60
return 0
}

STEPS+=("A routine's ask reaches the phone with the app closed")
step_45() {
adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
# Allowed to display over other apps, a routine's alarm opens the Clock app as Tasker does.
adb shell appops set "$package" SYSTEM_ALERT_WINDOW allow
hide_keyboard
wait_for "Message Hermes" 30
tap "Message Hermes"
type_text "7805%s/later%s/alarm%s6%s30%sLater7805"
hide_keyboard
tap "Send"
wait_for "Left for the phone: ask" 60
local id
id=$(dump | grep -o "Left for the phone: ask [0-9a-f]\{16\}" | head -1 | grep -o "[0-9a-f]\{16\}$")
[ -n "$id" ] || fail "no ask id in the thread"
adb shell input keyevent KEYCODE_HOME
sleep 2
# What the bridge pushes; the emulator has no push service to bring it.
adb shell am broadcast -n "$package/io.github.rashkash103.hermes.e2e.TestPushReceiver" \
  --es payload "'{\"v\":1,\"kind\":\"phone\",\"id\":\"phone:$id\",\"request_id\":\"$id\"}'" >/dev/null
adb shell cmd statusbar expand-notifications
wait_for "Hermes wants to set an alarm for 06:30" 60
tap "Allow"
adb shell cmd statusbar collapse
adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
wait_for "Phone alarm:" 90
grep -qF "clock" <<<"$(dump)" || fail "the routine's alarm wasn't set in the Clock app"
return 0
}

STEPS+=("Hermes runs a Tasker task you allowed, and gets its answer")
step_46() {
go_to settings
sleep 2
for _ in 1 2 3 4; do adb shell input swipe 540 700 540 1900 150; done
scroll_to "Hermes on this phone"
tap "Hermes on this phone"
wait_for "What only the phone has" 15
scroll_until "Task name, exactly as in Tasker"
tap "Task name, exactly as in Tasker"
type_text "Lights"
hide_keyboard
scroll_until "What it does, and its inputs"
tap "What it does, and its inputs"
type_text "Lights%sin%sa%sroom.%sInput:%sroom"
hide_keyboard
scroll_until "Let Hermes run it"
tap "Let Hermes run it"
wait_for 'text="Lights"' 15
wait_for 'text="Lights in a room. Input: room"' 15
adb shell input keyevent KEYCODE_BACK
sleep 2
tap "Threads"
wait_for 'text="Search threads"' 30
tap "Plan the garden"
wait_for "Message Hermes" 30
# Listing the allowed tasks doesn't ask.
tap "Message Hermes"
type_text "7806%s/taskertasks"
hide_keyboard
tap "Send"
wait_for "Lights in a room" 60
tap "Message Hermes"
type_text "7807%s/tasker%sLights%sroom=hall"
hide_keyboard
tap "Send"
wait_for "in Tasker" 60
wait_for "room: hall" 15
tap "Run it"
# The stand-in runs it as a task ending in Answer Hermes would.
confirm_until "Lights ran with" 60
return 0
}

STEPS+=("Tasker's Message Hermes sends a message and hands the task Hermes' reply")
step_47() {
adb logcat -c
adb shell am start -n io.github.rashkash103.faketasker/.Host --es edit Message >/dev/null
wait_for "Wait for the reply" 30
tap "Message"
type_text "7808%sfrom%sTasker%s%fake"
hide_keyboard
wait_for 'text="Plan the garden"' 30
tap "Plan the garden"
tap "Save"
local deadline=$((SECONDS + 15))
until grep -q "faketasker: set up: Plan the garden" <<<"$(adb logcat -d -s faketasker)"; do
  ((SECONDS < deadline)) || fail "Tasker didn't get the action's setup"
  sleep 1
done
adb shell am start -n io.github.rashkash103.faketasker/.Host --es fire 1 --es with hello >/dev/null
deadline=$((SECONDS + 90))
until grep -q "faketasker: done -1 .*%hermes_status=complete" <<<"$(adb logcat -d -s faketasker)"; do
  ((SECONDS < deadline)) || { adb logcat -d -s faketasker | tail -5 >&2; fail "Tasker didn't get Hermes' reply"; }
  sleep 2
done
grep -q "%hermes_reply=." <<<"$(adb logcat -d -s faketasker)" || fail "the reply was empty"
# The message is in the thread, Tasker's variable filled in.
adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
wait_for "7808 from Tasker hello" 30
return 0
}

STEPS+=("A temporary thread: marked before it starts, gone once left")
step_48() {
# From a thread, its top bar's new-thread button: the list's floating one is missing from the
# screen's dump while it animates in.
go_to thread
tap "New thread"
wait_for "What should Hermes do?" 30
tap "Make this thread temporary"
wait_for "Temporary thread" 30
wait_for "it's deleted, here and in Hermes" 15
tap "Message Hermes"
type_text "7809"
tap "Send"
wait_for "You said: 7809" 60
# Back to the list, by however many screens: leaving the thread is what ends it.
go_to list
# Deleted in Hermes (the fake's end_temporary), and listed nowhere: not in Recent, not found by search.
sleep 3
grep -qF 'text="7809"' <<<"$(dump)" && fail "the temporary thread is still listed"
tap "Search threads"
type_text "7809"
sleep 3
grep -qF 'You said: 7809' <<<"$(dump)" && fail "search still finds the temporary thread"
hide_keyboard
# The search cleared, so the next step finds the list as it was.
tap "Clear search"
wait_for 'text="Search threads"' 15
hide_keyboard
return 0
}

STEPS+=("A temporary thread from the launcher's shortcut")
step_49() {
# What the long-press shortcut and the widget's button send: a new thread, temporary at once.
adb shell am start -a io.github.rashkash103.hermes.action.NEW_TEMPORARY_THREAD -n "$package/io.github.rashkash103.hermes.MainActivity" >/dev/null
wait_for "Temporary thread" 30
wait_for "it's deleted, here and in Hermes" 15
go_to list
return 0
}

STEPS+=("A call from Threads, in a new thread")
step_50() {
adb shell pm grant "$package" android.permission.RECORD_AUDIO
wait_for 'content-desc="Call Hermes"' 30
tap "Call Hermes"
wait_for 'text="Listening"' 30
tap "Hang up"
wait_for 'text="Call ended"' 15
tap "Close"
# The call's thread is a new one, left open behind it.
wait_for "What should Hermes do?" 15
go_to list
return 0
}

STEPS+=("A pull request linked in a reply, as a card, and Hermes' desktop watched from its tool")
step_51() {
# From the thread list, where the call before it left off.
tap "Plan the garden"
wait_for "Message Hermes" 30
tap "Message Hermes"
type_text "7741%s/pullreq%s/desktop"
tap "Send"
wait_for "I opened https://github.com/example/garden/pull/26" 60
hide_keyboard
# The link's card, read through the plugin: its title, state and checks.
scroll_to "Plant peas in March"
wait_for "1 of 4 checks running" 15
wait_for 'example/garden #26' 5
# The desktop tool's card offers to watch, and Watch opens the Desktop screen: watching only.
scroll_to "On Hermes' desktop"
tap "Watch"
wait_for "Watching only" 30
adb shell input keyevent KEYCODE_BACK
wait_for "Message Hermes" 15
go_to list
return 0
}

STEPS+=("A routine run's notification opens the routine at that run")
step_52() {
# As tapping a run's notification does: the morning brief's newest run (the fake names it as
# Hermes' legacy run ids do). It opens on a page of its own over its routine, not in a thread of instructions.
adb shell am start -a io.github.rashkash103.hermes.OPEN_THREAD --es session_id cron_a1b2c3_2 \
  -n "$package/io.github.rashkash103.hermes.MainActivity" >/dev/null
wait_for "Open the run's thread" 30
wait_for "Clear skies" 15
grep -qF "stay silent if there" <<<"$(dump)" && fail "the run opened in a thread of its instructions"
# A page of its own, over the routine: See all runs closes it onto the routine's timeline.
tap "See all runs"
wait_for "nothing new" 15
grep -qF "Open the run's thread" <<<"$(dump)" && fail "the run's page stayed open"
# Back goes to the routines; then the thread list.
adb shell input keyevent KEYCODE_BACK
wait_for 'text="Library"' 15
go_to list
return 0
}

STEPS+=("A model endpoint, added with biometrics, and its models in a thread's picker")
step_53() {
go_to settings
scroll_to "Model endpoints"
tap "Model endpoints"
# The endpoint set up on Hermes' side shows, but only to read.
wait_for "Set up on Hermes' side" 30
wait_for "https://llm.example.com/v1" 15
tap "Add an endpoint"
wait_for 'text="Address"' 15
tap "Address"
type_text "https://ai.example.org/v1"
# The name follows the host.
wait_for 'text="ai-example"' 15
# A price for its models, which the endpoint doesn't give, below the fold of the sheet with Save.
hide_keyboard
scroll_to "Input price"
tap "Input price"
type_text "0.5"
tap "Output price"
type_text "1.5"
hide_keyboard
scroll_to "Save"
tap "Save"
# Hermes asks the endpoint for its models as it saves it.
confirm_until "It lists 1 model, now in the picker"
wait_for "Models from the endpoint · no key" 15
wait_for "Added from your phone" 15
leave "Models beyond Hermes' own providers"
# A thread's picker has them without a refresh, at the price typed.
go_to thread
tap "Change model"
wait_for "Model for this thread" 15
wait_for 'text="ai-example-chat"' 30
wait_for '$0.50 in · $1.50 out' 30
# Asking again keeps them.
tap "Ask for models again"
wait_for 'text="ai-example-chat"' 30
tap "ai-example-chat"
# The picker closes on a pick, and the thread's pill names the endpoint's model.
deadline=$((SECONDS + 15))
until ! grep -qF "Model for this thread" <<<"$(dump)"; do
  ((SECONDS < deadline)) || fail "the picker stayed open after a pick"
  sleep 1
done
wait_for 'text="ai-example-chat"' 15
go_to list
return 0
}

# Where a step starts when run without the one before it (E2E_ONLY): the thread list, the "Plan
# the garden" thread, the Library or Settings tab, the Plugins & MCP page; or "prev", when it
# needs what the step before did, which then runs too.
start_of() {
  case $1 in
    "A message and its streamed reply"* | "A picture shared in"* | "Ask Hermes about"* | "A routine's runs as"* | "A routine's whole"* | \
      "Search finds"* | "Archive a thread"* | "Hide a thread"* | "Rename a thread"* | "Mark a thread unread"* | \
      "The Library tab: a dashboard Hermes kept"* | "A call from Threads"* | "A routine run's notification"* | "A pull request linked"*) echo list ;;
    "A thread opened again"* | "A dashboard in the Library"* | "A place for an arrival"* | "Runs stay out"* | \
      "A plugin from Hermes' catalog"* | "Searching what's installed"* | "A plugin's key"*) echo prev ;;
    "A picture made"*) echo library ;;
    "Sign Hermes in to an OAuth"* | "An MCP server, added"*) echo extensions ;;
    "Hermes' usage"* | "Hermes' kanban"* | "Hermes' desktop"* | "Hermes' soul"* | "An API key"* | "Voice setup"* | \
      "Seven taps"* | "Unpairing asks"* | "Activity:"* | "Hermes on this phone"* | "Memory to review"* | \
      "Hermes runs a Tasker task"* | "A model endpoint"*) echo settings ;;
    *) echo thread ;;
  esac
}

# A step that needs another's data, not just its screen: that step (a pattern over titles) runs too.
needs_of() {
  case $1 in
    "The Library tab: a dashboard Hermes kept"*) echo "^A live dashboard" ;;
    "Activity:"*) echo "^An MCP server, added|^Hermes' soul" ;;
    "Search finds"*) echo "^A thread opened again" ;;
  esac
}

# Goes back to where the tabs show, then to the start $1 names.
go_to() {
  local screen
  hide_keyboard
  for _ in $(seq 8); do
    screen=$(dump)
    grep -qF 'text="Library"' <<<"$screen" && grep -qF 'text="Settings"' <<<"$screen" && break
    adb shell input keyevent KEYCODE_BACK
    sleep 1
  done
  case $1 in
    list | thread) tap "Threads" && wait_for 'text="Search threads"' 30 ;;
    library) tap "Library" && wait_for 'text="Make a picture"' 30 ;;
    settings | extensions)
      tap "Settings"
      # Settings keeps its scroll position: back to the top, where scroll_to starts.
      for _ in 1 2 3; do adb shell input swipe 540 700 540 1900 150; done
      wait_for 'text="Appearance"' 15
      ;;
  esac
  case $1 in
    thread) tap "Plan the garden" && wait_for "Message Hermes" 30 ;;
    extensions) scroll_to "Plugins &amp; MCP" && tap "Plugins &amp; MCP" && wait_for "41 tools" 30 ;;
  esac
}

# E2E_ONLY, a pattern (grep -iE) over the steps' titles, runs only those, each from its start, after
# the setup; a step that needs the one before brings it along. Unset, every step runs in order.
only=${E2E_ONLY:-}
picked=()
# Picks step $1, with the steps it needs.
pick() {
  local j=$1 need k
  while :; do
    [ "${picked[j]:-}" = 1 ] && return 0
    picked[j]=1
    need=$(needs_of "${STEPS[j]}")
    if [ -n "$need" ]; then
      for k in "${!STEPS[@]}"; do grep -qE -- "$need" <<<"${STEPS[k]}" && pick "$k"; done
    fi
    ((j > 0)) && [ "$(start_of "${STEPS[j]}")" = prev ] || return 0
    j=$((j - 1))
  done
}
for i in "${!STEPS[@]}"; do
  [ -z "$only" ] && picked[i]=1 && continue
  grep -qiE -- "$only" <<<"${STEPS[i]}" || continue
  pick "$i"
done
[ ${#picked[@]} -gt 0 ] || fail "E2E_ONLY=\"$only\" matches no step"
last=-2
for i in "${!STEPS[@]}"; do
  [ "${picked[i]:-}" = 1 ] || continue
  echo "== ${STEPS[i]}"
  if [ -n "$only" ] && ((last != i - 1)); then go_to "$(start_of "${STEPS[i]}")"; fi
  "step_$i"
  last=$i
done

echo "PASS"
