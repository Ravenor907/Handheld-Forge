# Piece `format-fat32-desktop` (version 1.2): Format drive offers exFAT or FAT32, and can put a file on the drive

Read first: `builder-rules.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/format-fat32-desktop`, branch `format-fat32-desktop`, build folder `/tmp/handheld-forge-build/format-fat32-desktop/`. Running at the same time: `format-fat32-android` (the phone app, `android/` only; never touch it).

## The bug (owner, 2026-11-29 09:42, on the phone with the published 1.1)
"Maybe I'm missing something here but where is the FAT32 format (bios helper) option??" The owner looked next to "Format drive" on the start screen. The BIOS update drive is only on the Labs page. The desktop app has the same fault.

## The owner's decision (09:44)
"This should function just like formatting a normal drive with exFAT, should be even under the same button to save space, you get to choose what you formatted to. But in addition you should be able to choose a file to put directly on the drive after the format is complete."

## Outcome in the owner's words
I pick Format drive and my drive and press the main button. On the confirm page I choose exFAT or FAT32 and, if I want, a file. I confirm; the drive is formatted and the file is on it. No Labs needed.

## Files
- Read: `handheld_forge/gui.py`: the job names near line 725, the worker's run and result text (near 780 to 830), the start page's tool tiles (near 965 to 975), `_build_confirm` (1054) with the Secure Boot tiles and `bios_name_box`, `_build_labs` (1289) only the BIOS card, `_ask_confirm` (1486), `_show_confirm` (1531), `_leave_confirm` (1577), the start of the job after the confirm (near 1585 to 1625), the result page texts (near 1685 to 1795), `_labs_bios` (2048). `handheld_forge/jobs.py`: `format_drive` (133) and `bios_drive` (724). `handheld_forge/cli.py`: the `format` and `bios` commands. `handheld_forge/fat32.py` only the functions `bios_drive` calls. Tests: `tests/test_config_and_gui.py` (the "Labs: BIOS drive" tests and the Format drive tests), `tests/test_drive_tools.py` (the BIOS job tests).
- You own: `gui.py`, `jobs.py`, `cli.py` (only the places named) and those two test files. `fat32.py` only if a FAT32 drive with no file needs a change there, with a test in `tests/test_fat32.py` (additions only; `tests/fat32_golden.json` must not change).
- Out of scope, do not build: a file on an **exFAT** drive (next piece; with exFAT chosen the file row is not shown); the docs pages; version numbers; the catalog files.

## What to build
1. **Start page.** The Format drive tile's subtitle becomes "Empty drive: exFAT or FAT32". The main button still reads "Format drive".
2. **The confirm page for Format drive** gets:
   - "Format as": two tiles side by side, like the Secure Boot choice: "exFAT" / "Big files, most devices" (the default) and "FAT32" / "BIOS updates, older devices".
   - With FAT32 chosen: a line "Put a file on it (optional)" with a quiet button "Choose file" (the file chooser and the checks `_labs_bios` uses today). After a good choice the page shows what will be put on the drive (the file name, or for the maker's zip its file names as today), the name field for a single file with its hint, and a quiet "Remove file". A file that can't be used shows its message there.
   - The erase warning names what will be made: for exFAT today's text; for FAT32 what the BIOS confirm says today about the drive (one FAT32 part of at most 32 GB, the rest left empty on a bigger drive), with or without the file.
   - The confirm button reads "Erase and format".
3. **The job.** exFAT: exactly today's `jobs.format_drive`. FAT32 with a file: today's `jobs.bios_drive`. FAT32 with no file: the same job with nothing to copy (make `bios_drive` take no file), keeping every safety rule, the one password prompt and "safe to unplug" only when the eject worked.
4. **Progress and result pages.** FAT32 with no file: "Formatting <drive>" and "Drive formatted" with "<drive> is now one empty FAT32 drive." With a file: title "Drive formatted", then the line that names the files on it and the BIOS flash button hint, as today.
5. **Remove the old place.** The "BIOS update drive" card leaves the Labs page; remove what this makes dead. The Labs page keeps its settings, "Test a drive" and "Check a drive".
6. **Command line.** `format` gets `--fat32` and `--file <path>` (with `--name` for a single file, as `bios` has; `--file` without `--fat32` is refused with a plain message). The `bios` command goes, with its help text (it was only out for an hour and is in Labs).

## Done, as checks (write the tests first; say in the report how you saw each new test fail before the change)
1. Job test with `FileDisk` on a sparse 300 MiB image: FAT32 with no file gives a valid empty FAT32 drive with the same partition table and boot sector fields the existing BIOS job tests check; a cancel leaves no thread. The existing BIOS job tests keep passing (the function may be renamed; their checks may not weaken).
2. GUI tests (headless), the regression scenario for the owner's bug: with **Labs off**, Format drive's confirm page shows the exFAT and FAT32 tiles; exFAT hides the file row; FAT32 shows "Choose file"; a single file shows the name field, a zip does not; "Remove file" clears it; confirming starts the right job with the right arguments (exFAT: `format_drive`; FAT32: the FAT32 job with or without the file). The Labs page has no BIOS card. The old "Labs: BIOS drive" tests are rewritten for the new place, each still checking what it checked (list in the report which test became which).
3. Command line tests: `format --fat32`, `format --fat32 --file`, and the refusal of `--file` alone.
4. Commands that must pass: the pytest line from `builder-rules.md` for the whole `tests` folder (`tests/` in place of one file; 366 pass today), and the ruff line.
5. Size: about 350 changed lines without the tests. If it grows past 500, stop and report.

## Not provable here (say so in the report)
A real drive through udisks, a real drive in a board's BIOS flash tool, the file chooser itself.

## Report
As `builder-rules.md` says, with **Docs lines** for `README.md`, `docs/details.md` and the 1.2 release notes (where it is, the words on the page, the new `format` options).
