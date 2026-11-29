#!/bin/bash
# One piece's last steps in one go: rebase on main, debug build, layout check on the hf-s25 emulator
# (port 5600), and only on a pass the landing job (tools/land.sh: full check, then merge). Waits for it.
# Usage: tools/land-layout.sh <piece>   Log it: > ~/.cache/handheld-forge/layout-<piece>.out 2>&1
set -uo pipefail
unset LISTEN_FDS LISTEN_PID LISTEN_FDNAMES LISTEN_PIDFDID
piece=${1:?piece}
R=$HOME/Projects/Handheld-Forge
W=$R-wt/$piece
B=/tmp/handheld-forge-build/$piece-layout
E=emulator-5600
echo "start $(date +%H:%M:%S)"
[ -z "$(git -C "$W" status --porcelain)" ] || { echo "worktree not clean"; git -C "$W" status --short; exit 1; }
git -C "$W" rebase -q main || { echo "REBASE FAILED"; git -C "$W" status --short; exit 1; }
tip=$(git -C "$W" rev-parse HEAD)
echo "rebased, tip $tip"
mkdir -p "$B"
echo 'allprojects { layout.buildDirectory.set(new File("'$B'/out/${project.name}")) }' > "$B/ram.gradle"
distrobox enter dev -- bash -c "cd $W/android && ANDROID_HOME=\$HOME/Android/Sdk ./gradlew --no-daemon -q --max-workers=8 -I $B/ram.gradle --project-cache-dir $B/cache -Pkotlin.project.persistent.dir=$B/kotlin :app:assembleDebug" \
  || { echo "BUILD FAILED"; exit 1; }
apk=$B/out/app/outputs/apk/debug/app-debug.apk
[ -f "$apk" ] || { echo "no apk at $apk"; exit 1; }
echo "built $(date +%H:%M:%S)"
if adb devices | grep -q "^$E"; then echo "an emulator is already on port 5600; not starting a second one"; exit 1; fi
"$HOME/ci/android-sdk/emulator/emulator" -avd hf-s25 -port 5600 -no-window -no-audio -no-snapshot-save -gpu swiftshader_indirect > "$B/emu.log" 2>&1 &
timeout 120 adb -s $E wait-for-device || { echo "EMULATOR did not come up"; tail -5 "$B/emu.log"; exit 1; }
n=0
until [ "$(adb -s $E shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
  n=$((n + 1)); [ $n -gt 120 ] && { echo "EMULATOR did not finish starting"; adb -s $E emu kill; exit 1; }
  sleep 2
done
sleep 8
echo "emulator up $(date +%H:%M:%S)"
"$W/android/ci/layout-check.sh" $E "$apk" > "$B/layout.log" 2>&1
rc=$?
adb -s $E emu kill > /dev/null 2>&1
grep -E "FAIL|Layout check" "$B/layout.log" | head -20
echo "layout check exit $rc $(date +%H:%M:%S)"
[ $rc = 0 ] || exit 1
[ "$(git -C "$W" rev-parse HEAD)" = "$tip" ] && [ -z "$(git -C "$W" status --porcelain)" ] || { echo "worktree changed during the check"; git -C "$W" status --short; exit 1; }
cp "$apk" "$HOME/.cache/handheld-forge/$piece-debug-$tip.apk"
rm -rf "$B"
systemd-run --user --unit="hf-land-$piece" --collect --property=WorkingDirectory="$R" \
  bash -c "tools/land.sh $piece > \$HOME/.cache/handheld-forge/land-$piece.out 2>&1"
sleep 5
while systemctl --user is-active -q "hf-land-$piece"; do sleep 15; done
echo "landing ended $(date +%H:%M:%S)"
tail -n 8 "$HOME/.cache/handheld-forge/land-$piece.out"
git -C "$R" log --oneline -1 | cut -c1-90
