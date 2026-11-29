# Report: ntfs-android

## BLOCKED: the branch does not build until one line in Fat32.kt changes
The brief says to reuse FAT32's name rules and not copy them. `Fat32.clean` is **private** and `Fat32.kt` is not this piece's file, so I did not edit it. `Ntfs.kt` calls `Fat32.clean`.
**Needed** (android/app/src/main/java/io/github/ravenor907/handheldforge/core/Fat32.kt, line 71):

    -    private fun clean(name: String): String {
    +    internal fun clean(name: String): String {

With that one change, in a throwaway copy in RAM, everything passed. The coordinator should apply it and rerun the Android line.
(ext4-android met the same wall and copied the rules; `Ext4.kt` could call the same function afterwards.)

## Ran
- Scratch copy (one word changed), NtfsTest only: exit 0; 24 tests, 0 failures, 0 skipped. The debug APK holds ntfs_upcase.bin (117628 bytes).
- Scratch copy, `:app:assembleDebug :app:testDebugUnitTest`: exit 0; `tests 366 failures 0 errors 0 skipped 0`. Ntfs.kt and NtfsTest.kt compared byte for byte with the worktree's: same.
- Real worktree on the commit: **exit 1**: `Ntfs.kt:176:30 Cannot access 'fun clean(name: String): String': it is private in '.../core/Fat32'.` / `BUILD FAILED in 4s`
- ruff: `All checks passed!`
- All four golden cases reproduce (hash, placed files, skipped names).
- Size: Ntfs.kt 837 lines, ntfs.py 690 (1.21 times; limit 1.3). NtfsTest.kt 453.

## Device proof
none

## Not verified
- A real drive, a real phone, Windows opening the drive.
- The Linux NTFS tools were not run on images made by the Kotlin code. It rests on the golden hashes (metadata) and the app's own reader (file data).
- A release (minified) build: that the table still loads there.
- Memory on a phone: a 2 TiB plan holds about 70 MiB (the 64 MiB bitmap is one array). Planned in unit tests with a 2 GB heap only.
- The same-name comparison and reserved names use Android's Unicode tables; they may differ from the desktop's Python for very new letters. Unit tests run on the PC's Java.
- Tests-first: the tests were written before the code, but were not run failing (they could not compile without it). The golden test passed on its first run.

## Changed beyond the brief
- New file `android/app/src/main/resources/ntfs_upcase.bin`: a byte copy of handheld_forge/ntfs_upcase.bin. Not in my "you own" list, but the spec says both apps carry the file and to copy it. A test fails if the two ever differ. (The other way would be a build.gradle.kts change.)
- Ntfs has its own copies of the message strings (too small, too big, don't fit, bad drive): they are private or inline elsewhere. The name rules are not copied.
- Its "same name without case" works per code point, as the NTFS spec asks, so it is not Fat32's per-char one.
- `write` is `Fat32.write` itself (built from a Fat32.Plan); only the log lines differ, as on the desktop.
- `now` is an `Instant` (UTC by type); `volumeId` is a Long of 64 raw bits.
- `readVolume` returns name, size and data offset (no bytes), as the desktop's.

## For the wiring piece
`Ntfs.plan(driveBytes, sector, sources.files, Random.nextLong(), Instant.now())`, then `Ntfs.write(dev, plan, sources.openers, stage, log, cancel, verify)`; sources from `Fat32.sourcesFor` (two of its messages say "BIOS file").

## Docs lines
none (nothing user-visible until Format drive uses it)

## Commit(s)
- 679c6024fd8ded075ca6ef2df3a66a578135cd7f The phone app can write NTFS itself, byte for byte like the desktop (does not build without the line above)

Coordinator, 10:46: applied the one-word change (Fat32.clean internal) as its own commit; landing runs the full check.
