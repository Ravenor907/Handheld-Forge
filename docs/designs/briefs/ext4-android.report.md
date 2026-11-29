# ext4-android

`core/Ext4.kt` writes one ext4 partition across the whole drive, with optional files in its top folder.
It is not wired into any screen yet (a later piece does that).

## Ran
All on commit 5476a4e, inside the `dev` box where Gradle or e2fsprogs 1.47.4 is used, at most 12 Gradle workers.

- `:app:assembleDebug :app:testDebugUnitTest` -> exit 0. Result files: `tests 350 skipped 1 failures 0 errors 0`
  (the skipped one is the image writer, which only runs with `-Pext4.out`).
- `:app:testDebugUnitTest --tests '*.core.Ext4Test' -Pext4.out=<build>/images` -> exit 0.
- `android/ci/ext4-check.sh <build>/images` -> exit 0:
  ```
  ok big-4g: e2fsck clean, features and label right, 1 files match
  ok empty-64m: e2fsck clean, features and label right, 0 files match
  ok junk-300m: e2fsck clean, features and label right, 300 files match
  ok many-1g: e2fsck clean, features and label right, 300 files match
  ok one-1g: e2fsck clean, features and label right, 1 files match
  All 5 images passed
  ```
- `bash -n android/ci/ext4-check.sh` -> exit 0.
- `ruff check --no-cache .` -> `All checks passed!`, exit 0.

Before the commit, a throwaway test (deleted, not committed) wrote only the metadata of further cases and ran
`e2fsck -fn` on them, all exit 0: 2 TiB, a 60 GB file on 64 GB (two index blocks), 5000 files (more than one
group of inodes), 4096-byte sectors, a left-out short last group, 997 files filling a 64 MiB drive.
Metadata written on 2 TiB: 12,190,208 bytes (limit 64 MiB).
It also showed one bug (a 2040 date gave superblock times in 2176), fixed with a test that failed before the fix.

## Device proof
none

## Not verified
- A real drive, a real phone, Linux mounting it read-write (the box can't mount), and the kernel's own
  background zeroing of the unwritten inode tables.
- Windows or macOS behaviour (neither reads ext4 by itself).
- Dates past 2038 in inodes: they are encoded as the kernel's format document says and as `debugfs` itself
  writes them, but `debugfs` 1.47.4 displays such a time as year 2176 (for its own writes too).
- File data for the cases in the throwaway pass (metadata only there).
- The full `tools/check.sh` (the coordinator runs it at merge).

## Changed beyond the brief
- `android/app/build.gradle.kts`: `-Pext4.out=<folder>` (off by default) passes the property to unit tests.
- A fifth image, `junk-300m`: written over a drive full of old data, to show that nothing relies on zeros.
- **A large file is not one unbroken stretch.** Each block group has its own tables (no `flex_bg`), and backup
  superblocks sit at fixed places, so a file runs on around them: one extent per 128 MiB group it touches.
  So `Placed` has `runs` (list of offset and length) besides `offset`. The wiring piece should use `write`,
  not `offset` plus `size`.
- No blocks reserved for root (mkfs would keep 5%).
- A file called `lost+found` is left out and listed under `skipped`.
- Refused with their own messages: names over 255 bytes ("The name ... is too long."), and a file needing more
  than 1360 extents, about 170 GB ("... is too big for this app to copy to an ext4 drive.").
- `readVolume` returns names and sizes only (no file data, unlike `Fat32.readVolume`).
- The name cleaning rules are copied from `Fat32.kt` (they are private there and that file isn't this piece's).
  The write and read-back steps are likewise a copy adapted to files in several runs.
- `Ext4.kt` is 643 lines (brief: about 600, stop above 800).

## For the wiring piece
- `Ext4.plan(driveBytes, sector, sources.files, UUID.randomUUID(), Instant.now())`, then
  `Ext4.write(dev, plan, sources.openers, stage, log, cancel, verify)`; sources from `Fat32.sourcesFor`.
- Two messages from `Fat32.sourcesFor` mention "BIOS" ("pick the BIOS file"); reword them when Format drive uses it.

## Docs lines
- Format drive (phone), ext4: "ext4 is for Linux. Windows and macOS can't read it without extra software.
  Anyone on a Linux PC can copy files into the drive's top folder without a password."
- Limits: drives from 64 MiB to 2 TB.

## Commit(s)
- 5476a4e4c0acb2a7eb5ea145f83d100c31dac81f The phone app can write ext4 itself: one partition with optional files in its top folder, checked with e2fsck (not yet wired into Format drive)

## Fix round (coordinator filed 10:35)
# ext4-android fix round (review of 5476a4e)

## Ran
Gradle ran in the dev box with the builder-rules options, 12 workers.
- New tests before the fix: `17 tests completed, 2 failed`, exit 1.
  - `readBackCatchesNonZeroPadding` (fix 3): "expected WriteException to be thrown, but nothing was thrown". The drive had a non-zero byte in the last block's padding and the read-back passed it.
  - `groupChecksumIsTheOneDumpe2fsPrints` (fix 2): failed only on its placeholder value (expected 0, got 0x7177). 0x7177 is what `dumpe2fs` printed for group 0 of the cut one-1g partition, with no "EXPECTED" note.
- Old script on the leading-space image: `FAIL space-64m: leading space.bin has other bytes`, exit 1.
- Ext4Test with `-Pext4.out` after the fix: exit 0.
- `ext4-check.sh` on the images, final script, exit 0 (about 12 s):
  big-4g 1 file, empties-4g 3000, empty-2t 0, empty-64m 0, junk-300m 300, many-1g 300, one-1g 1, sector4k-1g 1, space-64m 2; each "e2fsck clean, features and label right"; `All 9 images passed`.
- `:app:assembleDebug :app:testDebugUnitTest`: exit 0; 352 tests, 0 failed, 1 skipped (the image test, which needs `-Pext4.out`).
- `bash -n android/ci/ext4-check.sh`: exit 0. `ruff check --no-cache .`: `All checks passed!`

## Device proof
none

## Not verified
- A real drive, a real phone, Linux mounting it read-write.
- A real drive with 4096-byte sectors (only the image).
- The full `tools/check.sh` (the coordinator runs it at merge).

## Changed beyond the brief
- The script learns the sector size from an optional `<name>.sector` file beside each image, not from a command argument, so one run checks the whole folder. It reads the partition's start from the MBR and requires start x sector size = 1 MiB.
- The script no longer cuts with `dd` (it would read all 2 TB): a short built-in Python step copies only the written parts. It needs `python3` in the dev box (present).
- Added a second name to the leading-space image (two leading spaces).
- One command of mine was refused by Claude Code's safety check (it removed a one-off temporary file inside a shell script). Nothing in it ran; I redid the work without making that file.

## Docs lines
none

## Commit(s)
cd04370ec7e30de11ede5ae3ccfc9d8b0d121196 on branch ext4-android (not pushed). 76 lines added, 12 removed. Build folder removed.
