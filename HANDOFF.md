# Handheld Forge hand-off: read this to take over
**Last updated:** 2026-11-28 23:09.
**Owner:** Ravenor907. Desktop link: ~/Desktop/Handoffs/Handheld-Forge.md.

## Where things stand
Android app and Linux desktop app, version 0.10.0. Branches `battery-5`, then `ventoy-add-busy` on top of it (both local, not merged, not pushed).

Owner's requests, 2026-11-28:
1. Battery minimum 30% to 5%: done on the branch (both apps, tests, docs/details.md).
2. "Every time I install Ventoy I have to unplug and replug the USB to transfer files": phone app, the app's Add images button right after the install (owner, 23:04). Fixed on branch `ventoy-add-busy` (commit fe47143, on top of battery-5; local, not merged, not pushed). Cause: on Add images, the drive list (probe after forget()) and the Add images screen opened the drive at the same moment; the forced claim took it from the other connection, the screen's read failed and Pick images stayed off. Fix: core/DriveGate.kt (one user per drive, app-wide), UsbSticks.open waits up to 30 s (the list's probe doesn't wait, retries next pass), and the screen offers Try again after a failed read. Regression test: DriveGateTest (4 pass). One review: no bugs found.
3. "An update button; the app must not need updating to get the latest images": not started.

**START HERE:** ask the owner one question: may the fixed test build go on their S25 so they can try Ventoy then Add images with a USB stick (only they can plug one in)? Check first that the debug build's signing key matches what's installed there (test-devices skill, s25.md). After a pass: merge battery-5 then ventoy-add-busy (run-checks.sh, --ff-only). Then request 3.

## Checked
- ventoy-add-busy (fe47143's code), 23:06-23:08: `:app:assembleDebug` builds; `:app:testDebugUnitTest` 244 run, 0 fail (the bzip2 memory test passed this time, so it fails only sometimes). Not verified: a real phone with a real drive.
- `python3 -B -m unittest tests.test_preflight`: 6 pass.
- Android `:app:testDebugUnitTest`: 240 run, 1 fails: ParallelBzip2Test.zerosThatExpandHugelyStayWithinTheMemoryGate (OutOfMemoryError, line 26). Old failure, not this change: main fails it too in the full run (240 run, 1 fails, 22:57), and it passes alone on both main and battery-5 (9 of 9), so it runs out of memory only when the whole suite shares one test process.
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
