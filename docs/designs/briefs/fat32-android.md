# Piece 5a: FAT32 writer for the BIOS update drive, phone (core only)

Read first: `builder-rules.md` and `fat32-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/fat32-android`, branch `fat32-android`, build folder `/tmp/handheld-forge-build/fat32-android/`. Piece 1a (`fat32-desktop`) is merged: `handheld_forge/fat32.py` is the reference to port, and `tests/fat32_golden.json` holds the inputs and numbers your code must reproduce. Another helper may be running; it touches none of your files.

## Outcome in the owner's words
"Format any drive as FAT32 with one partition under 32 GB, the rest of the drive left unformatted, then add a BIOS file from the phone's Downloads." This piece is the part nobody sees: the phone's copy of the drive layout code, writing the same bytes as the desktop's. The next piece (`bios-android`) puts it behind a button.

## Files
- Read: `handheld_forge/fat32.py` and `tests/test_fat32.py` (the reference), `core/Fat16.kt` and `core/ExFat.kt` (style of the existing formatters), tests `core/FileDisk.kt`, `core/FakeUsbDrive.kt`, `core/DriveToolsTest.kt` (all under `android/app/src/`).
- You own: new `core/Fat32.kt` (plan, write with read-back through the app's block device interface, a small reader for the tests, zip listing), new `core/Fat32Test.kt`. New files only.
- Out of scope: `ForgeService.kt`, `MainActivity.kt` (the next piece), the desktop app, `fat32.py`, the golden file (if your bytes differ from it, your port is wrong, or you report the spec gap; never edit the golden file).

## Done, as checks (write the tests first)
1. `Fat32Test` covers every item under "Tests every implementation needs" in `fat32-spec.md` (not `fsck.fat`), and reproduces every SHA-256 in `tests/fat32_golden.json` from the inputs stored there.
2. A whole image through `FileDisk` or `FakeUsbDrive`: a single file and a zip's files, read back equal; files that don't fit are refused before the drive changes.
3. Commands that must pass: the Android line from `builder-rules.md` with `--tests "*Fat32Test"`, and `:app:assembleDebug`.
4. Size: about 450 changed lines.

## Not provable here (say so in the report)
A real drive on a real phone.
