# bios-android: reports

## Report (builder 06:42 to 06:56, commit 6ac94e6)

# bios-android

B = /tmp/handheld-forge-build/bios-android. The Gradle line was run from a small script in B holding the builder-rules line.

## Ran
On commit 6ac94e6e10baa47038c0dc0c7083a8f6d06672d4 (06:55), with B's build output emptied first:
- distrobox enter dev -- bash -c 'cd <worktree>/android && ANDROID_HOME=$HOME/Android/Sdk ./gradlew --no-daemon -q --max-workers=12 -I B/ram.gradle --project-cache-dir B/cache -Pkotlin.project.persistent.dir=B/kotlin :app:assembleDebug :app:testDebugUnitTest --tests "*Fat32Test" --tests "*LabsToolsTest" --tests "*DriveGateTest" --tests "*BiosJobTest"'
  exit 0, only the SDK XML version warning. Result files: DriveGateTest 4/4, Fat32Test 30/30, BiosJobTest 10/10 (0 failures, 0 skipped).
- "*LabsToolsTest" matches no class: LabsToolsTest.kt holds SpeedFixTest, CheckDriveTest, DriveTestTest, LiveDownloadTest. Run by name: 4/4, 1/1, 5/5, 4/4, exit 0.
- android/ci/layout-check.sh emulator-5600 app-debug.apk: 27 "ok" lines (9 screens x 3 setups), "Layout check: all screens pass", exit 0.

Earlier, before the commit (the app code then differed only by the Back-button and leaving-Labs change):
- Tests written first: BiosJobTest alone failed to compile ("Unresolved reference 'BiosJob'"), exit 1.
- The first layout run failed at the large font (tool button "Test" is not on the page): the script only looked at the top and the end. It now dumps after each scroll step.
- layout_check.py fed a dump with no Test or Check button: fails as it should, exit 1.
- :app:assembleRelease (shrunk build): exit 0, app-release.apk written.
- Emulator, labs-tools demo (fake stick): "Choose file" opened the picker in Downloads; picking a real zip showed "these files from board-bios.zip: E7D25AMS.1C0, readme.txt"; "Erase and make" ended with "The BIOS drive wasn't made / The USB drive was unplugged."; the app's cache was empty after the confirm screen and after the job.
- Screenshots at 1440x3120, density 680, font 1.3: Labs page end, confirm, done. Nothing clipped. The BIOS card's text column is narrow there beside "Choose file".

## Device proof
none (emulator only)

## Not verified
- A real drive on a real phone, and the drive in a real board's BIOS flash tool.
- Writing from the app itself: the emulator has no USB drive. The write is covered by BiosJobTest on a file and a fake stick, not by ForgeService.
- Release of the drive: the test proves BiosJob returns from the opener and the gate is free (success, refusal, damaged zip, cancel, failed close). The real release is UsbSticks.open(...).use in the service, as the other tools; not run on hardware. That a second tool can open the real drive without replugging is therefore not proven.
- "It's safe to unplug." means the write was synced and the USB connection closed without an error. The phone has no eject, and Android may mount the new volume afterwards; not tried.
- The release APK was built, not run, so zip reading under shrinking is unproven (the debug app read a zip on Android's emulator fine).
- The working screen and its stop question for this job, and the done screen after a real job (only the demo done screen).
- A 4096-byte-sector drive. The full tools/check.sh (the coordinator's).

## Changed beyond the brief
- New test file BiosJobTest.kt (the job test), rather than adding to a test file the brief uses as a check. Add --tests "*BiosJobTest" to the checks.
- The job itself is a small object, BiosJob, at the end of ForgeService.kt so it can be tested without Android.
- Two debug-only demo names beside labs-tools: confirm-bios and done-bios (not added to ci/screens.sh, which I don't own).
- The file is also looked at when picked (a zip is copied to the cache, read, deleted), so the confirm screen lists its names and a file that can't be used is refused on the card, as on the desktop. The job copies it again.
- Working screen: its own title, step wording and stop question for this job. A cancel says "The drive wasn't changed." if nothing was written yet.
- If the drive can't be closed cleanly after writing, the done screen says "Eject it in Android's storage settings before you unplug it."
- Size: over. About 450 asked; 598 added, 13 removed (201 of them the test file).
- MainActivity.kt: mostly additions. Existing lines edited (for rebasing piece 4): the labs demo set, the labsTools initial value, the LabsTools call ("else LabsTools(") and its parameter list, and a few conditions in Result and Working. Top bar untouched.

## Docs lines
For README / docs/details.md (Labs tools, phone app):
"BIOS update drive (Labs): open Labs, tap Choose file on the BIOS update drive card and pick a BIOS file or the maker's zip (the picker starts in Downloads). The app formats the drive with one FAT32 partition of up to just under 32 GB (the rest is left unformatted), copies the file (or every file in the zip) to its top folder and reads it back. The drive is erased. A single file can be renamed first; a BIOS flash button needs the exact name the board's manual gives, for example MSI.ROM or GIGABYTE.bin."

## Commit(s)
6ac94e6e10baa47038c0dc0c7083a8f6d06672d4 (branch bios-android, not pushed)
