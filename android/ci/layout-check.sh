#!/usr/bin/env bash
# Layout check on a phone emulator, run at three screen setups: S25 default (1080x2340, density 450),
# the owner's S25 as set (1440x3120, density 680, font 0.9; read 2026-11-28) and that with a large
# font (1.3). Opens the crowded demo screens and fails if a main button is off the screen, a button
# label wraps onto two lines, tiles side by side don't keep their titles level, or (Labs screen) the
# top bar's name, Labs, Update and version aren't each one line on one row.
# Regression scenarios from the owner's S25, 2026-11-28: with Labs on, a Ventoy drive and the
# downloads note showing, "Install Ventoy" was pushed off the screen; "Copy to drive" wrapped
# and spilled out of its button; CachyOS's title sat lower than its neighbours'.
# The Labs page (labs-tools) is checked as opened and at each step of scrolling to its end.
# Regression scenario from the owner's S25, 2026-11-29: FAT32 was nowhere to be found from Format
# drive. Its confirm screen is checked as opened (exFAT chosen, all four formats offered, a file
# can be chosen), again after tapping FAT32 (a file can still be chosen), and with a file picked.
#
# Usage: android/ci/layout-check.sh <emulator serial> <app-debug.apk>
set -u
S=${1:?emulator serial}
APK=${2:?path to app-debug.apk}
PKG=io.github.ravenor907.handheldforge
CHECK=$(dirname "$0")/layout_check.py
adb -s "$S" install -r "$APK" >/dev/null || exit 1
fail=0
for profile in "1080x2340 450 1.0" "1440x3120 680 0.9" "1440x3120 680 1.3"; do
set -- $profile
adb -s "$S" shell wm size "$1"
adb -s "$S" shell wm density "$2"
adb -s "$S" shell settings put system font_scale "$3"
echo "Screen $1, density $2, font $3"
# demo:main button label
for pair in "crowded:Install Ventoy" "labs:Create boot drive" "storage:Create boot drive" "choose:Create boot drive" \
            "ventoy:Install Ventoy" "file:Write to drive" "import-one:Copy to drive" "import:Copy 2 to drive" \
            "labs-tools:Back" "confirm-format:Erase and format" "confirm-format-fat32:Erase and format"; do
  demo=${pair%%:*}
  label=${pair#*:}
  adb -s "$S" shell am force-stop $PKG
  adb -s "$S" shell am start -W -n $PKG/.MainActivity --es demo "$demo" >/dev/null
  # The Labs page's button shows before the page's content does, so wait for the content.
  want=$label
  [ "$demo" = labs-tools ] && want=Settings
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    adb -s "$S" shell uiautomator dump /sdcard/hf-ui.xml >/dev/null 2>&1
    adb -s "$S" shell cat /sdcard/hf-ui.xml > /tmp/hf-ui.xml
    grep -q "text=\"$want\"" /tmp/hf-ui.xml && break
    sleep 1
  done
  size=$1
  dens=$2
  font=$3
  # The Labs page is scrolled to its end a short step at a time, with a dump after each step.
  steps=()
  # On Format drive's screen, tap FAT32 and dump again: no file is picked yet.
  # At a large font its file row starts below the fold: scroll once first, keep that dump.
  if [ "$demo" = confirm-format ]; then
    seen=/tmp/hf-ui.xml
    scrolled=()
    if ! grep -q 'text="Choose file"' /tmp/hf-ui.xml; then
      adb -s "$S" shell input swipe $((${1%x*} / 2)) $((${1#*x} * 65 / 100)) $((${1%x*} / 2)) $((${1#*x} * 40 / 100)) 600
      sleep 1
      rm -f /tmp/hf-ui-s.xml
      adb -s "$S" shell rm -f /sdcard/hf-ui.xml
      adb -s "$S" shell uiautomator dump /sdcard/hf-ui.xml >/dev/null 2>&1
      adb -s "$S" shell cat /sdcard/hf-ui.xml > /tmp/hf-ui-s.xml
      if grep -q '</hierarchy>' /tmp/hf-ui-s.xml; then
        seen=/tmp/hf-ui-s.xml
        scrolled=(/tmp/hf-ui-s.xml)
      fi
    fi
    at=$(python3 -I "$CHECK" --center "$seen" FAT32)
    if [ -n "$at" ]; then
      adb -s "$S" shell input tap $at
      sleep 1
      rm -f /tmp/hf-ui-1.xml
      adb -s "$S" shell rm -f /sdcard/hf-ui.xml
      adb -s "$S" shell uiautomator dump /sdcard/hf-ui.xml >/dev/null 2>&1
      adb -s "$S" shell cat /sdcard/hf-ui.xml > /tmp/hf-ui-1.xml
      if grep -q '</hierarchy>' /tmp/hf-ui-1.xml; then
        steps+=(/tmp/hf-ui-1.xml "${scrolled[@]}")
      else
        echo "Layout check: FAILED, no screen dump arrived for $demo after tapping FAT32"
        fail=1
      fi
    fi
  fi
  if [ "$demo" = labs-tools ]; then
    w=${size%x*}
    h=${size#*x}
    last=/tmp/hf-ui.xml
    for i in 1 2 3 4 5 6 7 8 9 10; do
      adb -s "$S" shell input swipe $((w / 2)) $((h * 65 / 100)) $((w / 2)) $((h * 40 / 100)) 600
      sleep 1
      # Both copies go first, so a dump that fails can't pass an old one off as the new screen.
      rm -f /tmp/hf-ui-$i.xml
      adb -s "$S" shell rm -f /sdcard/hf-ui.xml
      adb -s "$S" shell uiautomator dump /sdcard/hf-ui.xml >/dev/null 2>&1
      adb -s "$S" shell cat /sdcard/hf-ui.xml > /tmp/hf-ui-$i.xml
      if ! grep -q '</hierarchy>' /tmp/hf-ui-$i.xml; then
        echo "Layout check: FAILED, no screen dump arrived for $demo after scrolling"
        fail=1
        break
      fi
      cmp -s "$last" /tmp/hf-ui-$i.xml && break
      last=/tmp/hf-ui-$i.xml
      steps+=("$last")
    done
  fi
  python3 -I "$CHECK" /tmp/hf-ui.xml "$demo" "$label" "$size" "$dens" "$font" "${steps[@]}" || fail=1
done
done
adb -s "$S" shell wm size reset
adb -s "$S" shell wm density reset
adb -s "$S" shell settings put system font_scale 1.0
rm -f /tmp/hf-ui.xml /tmp/hf-ui-[0-9]*.xml
adb -s "$S" shell am force-stop $PKG
[ $fail = 0 ] && echo "Layout check: all screens pass" || echo "Layout check: FAILED"
exit $fail
