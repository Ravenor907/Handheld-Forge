# Piece `ext4-android` (version 1.3): an ext4 writer in the phone app

Read first: `builder-rules.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/ext4-android`, branch `ext4-android`, build folder `/tmp/handheld-forge-build/ext4-android/`. Running at the same time: `ntfs-desktop` (Python files only; never touch them) and a landing job for 1.2 (it changes `MainActivity.kt`, `ForgeService.kt` and the layout check files; you touch none of those). **No emulator.**

## The owner's request (2026-11-29 09:49 and 09:55)
"Can we just actually add all the most common formats to the format button? All of them get the add a file afterwards if it's applicable." Formats: exFAT, FAT32, NTFS, ext4. The phone has no formatter it can use on a USB drive (the app talks to the drive directly), so it writes ext4 itself, as it already does for exFAT and FAT32. The desktop app uses Linux's own `mkfs.ext4` and needs no writer.

## Outcome
Later pieces wire it into Format drive. For this piece: `core/Ext4.kt` turns an empty drive into one ext4 partition across the whole drive, with optional files in its top folder, and `e2fsck` finds nothing to fix.

## Files
- Read: `core/Fat32.kt` (the shape to copy: a pure `plan()` returning regions and placed files, `Sources`/`sourcesFor`, the write and read-back), `Fat32Test.kt`, the BIOS job that writes a `Fat32.Plan` to a drive (grep `Fat32.plan` to find it), and how the phone writes an MBR (grep `0x55` / `0xAA` or `mbr` in `core/`).
- You own (new files only): `core/Ext4.kt`, `Ext4Test.kt`, and a check script `android/ci/ext4-check.sh`.
- Out of scope: any screen, `ForgeService.kt`, `MainActivity.kt`, the BIOS job itself (a later piece wires the writer in), the desktop app.

## What to build
1. **Layout** (write it at the top of `Ext4.kt` in plain words, every choice): MBR, one partition type 0x83 from 1 MiB to the end of the drive (rounded down to 4096), refuse drives over 2 TiB (the MBR limit; reuse the message the exFAT format uses) and under 64 MiB ("This drive is too small"). Block size 4096, 32768 blocks per group, inode size 256, one inode per 64 KiB. No journal (a USB data drive; it mounts as ext4). Features: `filetype`, `extent`, `sparse_super`, `large_file`, `huge_file`, `dir_nlink`, `extra_isize`, `flex_bg` if you need it, and `uninit_bg` (group descriptor checksums, crc16) so groups that hold nothing are marked `INODE_UNINIT`/`BLOCK_UNINIT` with `itable_unused` set and their inode tables are never written. No `metadata_csum`, no `64bit`. Volume label `USB DRIVE`, a UUID and times come in as arguments (reproducible output). Root folder and `lost+found` as mkfs makes them. The top folder (root) is readable and writable by everyone (mode 0777) so the person can copy files onto it on any Linux PC without a password; files are mode 0644, owner 0.
2. **Files in the top folder:** each one in contiguous blocks described by extents (an extent covers at most 32768 blocks; use an extent tree with one index level when a file needs more than 4 extents), sizes and times set. The root folder grows past one block when many files are added (300 files must work). Same name rules as `Fat32.kt` (forbidden letters, the "skipped" list for duplicate names; ext4 is case-sensitive, but keep the FAT32 rule so a maker's zip unpacks the same on every format) and names at most 255 bytes in UTF-8.
3. **API like Fat32.kt:** `plan(driveBytes, sector, files, uuid, now): Plan` (pure: regions in offset order with no overlaps, files with offsets, skipped), and the write and read-back the same way the FAT32 path does, plus a `readVolume` that lists the top folder's files and sizes. Reuse `Fat32.sourcesFor` for files and zips.
4. **Bytes written stay small:** on a 2 TiB drive the metadata written must stay under 64 MiB plus the files. Never write the whole drive.

## Done, as checks (write the tests first)
1. `Ext4Test.kt`: plans for 64 MiB, 1 GB, 64 GB and 2 TiB drives (plan only for the big ones); with no file, one file, a file of 600 MB in a plan (needs the extent index level), and 300 small files; regions sorted and not overlapping; file data inside the partition and not overlapping metadata; duplicates skipped; too small and too big refused; readVolume lists exactly what was written; group descriptor checksums match a crc16 computed independently in the test; a plan for a drive with 4096-byte sectors.
2. When the system property `ext4.out` is set, the test writes four images there: 64 MiB empty, 1 GB with one file, 1 GB with 300 files, 4 GB with one 700 MB file (sparse files; write only the regions and the file data). `android/ci/ext4-check.sh <folder>` runs inside the `dev` box on each: cut the partition out (`dd skip=2048`), `e2fsck -fn` exits 0 with nothing to fix, `dumpe2fs -h` shows the features above and the label, `debugfs -R "ls -l /"` lists exactly the expected names, `debugfs -R "cat /<name>"` of each file gives its bytes (compare SHA-256). Pass the property through Gradle as you see fit (for example a `-P` in `build.gradle` that is off by default).
3. Commands that must pass: the Android line from `builder-rules.md` with `:app:assembleDebug :app:testDebugUnitTest` (the whole app's unit tests; none removed), the image run of check 2 with `ext4-check.sh` all passing, `bash -n android/ci/ext4-check.sh`, and `~/.cache/handheld-forge/check-venv/bin/ruff check --no-cache .`.
4. Size: about 600 lines in `Ext4.kt`. If it grows past 800, stop and report what's left.

## Rules for writing it
Write from the published format description (the kernel's "ext4 Data Structures and Algorithms" document) and what `dumpe2fs` and `debugfs` show. Do not copy code from e2fsprogs or the Linux kernel. Use the tools only to check.

## Not provable here (say so in the report)
A real drive, a real phone, Linux mounting it read-write (the box can't mount).

## Report
As `builder-rules.md` says.
