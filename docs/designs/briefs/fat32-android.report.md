# fat32-android

## Ran
On commit 185b46592cfdd03850b693978a6d3716878d9c42 (05:50), with the build output folder emptied first; the Gradle line was run from a small script holding exactly this command:
- `distrobox enter dev -- bash -c 'cd /home/deck/Projects/Handheld-Forge-wt/fat32-android/android && ANDROID_HOME=$HOME/Android/Sdk ./gradlew --no-daemon -q --max-workers=12 -I /tmp/handheld-forge-build/fat32-android/ram.gradle --project-cache-dir /tmp/handheld-forge-build/fat32-android/cache -Pkotlin.project.persistent.dir=/tmp/handheld-forge-build/fat32-android/kotlin :app:assembleDebug :app:testDebugUnitTest --tests "*Fat32Test"'`
  Last lines: `Warning: SDK processing. This version only understands SDK XML versions up to 3 but an SDK XML file of version 4 was encountered...`, exit 0.
  Test result file: `Fat32Test tests="27" skipped="0" failures="0" errors="0"`. `app-debug.apk` was built.
  The 27 include all three golden SHA-256 values from tests/fat32_golden.json (unchanged).

## Device proof
none

## Not verified
- A real drive on a real phone, and the drive in a real board's BIOS flash tool.
- fsck.fat on images made by the Kotlin code (not asked). The evidence for the layout is the golden hashes (equal bytes to the desktop for those three inputs) and the app's own reader.
- Zip reading on a real Android: it uses commons-compress ZipFile and the IBM437 character set, tested only on the PC's Java. The app had only used commons-compress for streams so far.
- A release (R8 minified) build. Nothing calls Fat32 yet, so it would prove nothing before bios-android; build and try it there.
- Names without the zip's UTF-8 mark (old DOS character set) have no test.
- The full tools/check.sh (the coordinator's, at merge).

## Changed beyond the brief
- **Size: over.** About 450 changed lines were asked; it is 518 lines of Fat32.kt and 467 of Fat32Test.kt (985), as with the desktop piece.
- The tests were written first, but never run against missing code (they could not compile without it).
- The phone checks each zip member's CRC itself: neither Java zip reader does it on this path.
- The read buffer is overwritten before each read-back read, so a read that delivers nothing can't pass (the app's image writer guards against the same thing; the desktop's fat32.py does not).
- Names are upper-cased with Kotlin's uppercaseChar as the spec says. For a few rare letters (some Greek ones) Python's rule in fat32.py may differ, so a clash between two such names could be judged differently. Not tested.

## For the next piece (bios-android)
`val s = Fat32.sourcesFor(file, name)` (name only for a single file; a zip is recognised by content and needs a real File), then `val p = Fat32.plan(dev.sizeBytes, dev.blockSize, s.files, volumeId, diskId, LocalDateTime.now())`, then `Fat32.write(dev, p, s.openers, stage, log, cancel, verify)`. A single file can also be given as `Fat32.Sources(listOf(name to size), listOf { openStream() })`. Refusals are IllegalArgumentException with a plain message, drive and file trouble is WriteException or IOException, cancel is CancelledException. Stages are Stage.WRITE then Stage.CHECK, counting bytes. p.skipped holds left-out names (write logs them). Eject is the caller's job. A plan holds about 17 MB for a 32 GB drive.

## Docs lines
Nothing a user can see yet (no button until bios-android).

## Commit(s)
185b46592cfdd03850b693978a6d3716878d9c42

---

# fat32-android fix round

## Ran
Both runs used the Android line from builder-rules.md, saved as a small script in the build folder:
`cd android && ANDROID_HOME=$HOME/Android/Sdk ./gradlew --no-daemon -q --max-workers=12 -I B/ram.gradle --project-cache-dir B/cache -Pkotlin.project.persistent.dir=B/kotlin :app:assembleDebug :app:testDebugUnitTest --tests "*Fat32Test"` (inside the dev box)

1. Tests written, no fix yet (exit 1): `30 tests completed, 3 failed ... BUILD FAILED in 31s`. Failures read from the test XML:
   - aUnicodePathFieldDoesNotRenameAZipMember: expected `[(plain.rom, 0)]` but was `[(other.rom, 0)]`
   - aZipMemberLongerThanItsHeaderSaysIsDamaged: expected "This zip file is damaged. Download it again." but was "a.rom changed size while it was being copied. Start again."
   - theLoggedSizeHasADotInEveryLanguage: log had `Making a 0,1 GB FAT32 partition on file disk`
2. With the fixes (exit 0): quiet output (only the SDK XML version warning). Test XML: `tests="30" skipped="0" failures="0" errors="0"` (the 27 old ones unchanged, golden included, plus 3 new). `app-debug.apk` was built.

The build folder was deleted afterwards.

## Device proof
none

## Not verified
- A real drive on a real phone (no device allowed or used).
- The desktop was not run on the same crafted zips; its behaviour is taken from the brief and spec point 8.
- The full tools/check.sh (left for the merge).

## Changed beyond the brief
Nothing. Diff: Fat32.kt and Fat32Test.kt only, 52 lines added, 2 changed.

## Docs lines
none

## Commit(s)
63818c3909d38dabc208ab7accc37d0c8eeb2dab (on branch fat32-android)
