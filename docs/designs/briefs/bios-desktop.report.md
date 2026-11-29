# bios-desktop

## Ran
On commit 9320bf6843ea362f94ba0d1e74d236d426e6df8e:
- `QT_QPA_PLATFORM=offscreen PYTHONPATH=. ~/.cache/handheld-forge/check-venv/bin/python -m pytest -q -rs -p no:cacheprovider --basetemp=/tmp/handheld-forge-build/bios-desktop/pytest tests/test_fat32.py tests/test_drive_tools.py tests/test_config_and_gui.py tests/test_jobs.py`: `77 passed, 30 subtests passed in 9.79s`, no skips listed, exit 0.
- `ruff check --no-cache .`: `All checks passed!`, exit 0.
- tests/test_fat32.py and tests/fat32_golden.json are unchanged.

Before the commit, the same pytest line failed once (1 failed, 76 passed: going back from the BIOS confirm landed on the main screen) and ruff failed once (one long line). Both fixed in the code; no test was changed for it.
Looked at headless screenshots of the Labs page, the confirm screen and the done screen.

## Device proof
none

## Not verified
- A real drive in a real board's BIOS flash tool.
- A real block device through udisks (password window, O_DIRECT, 4096-byte sectors, eject). Only sparse image files with udisks faked.
- The file chooser itself (faked in the test) and the working screen during a real job.
- The command line's real run (the test fakes the job; it checks the Labs gate and the arguments).
- The full tools/check.sh (the coordinator's, at merge).

## Changed beyond the brief
- Command line: `handheld-forge bios --device /dev/sdX FILE [--name N] [--yes]`, gated on Labs like the other tools; it follows the "skip the read-back check" setting.
- The drive is ejected when the job is done, so "safe to unplug" is true (Format and the drive test don't eject).
- The ordinary confirm screen's shared part moved into `_show_confirm`; the confirm text is now plain text because file names go in it.
- Opening Labs now stops the confirm screen's 3 second check timer (Labs can be opened from that screen).
- Size: 357 added and 24 removed lines (about 400 asked).

## Worth knowing (not changed)
- The third card sits below the fold at the window size used in tests (620 x 760); the Labs page scrolls to it.
- The shared progress text counts in GB with one decimal, so a small BIOS file shows "0.0 of 0.0 GB". Fixing it needs progress.py, which this piece doesn't own.
- Session context passed 100k during this piece; no hand-off was updated (not this piece's file).

## Docs lines
For README / docs/details.md (Labs tools):
"BIOS update drive (Labs): choose a BIOS file or the maker's zip, and the app formats the drive with one FAT32 partition of up to just under 32 GB (the rest is left unformatted), copies the file (or every file in the zip) to its top folder, reads it back and ejects the drive. The drive is erased. A single file can be renamed first; a BIOS flash button needs the exact name the board's manual gives, for example MSI.ROM or GIGABYTE.bin."
Command line: "handheld-forge bios --device /dev/sdX file.zip (or a single file with --name MSI.ROM)".

## Commit(s)
9320bf6843ea362f94ba0d1e74d236d426e6df8e

---

## After the review (coordinator, 2026-11-29 05:50; merged as ba785c0)
Three findings, all fixed with tests:
- `jobs.bios_drive` now returns `(names, ejected)`. The done screen says "It's safe to unplug." only when the eject worked, otherwise "Eject it in the file manager before you unplug it."
- File names on the done screen and in the Labs card's note are shown as plain text, never read as markup.
- The `bios` command keeps the PC awake while it runs.
For the phone piece (`bios-android`): the same three points apply (say "safe to unplug" only when the drive was really released; show file names as plain text; hold the wake lock the other jobs hold).
