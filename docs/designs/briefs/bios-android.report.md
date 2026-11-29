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

## Fix round (builder 07:00 to 07:03, commit 68d8051, from bios-android-fix.md)

Before it: verifier PASS on 6ac94e6 (06:57 to 07:00: BiosJobTest 10, Fat32Test 30, whole app 308 run 0 fail) and the reviewer's six findings (06:57 to 06:58); four taken, see the fix brief.

**Ran** (Gradle inside the dev box, 12 workers, build in /tmp/handheld-forge-build/bios-android/, with the flags from builder-rules.md)
- New tests against empty stand-ins: "13 tests completed, 3 failed", exit 1:
  - aDriveThatIsNotTheConfirmedSizeIsNeverWritten: "expected java.io.IOException to be thrown, but nothing was thrown"
  - aFailureAfterTheFirstWriteSaysTheDriveIsUnfinished: sentence expected, got ""
  - onlySixFileNamesAreListed: expected "... f6 and 1 more", got "... f6, f7"
  (The "failed write reports erased" part already held before the fix; only the sentence in that test failed.)
- Full stop assertion before its fix: 1 failed, "No media in the drive[.]" expected, no full stop got, exit 1.
- Final: :app:assembleDebug + BiosJobTest, Fat32Test, DriveGateTest: exit 0; BiosJobTest 13/0 failures, Fat32Test 30/0, DriveGateTest 4/0, none skipped; app-debug.apk built.
- bash -n android/ci/layout-check.sh: exit 0, no output.
- The 10 earlier BiosJobTest tests are unchanged; only their shared run() helper gained the expected size (default: the drive's own size).

**Device proof**
none

**Not verified**
- A real drive swapped on a real phone.
- The layout check itself (not run, no emulator; the coordinator runs it), so the new missing-dump failure has never been triggered.
- The screens and the service wiring (size passed from the confirm screen through the intent to the job, error and done wording): compiled only, no test reaches them.
- A swapped drive of exactly the same size is not told apart: the check compares size only, as briefed.

**Changed beyond the brief**
- Added BiosJob.failure(message, erased): it puts a full stop between the error and the drive sentence, because some drive errors have none and the two would run together.
- layout-check.sh also deletes the dump file on the emulator, not only the local one; otherwise a failed dump would copy the old screen again. A missing dump marks the run failed and stops scrolling, so the screen settings are still reset at the end.
- 89 added and 15 removed lines (brief: about 90).

**Docs lines**
- If the pages describe the BIOS update drive: "It only erases the drive you confirmed; if that drive was swapped, nothing is written." No other change needed.

**Commit(s)**
- 68d8051e3724f75dd5d88301e7ae1089a79176fc on branch bios-android, on top of 6ac94e6. Not pushed.
