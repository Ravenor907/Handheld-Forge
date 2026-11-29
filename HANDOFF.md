# Handheld Forge hand-off: read this to take over
**Last updated:** 2026-11-28 22:53.
**Owner:** Ravenor907. Desktop link: ~/Desktop/Handoffs/Handheld-Forge.md.

## Where things stand
Android app and Linux desktop app, version 0.10.0. Branch `battery-5` (local, not merged, not pushed).

Owner's requests, 2026-11-28:
1. Battery minimum 30% to 5%: done on the branch (both apps, tests, docs/details.md).
2. "Every time I install Ventoy I have to unplug and replug the USB to transfer files": not started. Waiting on the owner: phone app or desktop app?
3. "An update button; the app must not need updating to get the latest images": not started.

## Checked
- `python3 -B -m unittest tests.test_preflight`: 6 pass.
- Android `:app:testDebugUnitTest`: 240 run, 1 fails: ParallelBzip2Test.zerosThatExpandHugelyStayWithinTheMemoryGate (OutOfMemoryError, line 26; in code this change doesn't touch; not checked whether main fails too).
- Not run: other desktop tests (pytest and PySide6 not installed on the host), on-device check.
- `python3 -B tests/check_catalog_links.py`: all links good; CachyOS 260628 and Batocera 44-20261116 are the newest.

## Findings for requests 2 and 3
- Images already follow the publisher: Bazzite and SteamOS use "latest" links, Ventoy asks GitHub for the newest release, CachyOS and Batocera read a page for the newest build (falls back to the built-in one).
- The list itself (handheld_forge/distros.json, labs.json) is built into the apps, so a changed address or a new system needs an app update. Option: apps fetch the list from this repo, keys stay built in.
- Desktop already has "Check for updates" in the version menu (gui.py:892). Android has no update button. Recommended reading of request 3: add one on Android, visible on the main screen; new feature, so a short brief and one review first.
- Ventoy: desktop install is jobs.py install_ventoy -> rawwrite.with_drive(eject=False). Android is ForgeService.runTool, then UsbTransport.close (releaseInterface).

## Build and test
Android, in the `dev` box, output in RAM:
```
mkdir -p /tmp/handheld-forge-build
echo 'allprojects { layout.buildDirectory.set(new File("/tmp/handheld-forge-build/out/${project.name}")) }' > /tmp/handheld-forge-build/ram.gradle
distrobox enter dev -- bash -c 'cd ~/Projects/Handheld-Forge/android && ANDROID_HOME=$HOME/Android/Sdk ./gradlew --no-daemon -I /tmp/handheld-forge-build/ram.gradle --project-cache-dir /tmp/handheld-forge-build/cache -Pkotlin.project.persistent.dir=/tmp/handheld-forge-build/kotlin :app:testDebugUnitTest'
```
Signing test key: android/signing/. Repo is public.
