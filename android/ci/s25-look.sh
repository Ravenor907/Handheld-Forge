#!/usr/bin/env bash
# One short look at the start screen on the owner's Galaxy S25, in one go (about 15 s on screen):
# installs the app, opens it, reads the screen once and hands the phone back to the app that was in front.
# Passes when, with Labs on, Batocera and SystemRescue both show, the main button is fully on the screen
# on one line, and the system tiles keep their titles level (the same rules as layout-check.sh).
# If Labs is off on the phone, the app is opened once more with its built-in Labs demo screen instead;
# the owner's settings are never changed.
# Every run needs the owner's yes first (their everyday phone). Stops at once if they take the phone.
#
# Usage: android/ci/s25-look.sh <app-debug.apk> [folder for the screenshot and screen dump]
set -u
APK=${1:?path to app-debug.apk}
OUT=${2:-/tmp/handheld-forge-build/s25}
PKG=io.github.ravenor907.handheldforge
CHECK=$(dirname "$0")/layout_check.py
H=s25-hands-off
S=$(adb devices | awk '/R3CY30PZPCP/{print $1; exit}')
[ -n "$S" ] || { echo "RESULT: stopped, the S25 is not reachable"; exit 2; }
mkdir -p "$OUT"
sh() { adb -s "$S" shell "$@"; }
focus() { sh dumpsys window | grep -m1 mCurrentFocus | tr -d '\r'; }
now() { date +%H:%M:%S; }

# Behind the scenes: install, and see that the phone is open and which app is in front.
echo "$(now) installing"
adb -s "$S" install -r "$APK" >/dev/null || { echo "RESULT: stopped, the install failed"; exit 2; }
ver=$(sh dumpsys package $PKG | grep -m1 versionName | tr -d ' \r')
echo "$(now) installed: $ver"
if sh dumpsys window | grep -q 'isKeyguardShowing=true'; then
  echo "RESULT: stopped before the screen, the phone is locked ($ver is installed)"; exit 3
fi
before=$(focus)
back_to=$(echo "$before" | grep -oE '[A-Za-z0-9_.]+/[A-Za-z0-9_.]+' | head -1)
size=$(sh wm size | tr -d '\r' | awk 'END{print $NF}')
dens=$(sh wm density | tr -d '\r' | awk 'END{print $NF}')

echo "$(now) in front before: ${back_to:-nothing found}"
guard=
demo_used=0
finish() {
  [ -n "$guard" ] && kill "$guard" 2>/dev/null
  # Hand back to the app that was in front, but only while ours still is (never over the owner's choice).
  if ! $H released >/dev/null && focus | grep -q "$PKG" && [ -n "$back_to" ] && [ "${back_to%%/*}" != "$PKG" ]; then
    sh am start -W -n "$back_to" >/dev/null 2>&1
  fi
  # The demo screen (made-up drives) is never left behind: once ours is out of sight, close it.
  if [ "$demo_used" = 1 ] && ! focus | grep -q "$PKG"; then sh am force-stop $PKG; fi
  S25_KEEP_SOUND=1 $H off >/dev/null 2>&1
  echo "$(now) RESULT: $1"
  exit "$2"
}
stop_if_taken() {
  $H released >/dev/null && finish "stopped, the owner took the phone back" 4
  focus | grep -q "$PKG" || finish "stopped, another app came to the front" 4
}
look() {  # $1 = file name stem; fills $OUT/$1.xml and $OUT/$1.png
  sh "uiautomator dump /sdcard/hf-ui.xml >/dev/null 2>&1; cat /sdcard/hf-ui.xml; rm -f /sdcard/hf-ui.xml" > "$OUT/$1.xml"
  adb -s "$S" exec-out screencap -p > "$OUT/$1.png"
}

S25_KEEP_SOUND=1 $H on "Claude" "taking one look at Handheld Forge's start screen" 2 || exit 3
$H note "Step 1 of 2: opening Handheld Forge" >/dev/null
sh am start -W -n $PKG/.MainActivity >/dev/null 2>&1
$H guard $PKG >/dev/null 2>&1 &
guard=$!
sleep 1.5
stop_if_taken
$H note "Step 2 of 2: reading the screen" >/dev/null
look s25-start
mode="Labs on"
if ! grep -q 'text="Labs"' "$OUT/s25-start.xml"; then
  mode="Labs is off on the phone, so the Labs demo screen was used"
  stop_if_taken
  demo_used=1
  sh am force-stop $PKG
  sh am start -W -n $PKG/.MainActivity --es demo labs >/dev/null 2>&1
  sleep 1.5
  stop_if_taken
  look s25-start
  # Back to the phone's real screen straight away, so the made-up drives are not left in front.
  stop_if_taken
  sh am force-stop $PKG
  sh am start -W -n $PKG/.MainActivity >/dev/null 2>&1
  demo_used=0
fi
stop_if_taken

label=
for l in "Create boot drive" "Install Ventoy" "Write to drive" "Format drive"; do
  # The last node with this text is the button (a tile can carry the same words higher up).
  if grep -q "text=\"$l\"" "$OUT/s25-start.xml"; then label=$l; fi
  [ "$l" = "Create boot drive" ] && [ -n "$label" ] && break
done
[ -n "$label" ] || finish "FAIL ($mode, $ver): no main button found on the screen" 1
problems=$(python3 -I "$CHECK" "$OUT/s25-start.xml" s25 "$label" "$size" "$dens" | grep FAIL)
for t in Batocera SystemRescue; do
  grep -q "text=\"$t\"" "$OUT/s25-start.xml" || problems="$problems; $t is not on the screen"
done
[ -z "$problems" ] && finish "PASS ($mode, $ver, screen $size at $dens): Batocera and SystemRescue show, \"$label\" is fully on the screen" 0
finish "FAIL ($mode, $ver): $problems" 1
