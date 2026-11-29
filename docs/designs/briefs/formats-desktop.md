# Piece `formats-desktop` (version 1.3): Format drive offers exFAT, FAT32, NTFS and ext4, each with an optional file

Read first: `builder-rules.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/formats-desktop`, branch `formats-desktop`, build folder `/tmp/handheld-forge-build/formats-desktop/`. Merged before you start: 1.2's `format-fat32-desktop` (Format drive offers exFAT or FAT32, a file with FAT32) and `ntfs-desktop` (`handheld_forge/ntfs.py`). Other helpers may run on the phone app; never touch `android/`.

## The owner's request (2026-11-29 09:49 and 09:55)
"Can we just actually add all the most common formats to the format button? All of them get the add a file afterwards if it's applicable."

## Outcome in the owner's words
I pick Format drive and my drive. On the confirm page I choose exFAT, FAT32, NTFS or ext4 and, if I want, a file. I confirm; the drive is formatted in that format and the file is on it.

## Files
- Read: `format-fat32-desktop.report.md` and its brief (what 1.2 built), `handheld_forge/gui.py` (the Format confirm page, its file row, the worker and result texts), `jobs.py` (`format_drive`, `bios_drive`), `cli.py` (`format`), `udisks.py` (`format_disk`, `create_partition`, `mount`, `unmount`), `builder.py` near line 133 (how `take-ownership` is passed to udisks), `ntfs.py` (public API), `fat32.py` (`sources_for`, name rules). Tests: the Format drive tests in `tests/test_config_and_gui.py`, the FAT32 job tests in `tests/test_jobs.py`.
- You own: `gui.py`, `jobs.py`, `cli.py` (Format drive parts only), those two test files (additions; rewrites only where the design forces them, listed in the report), and new small files if needed.
- Out of scope: the phone app, `ntfs.py` and `fat32.py` internals, the docs pages, version numbers.

## What to build
1. **Start page:** the Format drive tile's subtitle becomes "Empty drive: exFAT, FAT32, NTFS or ext4".
2. **"Format as": four tiles** in a 2 by 2 grid in the Secure Boot tile style: "exFAT" / "Big files, most devices" (default), "FAT32" / "BIOS updates, older devices", "NTFS" / "Windows PCs", "ext4" / "Linux PCs". The file row ("Put a file on it (optional)", "Choose file", "Remove file", the name field for a single file) shows for **all four** now. The erase warning names the format; FAT32 keeps its 32 GB sentence.
3. **The jobs.** One job function `format_drive(drive, fs, source, name, ...)` (keep `bios_drive` working for its tests or fold it in, your choice; tests may not weaken):
   - exFAT: udisks as today (format + partition, label "USB DRIVE"), its fallback kept. With a file: then mount the partition with udisks, copy the file(s) (`fat32.sources_for`, same names and skipped list), sync, read back and compare (unless the "skip the read-back check" setting), unmount.
   - ext4: udisks `format_disk(dos)` + `create_partition` type 0x83 with filesystem `ext4`, label "USB DRIVE" and `take-ownership: True` (so the person owns the top folder), then the same mount and copy for a file. If udisks can't make ext4, show its error; no fallback.
   - NTFS: `ntfs.py` through the same raw path the FAT32 job uses (one password prompt), files written by the writer itself.
   - FAT32: today's job.
   - Every safety rule stays: internal drives refused, only the confirmed drive, too-big refused, cancel leaves no thread, "safe to unplug" only when the eject worked.
4. **Done page:** "Drive formatted" and "<drive> is now one empty <format> drive." or the line naming the files on it, as 1.2 does for FAT32. The BIOS flash hint only with FAT32.
5. **Command line:** `format --fs exfat|fat32|ntfs|ext4` (default exfat) and `--file`/`--name` for every format; `--fat32` stays as a short form of `--fs fat32`.

## Done, as checks (write the tests first; say in the report how each new test failed before the change)
1. GUI (headless), the regression scenario for the owner's request: the confirm page shows all four tiles with Labs off; each tile shows the file row; confirming starts the job with the right format, file and name for each of the four.
2. Jobs: NTFS on a sparse `FileDisk` image gives the bytes `ntfs.plan` says, with a file read back by `ntfs.read_volume`; exFAT and ext4 with a file call udisks in the order format, partition (ext4 with `take-ownership`), mount, then copy into the mount folder (a temp folder in the test), unmount; an udisks error on ext4 is shown and nothing else is written; cancel leaves no thread.
3. Command line: each `--fs`, `--file` with each, `--fat32` still works.
4. Commands that must pass: the pytest line from `builder-rules.md` for the whole `tests` folder, and the ruff line.
5. Size: about 400 changed lines without the tests. Past 600, stop and report.

## Not provable here (say so in the report)
A real drive through udisks (mount, ownership, NTFS opened by Windows).

## Report
As `builder-rules.md` says, with **Docs lines** for `README.md`, `docs/details.md` and the 1.3 release notes.
