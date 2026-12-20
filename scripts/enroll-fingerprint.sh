#!/usr/bin/env bash
# Sets a PIN (1111) and enrolls fingerprint 1 on an Android emulator, for tests that need strong
# biometrics (the app's approval key). Drives Settings through uiautomator, so it needs a
# booted emulator with the screen on; set ANDROID_SERIAL to pick one. Then authenticate with
#   adb emu finger touch 1
set -euo pipefail

dump() { adb exec-out uiautomator dump /dev/tty 2>/dev/null || true; }

# Taps the first node whose text matches (case-insensitive); returns 1 if none is on screen.
tap_text() {
  local bounds
  bounds=$(dump | grep -io "<node[^>]*text=\"$1\"[^>]*>" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ') || true
  [ -n "$bounds" ] || return 1
  set -- $bounds
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
}

enrolled() { adb shell dumpsys fingerprint | grep -q '"count":[1-9]'; }

if enrolled; then echo "A fingerprint is already enrolled."; exit 0; fi

adb shell locksettings set-pin 1111 >/dev/null 2>&1 || true
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell am start -a android.settings.FINGERPRINT_ENROLL >/dev/null
sleep 4
if dump | grep -qi 'PIN'; then
  adb shell input text 1111
  adb shell input keyevent KEYCODE_ENTER
  sleep 4
fi

for _ in $(seq 1 60); do
  if enrolled; then
    tap_text "Done" || true
    echo "Fingerprint 1 enrolled."
    exit 0
  fi
  # Through the intro ("More" until "I agree"), then touch the sensor until enrollment ends.
  tap_text "I agree" || tap_text "More" || tap_text "Start" || tap_text "Next" || adb emu finger touch 1
  sleep 1.5
done
echo "Couldn't enroll a fingerprint; the screen shows:" >&2
dump | grep -o 'text="[^"]\+"' >&2
exit 1
