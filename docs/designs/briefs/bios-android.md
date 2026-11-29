# Piece 5b: BIOS update drive, phone app (job and screen)

Read first: `builder-rules.md` and `fat32-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/bios-android`, branch `bios-android`, build folder `/tmp/handheld-forge-build/bios-android/`. Piece 4 (`update-android`) is finished on its own branch but NOT merged (owner, 2026-11-29 06:40: the BIOS helper comes first): your branch starts from a main without the Update button. Leave the top bar alone, and keep your changes to `MainActivity.kt`, `android/ci/layout-check.sh` and `android/ci/layout_check.py` as additions in their own places (no reordering, no reformatting of lines you don't need), because piece 4 changes the same three files and is rebased onto yours afterwards. To start and stop the emulator use the line in `builder-rules.md` or, if it is not there: `~/ci/android-sdk/emulator/emulator -avd hf-s25 -port 5600 -no-window -no-audio -no-snapshot-save -gpu swiftshader_indirect` and `adb -s emulator-5600 emu kill`. Piece 5a (`fat32-android`) is already merged: `core/Fat32.kt` plans, writes and reads back the drive; use it, don't change its layout code.

## Outcome in the owner's words
"BIOS update helper: format any drive as FAT32 with one partition under 32 GB, the rest of the drive left unformatted, then add a BIOS file from the phone's Downloads." On the phone, with Labs on, the Labs page has a third tool card, **BIOS update drive**. Its button opens Android's file picker (starting in Downloads where Android allows it); after picking a BIOS file or the maker's zip, the app shows the drive, the name the file gets (editable for a single file) and the erase warning; one confirm later the drive is formatted, the file copied and read back. The done screen says the drive is ready and that a flash button needs the name the board's manual gives (for example MSI.ROM or GIGABYTE.bin).

## Files
- Read: `core/Fat32.kt`, `ForgeService.kt` lines 147-205 (`runTool`: how a tool opens the drive through `DriveGate`, logs, reports stages, closes) and 433-475 (`runTest`), 556-615 (the `start...` helpers), `MainActivity.kt` lines 395-400 (the existing file picker), 540-590 (Labs tools wiring) and 915-985 (`LabsTools`, `ToolCard`), `core/DriveGate.kt`, tests `core/LabsToolsTest.kt`, `core/FakeUsbDrive.kt`, `core/FileDisk.kt`, `core/DriveToolsTest.kt`, and `android/ci/layout-check.sh`.
- You own: the BIOS job in `ForgeService.kt`, the tool card and its confirm in `MainActivity.kt`, and `android/ci/layout-check.sh` with `android/ci/layout_check.py` (check 3). Docs wording goes in the report (see `builder-rules.md`).
- Out of scope: the desktop app, `core/Fat32.kt`'s layout code, the golden file.

Settled by the pieces before you: how to call the phone's writer is in `fat32-android.report.md` ("For the next piece"); what the desktop screen does after its review is at the end of `bios-desktop.report.md` (say "safe to unplug" only when the drive was really released, show file names as plain text, keep the phone awake like the other jobs). Wording matches the desktop's.

## Done, as checks (write the tests first)
1. `Fat32Test` keeps passing unchanged.
2. A job-level test on `FakeUsbDrive` or `FileDisk`: single file and zip, read back equal; a file that doesn't fit is refused before the drive changes; a cancel ends cleanly; the drive is released through `DriveGate` afterwards (a second tool can open it without replugging, the owner's bug from 2026-11-28).
3. A zip picked from the file picker is copied to the app's cache first, read from there, and deleted when the job ends, whatever the outcome.
4. Layout: the Labs page with three cards fits and scrolls at the three setups of `android/ci/layout-check.sh` on the `hf-s25` emulator (start and stop it as in `update-android.md`); all checks pass. The check must really look at the page: a demo name `labs-tools` opens the Labs page (add it next to the other demo names in `MainActivity.kt` if there is none), the script gets the pair `labs-tools:<the BIOS card's button label>`, and `layout_check.py` checks for that demo that every tool card's button label is one line tall and that the BIOS card's button is on screen after scrolling the page to its end (the script scrolls, then dumps the screen again).
5. Commands that must pass: the Android line from `builder-rules.md` with `--tests "*Fat32Test" --tests "*LabsToolsTest" --tests "*DriveGateTest"`, `:app:assembleDebug`, and the layout check.
6. Size: about 450 changed lines.

## Not provable here (say so in the report)
A real drive on a real phone, and the drive in a real board's BIOS flash tool.
