# Piece 1b: BIOS update drive, desktop app (job and screen)

Read first: `builder-rules.md` and `fat32-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/bios-desktop`, branch `bios-desktop`, build folder `/tmp/handheld-forge-build/bios-desktop/`. Piece 1a (`fat32-desktop`) is merged: `handheld_forge/fat32.py` plans, writes and reads back the drive; use it, don't change its layout code. How to call it is in `fat32-desktop.report.md` in this folder, under "For the next piece" (`sources_for`, `plan`, `write`; refusals are ValueError, drive and file trouble OSError, cancel is `rawwrite.Cancelled`; `write` already reads every file to its end before erasing). Running at the same time: an Android helper (Android files only).

## Outcome in the owner's words
"BIOS update helper: format any drive as FAT32 with one partition under 32 GB, the rest of the drive left unformatted, then add a BIOS file." In the desktop app, with Labs on, the Labs page has a third tool card, **BIOS update drive**. Its button opens a file chooser; after choosing a BIOS file (or the maker's zip) the app shows the drive, the name the file gets on the drive (editable for a single file) and an erase warning; one confirm later the drive is formatted, the file copied and read back, and the done screen says the drive is ready and that a flash button needs the name the board's manual gives (for example MSI.ROM or GIGABYTE.bin).

## Files
- Read: `handheld_forge/fat32.py`, `handheld_forge/jobs.py` lines 131-215 (`format_drive`, `install_ventoy`: how a tool job opens the drive with `rawwrite.with_drive`, logs, reports stages) and 649-703 (`test_drive`), `handheld_forge/rawwrite.py` (`with_drive`, `Cancelled`), `handheld_forge/blockdev.py` (`FileDisk`), `handheld_forge/gui.py` lines 1239-1300 (`_build_labs`) and the `_labs_test` / `_labs_check` handlers from line 1889, `handheld_forge/cli.py` (how tools are exposed), `tests/test_drive_tools.py`, `tests/test_config_and_gui.py` (Labs tests).
- You own: additions in `jobs.py`, `gui.py`, `cli.py` (a `bios` command, if the other tools have one), their tests. Docs wording goes in the report (see `builder-rules.md`).
- Out of scope: Android, the catalog files, `config.py`, `download.py` (another piece changes them next).

## Done, as checks (write the tests first)
1. `tests/test_fat32.py` and the golden file keep passing unchanged.
2. A job test with `FileDisk` on a sparse file: the whole job (plan, write, read back) on a 300 MiB image with a single file and with a zip; bytes read back equal; a cancel leaves no thread; a file that doesn't fit is refused before the image changes.
3. GUI tests (headless): the card is there with Labs on, hidden with Labs off; choosing a file leads to the confirm with the drive's name and the erase warning; the name field is shown for a single file and not for a zip.
4. Commands that must pass: the pytest line from `builder-rules.md` for `tests/test_fat32.py tests/test_drive_tools.py tests/test_config_and_gui.py tests/test_jobs.py` (the "Labs: BIOS drive" GUI tests go in `tests/test_config_and_gui.py`), and the ruff line.
5. Size: about 400 changed lines.

## Not provable here (say so in the report)
A real drive in a real board's BIOS flash tool.
