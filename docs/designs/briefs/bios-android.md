# Piece 5: BIOS update drive, phone app

Read first: `builder-rules.md` and `fat32-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/bios-android`, branch `bios-android`, build folder `/tmp/handheld-forge-build/bios-android/`. Pieces 1 (`bios-desktop`) and 4 (`update-android`) are already merged: `handheld_forge/fat32.py` is the reference to port, and `tests/fat32_golden.json` holds the numbers your code must reproduce.

## Outcome in the owner's words
"BIOS update helper: format any drive as FAT32 with one partition under 32 GB, the rest of the drive left unformatted, then add a BIOS file from the phone's Downloads." On the phone, with Labs on, the Labs page has a third tool card, **BIOS update drive**. Its button opens Android's file picker (starting in Downloads where Android allows it); after picking a BIOS file or the maker's zip, the app shows the drive, the name the file gets (editable for a single file) and the erase warning; one confirm later the drive is formatted, the file copied and read back. The done screen says the drive is ready and that a flash button needs the name the board's manual gives (for example MSI.ROM or GIGABYTE.bin).

## Files
- Read: `handheld_forge/fat32.py` and `tests/test_fat32.py` (the reference), `core/Fat16.kt` and `core/ExFat.kt` (style of the existing formatters), `ForgeService.kt` lines 147-205 (`runTool`: how a tool opens the drive through `DriveGate`, logs, reports stages, closes) and 433-475 (`runTest`), 556-615 (the `start...` helpers), `MainActivity.kt` lines 395-400 (the existing file picker), 540-590 (Labs tools wiring) and 915-985 (`LabsTools`, `ToolCard`), `core/DriveGate.kt`, tests `core/LabsToolsTest.kt`, `core/FakeUsbDrive.kt`, `core/FileDisk.kt`, `core/DriveToolsTest.kt`, and `android/ci/layout-check.sh`.
- You own: new `core/Fat32.kt`, new `core/Fat32Test.kt`, the BIOS job in `ForgeService.kt`, the tool card and its confirm in `MainActivity.kt`, the BIOS lines in `README.md` and `docs/details.md` (Android column), and one more setup in `android/ci/layout-check.sh` for the Labs page with three cards.
- Out of scope: the desktop app, `fat32.py`, the golden file (if your bytes differ from it, your port is wrong, or you report the spec gap; never edit the golden file).

## Done, as checks (write the tests first)
1. `Fat32Test` covers every item under "Tests every implementation needs" in `fat32-spec.md`, and reproduces every SHA-256 in `tests/fat32_golden.json` from the inputs stored there.
2. A job-level test on `FakeUsbDrive` or `FileDisk`: single file and zip, read back equal; a file that doesn't fit is refused before the drive changes; a cancel ends cleanly; the drive is released through `DriveGate` afterwards (a second tool can open it without replugging, the owner's bug from 2026-11-28).
3. A zip picked from the file picker is copied to the app's cache first, read from there, and deleted when the job ends, whatever the outcome.
4. Layout: the Labs page with three cards fits and scrolls at the three setups of `android/ci/layout-check.sh` on the `hf-s25` emulator (start and stop it as in `update-android.md`); all checks pass.
5. Commands that must pass: the Android line from `builder-rules.md` with `--tests "*Fat32Test" --tests "*LabsToolsTest" --tests "*DriveGateTest"`, `:app:assembleDebug`, and the layout check.
6. Size: about 500 changed lines. If it grows past that, stop after the core and job (checks 1 to 3), commit, and report what is left.

## Not provable here (say so in the report)
A real drive on a real phone, and the drive in a real board's BIOS flash tool.
