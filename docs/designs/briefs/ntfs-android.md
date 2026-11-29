# Piece `ntfs-android` (version 1.3): the NTFS writer in the phone app, byte for byte like the desktop's

Read first: `builder-rules.md` and `ntfs-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/ntfs-android`, branch `ntfs-android`, build folder `/tmp/handheld-forge-build/ntfs-android/`. Piece `ntfs-desktop` is merged: `handheld_forge/ntfs.py` is the reference to port, and `tests/ntfs_golden.json` holds the inputs and numbers your code must reproduce. Other helpers may be running; they touch none of your files. **No emulator.**

## The owner's request (2026-11-29 09:49 and 09:55)
"Can we just actually add all the most common formats to the format button? All of them get the add a file afterwards if it's applicable." Formats: exFAT, FAT32, NTFS, ext4. The phone has no NTFS formatter it can use on a USB drive, so it writes NTFS itself.

## Outcome
A later piece wires it into Format drive. For this piece: `core/Ntfs.kt` makes exactly the bytes `ntfs.py` makes for the same inputs, so everything the desktop piece proved with the NTFS tools holds for the phone too.

## Files
- Read: `ntfs-spec.md`, `handheld_forge/ntfs.py`, `tests/test_ntfs.py`, `tests/ntfs_golden.json`, `ntfs-desktop.report.md` (its part for the phone port), and as the Kotlin shape to copy `core/Fat32.kt` and `Fat32Test.kt` (how they read the golden file and reproduce the hashes).
- You own (new files only): `core/Ntfs.kt`, `NtfsTest.kt`.
- Out of scope: any screen, `ForgeService.kt`, `MainActivity.kt`, the desktop app, `ntfs.py`, the spec and the golden file (if your bytes differ from it, your port is wrong, or you report the gap in the spec; never edit the golden file).

## What to build
1. **API like `Fat32.kt`:** `plan(driveBytes, sector, files, volumeId, now): Plan` (pure: regions in offset order with no overlaps, files with offsets, skipped), the write and read-back the same way the FAT32 path does, and `readVolume` that lists the top folder's files and sizes. Reuse `Fat32.sourcesFor` for files and zips, and the FAT32 name rules (do not copy them).
2. Same refusals and messages as the desktop (too small, too big with the exFAT message).

## Done, as checks (write the tests first)
1. `NtfsTest` covers every item under the spec's tests list (not the Linux tools), and reproduces every SHA-256 in `tests/ntfs_golden.json` from the inputs stored there.
2. A 4096-byte-sector plan; 300 files (index blocks); duplicates skipped; readVolume lists exactly what was written.
3. Commands that must pass: the Android line from `builder-rules.md` with `:app:assembleDebug :app:testDebugUnitTest` (the whole app's unit tests, none removed), and `~/.cache/handheld-forge/check-venv/bin/ruff check --no-cache .`.
4. Size: about as many lines as `ntfs.py`. If it grows past 1.3 times that, stop and report.

## Not provable here (say so in the report)
A real drive, a real phone, Windows opening the drive.

## Report
As `builder-rules.md` says.
