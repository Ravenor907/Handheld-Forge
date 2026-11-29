# Piece `format-fat32-android` (version 1.2): Format drive offers exFAT or FAT32, and can put a file on the drive

Read first: `builder-rules.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/format-fat32-android`, branch `format-fat32-android`, build folder `/tmp/handheld-forge-build/format-fat32-android/`. Running at the same time: `format-fat32-desktop` (the desktop app, `handheld_forge/` and `tests/` only; never touch those). **Do not start an emulator or run the layout check on a device** (the coordinator runs it on the final commit).

## The bug (owner, 2026-11-29 09:42, on the S25 with the published 1.1, Labs on)
"Maybe I'm missing something here but where is the FAT32 format (bios helper) option??" The owner looked on the start screen, at the tool tiles next to "Format drive". The BIOS update drive is only reachable through the small word "Labs" in the top bar and then at the bottom of the Labs page.

## The owner's decision (09:44)
"This should function just like formatting a normal drive with exFAT, should be even under the same button to save space, you get to choose what you formatted to. But in addition you should be able to choose a file to put directly on the drive after the format is complete."

## Outcome in the owner's words
I tap Format drive, pick my drive, tap the main button. On the next screen I choose exFAT or FAT32 and, if I want, a file from my phone. I confirm; the drive is formatted and the file is on it. No Labs needed.

## Files
- Read: `android/app/src/main/java/io/github/ravenor907/handheldforge/MainActivity.kt`: the `VENTOY`, `FORMAT`, `TOOLS` and `BiosPick` values (near lines 120 to 175); the demo names (near 395 to 560); the state, `pickBios` and the `when (val j = job)` block (near 570 to 940); `Choose` (near 945 to 1043); `Confirm` with its Secure Boot choice (near 1045 to 1110, the pattern for a two-tile choice); `Working` (near 1150 to 1225); `BiosConfirm` and `LabsTools` (near 1225 to 1368); the done screen `Result` (near 1490 to 1610). `ForgeService.kt`: `runTool`, `runBios`, `startBios`, `startTool`, the `BiosJob` object and the constants. `core/Fat32.kt` only the public functions `BiosJob` calls. Tests: `BiosJobTest.kt`. `android/ci/layout-check.sh` and `android/ci/layout_check.py` whole.
- You own: `MainActivity.kt` and `ForgeService.kt` (only the places named), `BiosJobTest.kt` (additions only), the two layout check files, and new small files for a pure function and its test. `core/Fat32.kt` only if making a FAT32 drive with no file needs a change there, and then with a test in `Fat32Test.kt` (additions only; the three golden hashes must not change).
- Out of scope, do not build: a file on an **exFAT** drive (next piece; with exFAT chosen the file row is not shown); the docs pages; version numbers; the catalog; the Update button.

## What to build
1. **Start screen.** The Format drive tile's subtitle becomes "Empty drive: exFAT or FAT32". Nothing else changes there; the main button still reads "Format drive".
2. **The confirm screen for Format drive** gets, above the erase button:
   - "Format as": two tiles side by side, like the Secure Boot choice: "exFAT" / "Big files, most devices" (the default) and "FAT32" / "BIOS updates, older devices".
   - With FAT32 chosen: a line "Put a file on it (optional)" with a quiet button "Choose file" (the same picker as today, `pickBios.launch(ForgeService.PICK_TYPES)`, the same `BiosJob.look` check against this drive). After a good pick the screen shows what will be put on the drive (the file name, or for the maker's zip its file names, at most six "and N more", as today), the name field for a single file with its hint "A BIOS flash button needs the exact name the board's manual gives.", and a quiet "Remove file". A pick that can't be used shows its message in red there; "Reading the file..." shows while it is read and the erase button is off meanwhile.
   - The erase warning names what will be made: for exFAT the text of today; for FAT32 what `BiosConfirm` says today about the drive (one FAT32 part of at most 32 GB, the rest left empty on a bigger drive), with or without the file.
   - The erase button reads "Erase and format".
3. **The job.** exFAT: exactly today's `startTool(FORMAT_ID)`. FAT32 with a file: today's `startBios` (same size rule: only the confirmed drive, refused when the size is unknown or differs). FAT32 with no file: the same job with nothing to copy; make `BiosJob` and `runBios` take "no file" (an empty source), keeping every safety rule.
4. **Working and done screens.** FAT32 with no file: "Formatting <drive>" and the done screen "Drive formatted" with "<drive> is now one empty FAT32 drive." (plus the rest-left-empty sentence on a drive over 32 GB, if today's BIOS done screen has one). With a file: keep today's BIOS wording for progress, and on the done screen title "Drive formatted", then the line that names the files on it and the BIOS flash button hint, as today. Errors and cancel keep today's sentences ("The drive is unfinished, so make it again before using it." / "The drive wasn't changed.").
5. **Remove the old place.** The "BIOS update drive" card leaves the Labs page, and `BiosConfirm` as its own screen goes (its parts live on the Format confirm screen now). Remove what this makes dead (state, demo names, strings). The Labs page keeps its settings, "Test a drive" and "Check a drive". Demo names: `confirm-bios` becomes `confirm-format-fat32` (FAT32 chosen, a single file picked, name field showing), add `confirm-format` (exFAT chosen), `done-bios` becomes `done-format-fat32`.
6. **Put the choice of job and the confirm screen's words in one small pure function** (new file, plain inputs: format chosen, whether a file is picked, zip or single, drive size if known; output: warning text, whether the file row and name field show, erase button on or off) so a unit test reaches it.

## Done, as checks (write the tests first; say in the report how you saw each new test fail before the change)
1. `BiosJobTest` (additions): a FAT32 drive made with no file is a valid empty FAT32 drive of the same layout as with a file (same partition table and boot sector fields the existing tests check), nothing written when the drive's size differs from the confirmed one, the gate is free afterwards. All 13 existing tests keep passing unchanged.
2. New test class for the pure function: exFAT hides the file row; FAT32 shows it; a single file shows the name field, a zip does not; while reading, the erase button is off; the warning names FAT32 and the 32 GB rule only for FAT32.
3. Layout check, the regression scenario for the owner's bug: `layout-check.sh` opens `confirm-format` and `confirm-format-fat32` at all its setups; `layout_check.py` fails with a plain message ("the Format drive screen offers no FAT32") when the texts "exFAT" and "FAT32" are not both on the `confirm-format` screen, and fails when "Choose file" is missing on a FAT32 screen with no file; the erase button must be on the screen and no label cut, as for the other confirm screens. The `labs-tools` entry gets the main button label that page has now. Do not loosen any existing check. Prove the Python part without a device: run `layout_check.py` on small hand-made dump files with and without the texts and show both results in the report.
4. Commands that must pass: the Android line from `builder-rules.md` with `:app:assembleDebug :app:testDebugUnitTest` (the whole app's unit tests, no `--tests` filter; 335 pass today, none removed; a test of something this brief removes may change only as far as the removal forces, and the report lists each such line), `bash -n android/ci/layout-check.sh`, `python3 -I -c 'import ast,sys; ast.parse(open(sys.argv[1]).read())' android/ci/layout_check.py`, and `~/.cache/handheld-forge/check-venv/bin/ruff check --no-cache .` (lines at most 110 characters).
5. Size: about 350 changed lines without the tests. If it grows past 500, stop and report.

## Not provable here (say so in the report)
The layout check on the emulator, the look on a real phone, a real drive in a board's BIOS flash tool (the coordinator and the owner).

## Report
As `builder-rules.md` says, with **Docs lines** for `README.md`, `docs/details.md` and the 1.2 release notes (where it is, the words on the screen).
