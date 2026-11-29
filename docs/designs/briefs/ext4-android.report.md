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
