#!/usr/bin/env bash
# Sets a PIN (1111) and enrolls fingerprint 1 on an Android emulator, for tests that need strong
# biometrics (the app's approval key). Drives Settings through uiautomator, so it needs a
# booted emulator with the screen on; set ANDROID_SERIAL to pick one. Then authenticate with
#   adb emu finger touch 1
set -euo pipefail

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

locked() {
  grep -q 'mDreamingLockscreen=true\|isKeyguardShowing=true\|mShowingLockscreen=true' <<<"$(adb shell dumpsys window 2>/dev/null)"
}

# Keeps the screen on and gets past the lock screen, entering the PIN (1111) if one is set.
unlock() {
  adb shell svc power stayon true >/dev/null 2>&1 || true
  adb shell settings put system screen_off_timeout 1800000 >/dev/null 2>&1 || true
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
  sleep 1
  if locked; then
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

# Taps the first node whose text matches (case-insensitive); returns 1 if none is on screen.
tap_text() {
  local bounds
  bounds=$(dump | grep -io "<node[^>]*text=\"$1\"[^>]*>" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ') || true
  [ -n "$bounds" ] || return 1
  # shellcheck disable=SC2086 # split into the four coordinates
  set -- $bounds
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
}

enrolled() { grep -q '"count":[1-9]' <<<"$(adb shell dumpsys fingerprint)"; }

if enrolled; then echo "A fingerprint is already enrolled."; exit 0; fi

adb shell locksettings set-pin 1111 >/dev/null 2>&1 || true
unlock
wait_for_ui
unlock
adb shell am start -a android.settings.FINGERPRINT_ENROLL >/dev/null
sleep 2

pin_tries=0
detours=0
unlocks=0
waits=0
for _ in $(seq 1 60); do
  if enrolled; then
    tap_text "Done" || true
    echo "Fingerprint 1 enrolled."
    exit 0
  fi
  # A slow emulator can put its lock screen up after the unlock above. The sensor can't open it before
  # a fingerprint is enrolled, so touching it would go on until the tries run out.
  if locked; then
    ((unlocks++ < 4)) || break
    echo "The screen is locked; unlocking it and going back to enrollment." >&2
    unlock
    adb shell am start -a android.settings.FINGERPRINT_ENROLL >/dev/null
    sleep 2
    continue
  fi
  # Settings asks for the PIN first, whenever it gets there (a slow emulator may take a while).
  # The PIN screen is a secure window: it captures black, but uiautomator still reads it.
  if grep -q 'password_entry' <<<"$(dump)"; then
    # Five wrong PINs lock the emulator out, so stop well before that.
    ((pin_tries++ < 3)) || break
    adb shell input text 1111
    adb shell input keyevent KEYCODE_ENTER
    # Wait for the PIN screen to go before looking again, so one entry isn't typed twice.
    for _ in $(seq 1 15); do
      grep -q 'password_entry' <<<"$(dump)" || break
      sleep 1
    done
    continue
  fi
  # Google Play services on the emulator image sometimes puts up its own screens over Settings
  # (a phone-number sign-in, "No accounts found"). Back out of anything that isn't Settings or
  # the system UI, and start enrollment again.
  screen=$(dump)
  # A just-booted emulator can be slow enough that Android asks whether Settings is responding.
  # It is, only slowly: Wait gives it the time. Backing out would start enrollment again in the
  # same stuck Settings.
  if grep -q "isn't responding" <<<"$screen" && grep -q 'text="Wait"' <<<"$screen"; then
    ((waits++ < 6)) || break
    echo "Settings is slow to answer; waiting for it." >&2
    tap_text "Wait" || true
    sleep 5
    continue
  fi
  package=$(grep -o 'package="[^"]*"' <<<"$screen" | head -1 | cut -d'"' -f2) || true
  case "$package" in
    "" | com.android.settings | com.android.systemui) ;;
    *)
      # The launcher means enrollment closed; that costs no retry. Anything else does.
      [[ $package == *launcher* ]] || { ((detours++ < 5)) || break; }
      echo "$package is on screen; going back to enrollment." >&2
      [[ $package == *launcher* ]] || adb shell input keyevent KEYCODE_BACK
      sleep 1
      adb shell am start -a android.settings.FINGERPRINT_ENROLL >/dev/null
      sleep 2
      continue
      ;;
  esac
  # Through the intro ("More" until "I agree"), then touch the sensor until enrollment ends.
  tap_text "I agree" || tap_text "More" || tap_text "Start" || tap_text "Next" || adb emu finger touch 1
  sleep 1.5
done
echo "Couldn't enroll a fingerprint; the screen shows:" >&2
dump | grep -o 'text="[^"]\+"' >&2 || true
if [ -n "${E2E_OUT:-}" ]; then
  mkdir -p "$E2E_OUT"
  adb exec-out screencap -p > "$E2E_OUT/enroll-failure.png" 2>/dev/null || true
  adb logcat -d -t 2000 > "$E2E_OUT/enroll-logcat.txt" 2>/dev/null || true
fi
exit 1
