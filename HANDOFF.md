# Handheld Forge hand-off: read this to take over
**Last updated:** 2026-11-29 05:05.
**Owner:** Ravenor907. Desktop link: ~/Desktop/Handoffs/Handheld-Forge.md.

## Where things stand
Android app and Linux desktop app, version 1.0 (owner, 2026-11-28 23:41: "1.0"; was 0.10.0, the last release on GitHub, 19 Nov). One dot from now on; a test (test_version_has_one_dot_in_both_apps) keeps both apps on one matching one-dot number. Android versionCode 1000 (was 100). Requests 1 and 2 merged into main (owner's yes at 23:39 that the S25 looks right) and pushed to GitHub at 04:27 (dac429a), after `tools/check.sh` passed on that commit. GitHub's CI and Android runs for it are queued for this PC's runner, but hf-ci@1 is stopped and disabled (found 04:28), so they wait; starting it needs the owner's yes. 1.0 not released; no release notes yet (docs/release-notes/0.10.0.md is the last).

Owner's requests, 2026-11-28:
1. Battery minimum 30% to 5%: done on the branch (both apps, tests, docs/details.md).
2. "Every time I install Ventoy I have to unplug and replug the USB to transfer files" (phone app, Add images right after the install). Fixed on `ventoy-add-busy` (fe47143): core/DriveGate.kt lets one part of the app use a drive at a time; Add images offers Try again after a failed read. Regression test DriveGateTest. **Owner tried it on the S25 at 23:15: works.**
2b. Owner's S25 bugs found in that test (23:15), fixed on `layout-fit` (d5ed36f), review fixes reinstalled on the S25 at 23:32, owner not yet re-tried: with Labs on, a Ventoy drive and the downloads note, the start screen pushed the main button off the bottom (only the drive list scrolled; now everything above the button scrolls); "Copy to drive" wrapped out of its button (labels now one line, shrink to fit); CachyOS's title sat lower than its neighbours (subtitles keep two lines). Review (23:28): problem messages could scroll out of sight (now shown right above the button); a shrunk label never grew back (now re-measured on width or font change). Regression check: `android/ci/layout-check.sh <emulator serial> <apk>` on an emulator at three setups incl. the owner's real S25 settings (1440x3120, density 680, font 0.9). It failed on the old layout (all three bugs) and passes on the fix. AVD `hf-s25` (~/.android/avd, ~/ci/android-sdk, android-34) made for it; start with `~/ci/android-sdk/emulator/emulator -avd hf-s25 -port 5600 -no-window -no-audio -no-snapshot-save -gpu swiftshader_indirect`.
3. "An update button; the app must not need updating to get the latest images": not started.

Owner's requests, 2026-11-29 05:02, both under Labs, not started (new features: short brief and one review first; likely a large job, so say its size and ask before building):
4. BIOS update helper: format any drive as FAT32 with one partition under 32 GB, the rest of the drive left unformatted, then add a BIOS file from the phone's Downloads. Findings: no FAT32 writer exists yet (only core/Fat16.kt + handheld_forge/fat16.py, and exFAT). Plan: MBR, one type 0x0C partition, ending below 32,000,000,000 bytes (so under 32 GB counted either way), whole drive if smaller; Android file picker (open document) for the BIOS file, copied to the partition's root; desktop gets the same with a file chooser (Labs is in both apps).
5. "Install MemTest86 onto any drive", owner added at 05:03: "unless you can think of another bootable ISO that has memory testing hardware testing built in that is reputable". Checked 05:03-05:05: PassMark MemTest86 free, https://www.memtest86.com/downloads/memtest86-usb.zip (12,894,898 bytes, zip holding memtest86-usb.img; a plain request with a browser User-Agent gets it, a HEAD gets 403); Memtest86+ 9.00 (open source) at memtest.org; SystemRescue 13.03 (open source, system-rescue.org) lists memtest86+, memtest86+-efi, memtester, smartmontools, stress and lshw in its package list. Recommended to the owner: SystemRescue (memory test from its boot menu, plus disk health, stress and hardware list). **Owner, 05:05: "yes, follow your recommendation": request 5 is a SystemRescue drive, not MemTest86.**

**START HERE:** request 5 settled (SystemRescue, 05:05). Asked at 05:05, unanswered from 04:29: may the Handheld Forge runner (hf-ci@1) be started so the queued GitHub runs for dac429a finish? Next questions, one at a time: (a) may this project be added to the shared full-check script and get the pre-push gate (the global hook file's case list, check = tools/check.sh; link the gate into .git/hooks/pre-push); until then `tools/check.sh` on the clean commit is the check before any push to main; (b) the weekly method review is due 2026-11-29: offer it. Then request 3 (update button on Android): a short brief and one review first.

## Checked
- `tools/check.sh` (new, 2026-11-29) on dac429a, 04:24-04:27: ruff clean; desktop pytest 287 pass (GUI headless, PySide6 in ~/.cache/handheld-forge/check-venv); catalog links all good; Android assembleDebug and unit tests 244 run, 0 fail (test heap now 2 GB, so the bzip2 memory test no longer runs out).
- Version 1.0, 23:42: `python3 -B -m unittest tests.test_installer` 24 pass; `:app:assembleDebug` builds, aapt2 reads versionName 1.0, versionCode 1000. Full Android unit tests not re-run for this (only the number changed).
- layout-fit after review fixes, 23:28-23:31: `:app:assembleDebug` and `:app:testDebugUnitTest` 244 run, 0 fail; layout-check.sh all 24 screen checks pass. Not verified: the owner looking at it on the S25.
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
