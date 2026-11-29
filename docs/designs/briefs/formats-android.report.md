# formats-android

## Ran
Full run on the tree that was committed: :app:assembleDebug :app:testDebugUnitTest (builder-rules.md Gradle line in the dev box, --max-workers=12, no filter): exit 0, nothing printed but the SDK XML version warning.
    From the result files: 394 tests, 0 failed, 1 skipped (Ext4Test.imagesForTheRealTools, not touched here).
    FormatChoiceTest 6, BiosJobTest 23, NtfsTest 26.
bash -n layout-check.sh: exit 0. ast parse of layout_check.py: exit 0. ruff: "All checks passed!", exit 0.

How the new tests failed before the change:
    FormatChoiceTest and BiosJobTest: the test sources did not compile (no DriveFormat, no format argument).
    BUILD FAILED, exit 1.
    NtfsTest.aNegativeFileSizeAndAnMftOver256MibAreRefused: "expected IllegalArgumentException to be thrown, but
    nothing was thrown" (26 tests, 1 failed). The other new tests were set aside for that run.
    NtfsTest.aMissingUpcaseTableSaysSo: could not compile before (no unpackUpcase). For the run above, unpackUpcase
    was already in, so it was never seen failing on behaviour.

Layout check, Python part, on hand-made dumps:
    All four formats and Choose file:  "ok   confirm-format" (exit 0)
    NTFS missing:  "FAIL confirm-format: the Format drive screen is missing a format" (exit 1)
    1.2's screen (exFAT and FAT32, no Choose file):
        FAIL confirm-format: the Format drive screen is missing a format
        FAIL confirm-format: "Choose file" is not on the exFAT screen   (exit 1)
    HEAD's script on that same screen: "ok   confirm-format" (exit 0), so it would not have noticed.

NTFS review points (brief item 6):
    Missing table: plain IOException. Negative size and an MFT over 256 MiB: refused with "These files don't fit
    on the drive."
    Cluster bitmap near 2 TB (64 MiB): KEPT as one array. The manifest has largeHeap, it is allocated once and the
    write and read-back never copy it, so a 512 MB heap has room. Not measured on the S25. The golden test passes.

Size: about 290 lines added and 90 removed without tests, 110 of the added in the new core/ExFatFiles.kt.

## Device proof
none

## Not verified
- The layout check on the emulator.
- The look on a real phone. Risk: the 2 by 2 tiles are one row taller than before, so on the large font (1.3)
  "Choose file" may be below the fold, and the layout check would then fail on it.
- The start screen with the longer subtitle: both tool tiles now have three subtitle lines and grow with a large
  font. Not seen on any screen.
- A real drive in each format, and whether Windows, Linux or a board accept it. exFAT with files has only been
  read back by this app's own ExFatVolume.
- The service and screen wiring (startBios, runBios, switching format after picking a file) has no unit test.
- Heap use on the S25 for a drive near 2 TB.
- exFAT: the fit check counts clusters. On a drive filled to the last few clusters by many files, adding could
  still fail after the erase ("Not enough free space in one piece"). Not tested at that boundary.

## Changed beyond the brief
Rewrites in FormatChoiceTest that the design forced:
- Removed exfatHidesTheFileRowAndIgnoresAPickedFile and fat32ShowsTheFileRow (exFAT now has a file row):
  replaced by everyFormatShowsTheFileRow.
- aSingleFileShowsTheNameFieldAndAZipDoesNot: now runs for all four formats; FormatJob.FAT32_FILE is FILE.
- theEraseButtonIsOff...: exFAT used to ignore "reading"; now the button is off while reading for every format.
  Split into two tests (reading, unknown size).
- theWarningNamesFat32...: now covers the four formats. The exact exFAT sentence is still asserted.
BiosJobTest and NtfsTest: additions only.

Choices the brief did not spell out:
- A picked file is checked against the chosen format (FAT32 refuses 4 GB and over, and over 32 GB in all). Switching
  format checks it again; if it can't go on, it is dropped and the message shows in red. Format tiles ignore taps and
  "Remove file" is off while a file is being read.
- Warnings: NTFS "...leaving one NTFS drive named USB DRIVE, for Windows PCs." ext4 "...leaving one ext4 drive named
  USB DRIVE, for Linux PCs. Windows and Mac can't read it." exFAT drops "empty" when a file is picked.
- exFAT with files: every file is read to its end before the drive is erased, a repeated name goes on once, and
  the progress bar measures the files, not the quick format.
- Working screen: always "Formatting <drive>" with the normal "Writing to the drive" line. The "Making a BIOS drive"
  title, the "Copying the BIOS files" line and BIOS_NAME are removed. The Stop question for any format now says
  "A partly made drive can't be used until you make it again."
- Start screen: Ventoy tile also has three subtitle lines (titles stay level).
- Internal names (BiosJob, startBios, FLAG_BIOS, BiosPick) were kept to keep the change and the tests small.

## Docs lines
README.md:
    Format drive: erase a USB drive as exFAT, FAT32, NTFS or ext4, and put a file on it if you like.
docs/details.md (replaces the 1.2 Format drive paragraph for Android):
    On the start screen tap Format drive, pick the drive, then tap the Format drive button. Under "Format as" choose
    "exFAT" (Big files, most devices; the default), "FAT32" (BIOS updates, older devices), "NTFS" (Windows PCs) or
    "ext4" (Linux PCs). "Put a file on it (optional)" has "Choose file" for every format: one file, or a zip
    (everything in the zip is copied). A single file can be renamed under "Name on the drive". "Erase and format"
    does it. FAT32 makes one partition of just under 32 GB at most and can't hold a file of 4 GB or more. Windows
    and Mac can't read ext4. NTFS and ext4 can't be made on drives over 2 TB.
1.3 release notes:
    Format drive now offers exFAT, FAT32, NTFS and ext4, and each can put a file on the drive after formatting.

## Commit(s)
adebb8c9994ad9f97b6f719a993f5809afbd3cce


## After the review (fix builder 11:02 to 11:06, b184f6c)

# Fix round for formats-android

## Ran
Gradle line from builder-rules.md (12 threads, build in /tmp/handheld-forge-build/formats-android/, deleted afterwards).

- Before the fixes (new tests, with stubs that kept today's behaviour for `refusal` and the `refused` flag):
  `35 tests completed, 4 failed`, `BUILD FAILED`.
- After, `:app:assembleDebug :app:testDebugUnitTest` with no filter: exit 0.
  Result files: 400 tests, 0 failures, 0 errors, 1 skipped (`Ext4Test.imagesForTheRealTools`, skipped by its own assumption).
- The tests ran on the files that were then committed unchanged. They were not run again after the commit.

How each fix's test failed before:
1. Reserved names: `aNameTheFormatKeepsForItselfIsRefusedBeforeAnythingIsWritten`: "expected IllegalArgumentException to be thrown, but nothing was thrown".
2. Wake lock: `theFormatJobStaysAwakeAsLongAsTheImportJob`: expected `4 * 60 * 60 * 1000L`, was `60 * 60 * 1000L`. It reads the service's source, since the service can't run in a unit test.
3. exFAT reserved names: the exFAT cases (`nul`, `com1.bin`) of the test in 1. That test stops at its first failure (an NTFS case), so the exFAT cases were not seen failing on their own.
4. exFAT up-case: **no failing test was possible.** `exfatTakesForOneNameWhatTheDriveTakesForOne` passed before and after. The drive's table is built with `Character.toUpperCase`, which is what `uppercaseChar` does, so the two did not disagree. Both now call one function (`ExFat.upcase`), so they can't drift apart.
5. Drive too large with no file: `aDriveAFormatCantBeMadeOnIsSaidBeforeAnyFileIsPicked` ("exFAT: null") and `FormatChoiceTest.aRefusedDriveTurnsTheEraseButtonOff`.

## Device proof
none

## Not verified
- No emulator or device: the red message and the Erase button state on screen, and the layout check (the coordinator runs it).
- The `MainActivity` wiring of the drive check has no unit test. Erase stays on for the moment the check is running; the job itself still refuses before writing.
- A reserved name typed into "Name on the drive" is not refused on the confirm screen. The job refuses it after Erase is tapped, before any write.
- FAT32 still accepts names Windows keeps (CON and the like). The review did not ask for it, and its writer does not drop them.

## Changed beyond the brief
- The drive check runs for every format and also when the confirm screen opens or the drive changes, not only on a format change, so a drive over 2 TB shows the message with exFAT too.
- NTFS also refuses the names of its own system files (such as $MFT): its writer dropped those silently in the same way.
- The NTFS and ext4 refusals are in the job's plan, not in the writers, whose plans still leave such names out (their existing tests expect that). `Ntfs.write`'s log line for a Windows name can no longer be reached from the app.
- `ExFat.kt` got the small `upcase` hook, used by its table builder; `Ntfs.kt` got the two shared checks.
- Size: 137 lines added and 15 removed in all, tests included.

## Docs lines
- README.md / docs/details.md: "Format drive refuses a file whose name the chosen format keeps for itself (such as CON.txt on exFAT or NTFS, or lost+found on ext4) before anything is erased."
- 1.3 release notes: "Format drive now says before erasing when a file's name or the drive's size won't work with the chosen format."

## Commit(s)
b184f6c929e170de2421ccbd761eb10e1b25f0af Format drive: refuse reserved names and drives too large before erasing, stay awake for big files
