# catalog-android-rules: reports

## Report (builder 06:27 to 06:31, commit bc93674)

# catalog-android-rules: BLOCKED on one older test

**Needs the coordinator:** `CatalogRefreshTest.patternsAndAddressesCannotHangOrBloatTheList` fails (45 of 46 pass). It keeps an "edge" entry whose 2,000-character address ends in a 1,982-character file name, which rule 4g now forbids (200 at most). I did not change it (my brief allows additions only). Proposed one-line change, line 210 of that test; the address lengths it checks stay the same:

    -        val long = start + "x".repeat(2001 - start.length)
    +        val long = start + "x".repeat(2001 - start.length - 4) + "/iso"

With this applied temporarily, the whole check command exited 0; I then restored the file. The desktop piece may have the same kind of test.

## Ran
Check command (run.sh = builder-rules.md's Android line with the four --tests filters):
- before the fix: "46 tests completed, 3 failed": aKnownSystemCannotLoseItsWarningOrChangeHowItIsWritten (cachyos entry accepted without its warning), aFileNameThatDoesNotBelongDropsTheEntry (up, hidden, slash, query, long all kept), newestBuildHoldingMoreThanABuildKeepsTheKnownOne (build with "/" used).
- theBuiltInListsPassTheirOwnChecks passed before the fix too: it guards the built-in lists against the new rule, so it cannot fail first.
- final, on the commit: "46 tests completed, 1 failed ... BUILD FAILED" (the test above), exit 1.
- with the temporary change: exit 0.
- :app:assembleDebug alone, on the commit: exit 0 (only an SDK XML version warning).

## Device proof
none

## Not verified
- Nothing on a device or emulator (nothing device-specific). The full tools/check.sh runs at merge.
- Whether the desktop app judges a changed "write" the same way (see below).

## Changed beyond the brief
- The phone's Distro has no "write" field, so besides CatalogRefresh.entry I added a small private value (writtenRaw) and a FILE_NAME constant in CatalogRefresh.kt, and a BUILD pattern in Downloader.kt next to newestBuild.
- "write" is compared by effect: raw or not, and only for "iso" systems (compressed images are always written raw), as the desktop loader reads it.

## Docs lines
- A list fetched from GitHub can't remove a known system's warning or change how it is written, and a download whose file name looks wrong is ignored (the built-in entry is used).

## Commit(s)
bc936744626e1f13f78693dc0ef4eec1ff9c29f9

## After the builder (coordinator, 06:32 to 06:39)
- The older test: changed as the builder proposed (the 2,000 character address now ends in the short file name `iso`).
- Added with failing tests first (041b0e8 after the rebase): the file-name rule moved into the image store (`ImageStore.mayHold`) and widened: not the store's own names (`images.txt`, `ventoy`, without case), not its endings (`.verified`, `.part`, `.part.expected`, `.tmp`). The newest-build lookup holds the swapped file name to the same rule, so a pattern that captures the end of the name can't turn `os-1.iso` into `os-2.iso.verified`. The builder's edge test for a 200 character build now uses 193 (file name of exactly 200) and checks that 194 is refused.
- Desktop, same branch (d638da0): a fetched file can't be named `ventoy`.
- Verifier on d638da0, 06:38 to 06:39: PASS (phone: CatalogRefreshTest 23, CatalogTest 8, DownloaderTest 12, VerifyTest 4, none failed; desktop: 64 passed; ruff clean; every check has a test; only the seven expected files changed).
