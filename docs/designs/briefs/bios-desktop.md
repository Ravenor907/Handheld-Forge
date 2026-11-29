# Piece 1: BIOS update drive, desktop app

Read first: `builder-rules.md` and `fat32-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/bios-desktop`, branch `bios-desktop`, build folder `/tmp/handheld-forge-build/bios-desktop/`. Running at the same time: the `catalog-android` helper (Android files only).

## Outcome in the owner's words
"BIOS update helper: format any drive as FAT32 with one partition under 32 GB, the rest of the drive left unformatted, then add a BIOS file." In the desktop app, with Labs on, the Labs page has a third tool card, **BIOS update drive**. Its button opens a file chooser; after choosing a BIOS file (or the maker's zip) the app shows the drive, the name the file gets on the drive (editable for a single file) and an erase warning; one confirm later the drive is formatted, the file copied and read back, and the done screen says the drive is ready and that a flash button needs the name the board's manual gives (for example MSI.ROM or GIGABYTE.bin).

## Files
- Read: `handheld_forge/fat16.py` (style of the existing FAT code), `handheld_forge/exfat.py` (how a formatter is laid out and tested), `handheld_forge/jobs.py` lines 131-215 (`format_drive`, `install_ventoy`: how a tool job opens the drive with `rawwrite.with_drive`, logs, reports stages) and 649-703 (`test_drive`), `handheld_forge/rawwrite.py` (`with_drive`, `Cancelled`), `handheld_forge/blockdev.py` (`FileDisk`), `handheld_forge/gui.py` lines 1239-1300 (`_build_labs`) and the `_labs_test` / `_labs_check` handlers from line 1889, `handheld_forge/cli.py` (how tools are exposed), `tests/test_drive_tools.py`, `tests/test_config_and_gui.py` (Labs tests).
- You own: new `handheld_forge/fat32.py`, new `tests/test_fat32.py`, new `tests/fat32_golden.json`; additions in `jobs.py`, `gui.py`, `cli.py` (a `bios` command, if the other tools have one), their tests; the BIOS lines in `README.md` and `docs/details.md` (desktop column only).
- Out of scope: Android, the catalog files, `config.py`, `download.py` (another piece changes them next).

## Done, as checks (write the tests first)
1. `tests/test_fat32.py` covers every item under "Tests every implementation needs" in `fat32-spec.md`, including `fsck.fat -n` on a built image (skip only when the tool is missing) and the golden file: three fixed inputs (drive bytes, sector, files, volume id, disk id, time) with the SHA-256 of all metadata regions in offset order. Keep the inputs in the JSON too, so the phone's tests can read them.
2. A job test with `FileDisk` on a sparse file: the whole job (plan, write, read back) on a 300 MiB image with a single file and with a zip; bytes read back equal; a cancel leaves no thread; a file that doesn't fit is refused before the image changes.
3. GUI tests (headless): the card is there with Labs on, hidden with Labs off; choosing a file leads to the confirm with the drive's name and the erase warning; the name field is shown for a single file and not for a zip.
4. Commands that must pass: the pytest line from `builder-rules.md` for `tests/test_fat32.py tests/test_drive_tools.py tests/test_config_and_gui.py tests/test_jobs.py`, and the ruff line.
5. Size: about 500 changed lines. If it grows past that, stop after the core and job (checks 1 and 2), commit, and report what is left.

## Not provable here (say so in the report)
A real drive in a real board's BIOS flash tool.
