# Piece 1a: FAT32 writer for the BIOS update drive, desktop (core only)

Read first: `builder-rules.md` and `fat32-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/fat32-desktop`, branch `fat32-desktop`, build folder `/tmp/handheld-forge-build/fat32-desktop/`. Running at the same time: the `catalog-android` helper (Android files only).

## Outcome in the owner's words
"Format any drive as FAT32 with one partition under 32 GB, the rest of the drive left unformatted, then add a BIOS file." This piece is the part nobody sees: the code that lays out the drive exactly as `fat32-spec.md` says, proven by tests. The next piece (`bios-desktop`) puts it behind a button.

## Files
- Read: `handheld_forge/fat16.py` (style of the existing FAT code), `handheld_forge/exfat.py` (how a formatter is laid out and tested), `handheld_forge/blockdev.py` (`FileDisk`), `tests/test_drive_tools.py` (how formatters are tested).
- You own: new `handheld_forge/fat32.py` (the pure `plan(...)`, a `write(dev, plan, sources, ...)` that writes and reads back through a block device, a small reader used by the tests, and the zip listing: names and unpacked sizes from the zip's directory), new `tests/test_fat32.py`, new `tests/fat32_golden.json`.
- Out of scope: `jobs.py`, `gui.py`, `cli.py` (the next piece), Android, the catalog files.

## Done, as checks (write the tests first)
1. `tests/test_fat32.py` covers every item under "Tests every implementation needs" in `fat32-spec.md`, including `fsck.fat -n` (skip only when the tool is missing) and the golden file: three fixed inputs (drive bytes, sector, files, volume id, disk id, time) with the SHA-256 of all metadata regions in offset order. Keep the inputs in the JSON too, so the phone's tests can read them. One golden input uses sector 4096, one has a long name and a zero-length file.
2. A whole image on a sparse 300 MiB file through `FileDisk`: a single file, and the files of a zip; bytes read back equal; files that don't fit are refused before the image changes.
3. Commands that must pass: the pytest line from `builder-rules.md` for `tests/test_fat32.py tests/test_drive_tools.py`, and the ruff line.
4. Size: about 450 changed lines.

## Not provable here (say so in the report)
A real drive in a real board's BIOS flash tool.
