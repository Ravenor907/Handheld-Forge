# Piece `formats-android` (version 1.3): Format drive offers exFAT, FAT32, NTFS and ext4, each with an optional file

Read first: `builder-rules.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/formats-android`, branch `formats-android`, build folder `/tmp/handheld-forge-build/formats-android/`. Merged before you start: 1.2's `format-fat32-android` (Format drive offers exFAT or FAT32, a file with FAT32), `ext4-android` (`core/Ext4.kt`) and `ntfs-android` (`core/Ntfs.kt`). Other helpers may run on the desktop app; never touch `handheld_forge/` or `tests/`. **Do not start an emulator** (the coordinator runs the layout check).

## The owner's request (2026-11-29 09:49 and 09:55)
"Can we just actually add all the most common formats to the format button? All of them get the add a file afterwards if it's applicable."

## Outcome in the owner's words
I tap Format drive and pick my drive. On the next screen I choose exFAT, FAT32, NTFS or ext4 and, if I want, a file from my phone. I confirm; the drive is formatted in that format and the file is on it.

## Files
- Read: `format-fat32-android.report.md` and its brief (what 1.2 built), `FormatScreen.kt` (the pure choice function), `MainActivity.kt` (the Format confirm screen, Working and done screens), `ForgeService.kt` (`startBios`, `runBios`, `startTool`, `BiosJob`), `core/ExFat.kt` (`format`), `core/ExFatVolume.kt` (`add`, `addStreaming`, `verify`), `core/Fat32.kt`, `core/Ext4.kt`, `core/Ntfs.kt` (public API only). Tests: `BiosJobTest.kt`, `FormatChoiceTest.kt`. `android/ci/layout-check.sh` and `layout_check.py`.
- You own: `FormatScreen.kt`, `MainActivity.kt` and `ForgeService.kt` (Format drive parts only), `BiosJobTest.kt` and `FormatChoiceTest.kt` (additions; rewrites only where the design forces them, listed in the report), the two layout check files, new small files if needed.
- Out of scope: the writers' internals (`Fat32.kt`, `Ext4.kt`, `Ntfs.kt`, `ExFat.kt`) unless a write path needs a hook, then with a test; the desktop app; docs; version numbers.

## What to build
1. **Start screen:** the Format drive tile's subtitle becomes "Empty drive: exFAT, FAT32, NTFS or ext4".
2. **"Format as": four tiles** in a 2 by 2 grid in the Secure Boot tile style: "exFAT" / "Big files, most devices" (default), "FAT32" / "BIOS updates, older devices", "NTFS" / "Windows PCs", "ext4" / "Linux PCs". The file row ("Put a file on it (optional)", "Choose file", "Remove file", the name field for a single file, "Reading the file...") shows for **all four**. The erase warning names the format; FAT32 keeps its 32 GB sentence. The erase button is off while a file is read or the size is unknown, for every format once a file is picked.
3. **The jobs.** exFAT with no file: today's `startTool(FORMAT_ID)`. exFAT with a file: format as today, then open the new volume with `ExFatVolume` and add the file(s) with its existing add, verify (read back) unless the setting says skip. FAT32: today's path. NTFS and ext4: the FAT32 path's shape (plan, write regions and file data, read back) with `Ntfs` and `Ext4`. Every safety rule of `runBios` stays for all four: only the confirmed drive, size must match, the drive gate, cancel and error sentences.
4. **Working and done screens:** "Formatting <drive>", then "Drive formatted" and "<drive> is now one empty <format> drive." or the line naming the files on it. The BIOS flash hint only with FAT32.
5. **Pure function** (`FormatScreen.kt`) takes the format as one of four values and returns the warning, which rows show and whether the button is on.

6. **From the review of `ntfs-android` (10:48), in `core/Ntfs.kt` (you may edit it for these, with tests):** loading `ntfs_upcase.bin` throws a plain `IOException("The NTFS table is missing from the app")` instead of `!!`; `plan` refuses a negative file size and refuses (with the "don't fit" message) a plan whose MFT would pass 256 MiB; on a drive near 2 TB the 64 MiB cluster bitmap is the biggest single array: if `runtime.maxMemory()` on the S25 class (heap limit 512 MB) leaves room, keep it, else write the bitmap region in pieces (bytes unchanged; the golden test must still pass). Say which in the report.
7. The zip messages of `Fat32.sourcesFor` that say "BIOS file" become neutral ("the file", "the zip"), since every format uses them now.

## Done, as checks (write the tests first; say in the report how each new test failed before the change)
1. `FormatChoiceTest`: each of the four formats shows the file row; the warning names the format; the 32 GB sentence only for FAT32; button off while reading for each.
2. Job tests (on an in-memory block device, like `BiosJobTest`): for each of NTFS and ext4, with and without a file, the drive holds what the writer's `plan` says and `readVolume` lists the file; exFAT with a file: `ExFatVolume` lists the file and its bytes match; size mismatch writes nothing; the gate is free afterwards.
3. Layout check, the regression scenario: `layout-check.sh` opens the Format confirm screen and `layout_check.py` fails with "the Format drive screen is missing a format" unless "exFAT", "FAT32", "NTFS" and "ext4" are all on it, and with "Choose file" missing on the exFAT screen (it shows for every format now). Do not loosen any existing check. Prove the Python part on hand-made dump files, both results in the report.
4. Commands that must pass: the Android line from `builder-rules.md` with `:app:assembleDebug :app:testDebugUnitTest` (no filter, none removed), `bash -n android/ci/layout-check.sh`, the ast parse of `layout_check.py`, and the ruff line.
5. Size: about 400 changed lines without the tests. Past 600, stop and report.

## Not provable here (say so in the report)
The layout check on the emulator, the look on a real phone, a real drive in each format.

## Report
As `builder-rules.md` says, with **Docs lines** for `README.md`, `docs/details.md` and the 1.3 release notes.
