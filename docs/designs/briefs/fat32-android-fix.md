# Piece 5a, fix round: three review findings on the phone's FAT32 writer

Read first: `builder-rules.md` and `fat32-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/fat32-android`, branch `fat32-android` (it already holds the piece; add one commit on top), build folder `/tmp/handheld-forge-build/fat32-android/`. Running at the same time: a helper on other Android files (`core/CatalogRefresh.kt`, `core/Catalog.kt`, `core/Downloader.kt` and their tests); it touches none of yours.

## Outcome in the owner's words
The phone writes the same BIOS drive as the desktop from the same zip, and a damaged zip is always called damaged.

## Files
- Read: `core/Fat32.kt`, `core/Fat32Test.kt` (under `android/app/src/`), and `handheld_forge/fat32.py` only where a fix says "as the desktop does".
- You own: `core/Fat32.kt`, `core/Fat32Test.kt`. Nothing else; never the golden file or `fat32.py`.

## The three fixes
1. **Zip names as the desktop reads them.** commons-compress follows the Info-ZIP Unicode Path extra field (0x7075); Python's `zipfile` ignores it, so the two apps would name the same member differently. In `openZip`, switch that off (`setUseUnicodeExtraFields(false)`).
2. **A member longer than its header says is "damaged".** When a member really unpacks to more bytes than the size in its header, the phone says "<name> changed size while it was being copied. Start again."; the desktop stops at the header's size, fails the CRC and says "This zip file is damaged. Download it again." (spec point 8). Make the phone say "damaged" for a zip member in that case; a plain file that grew keeps the "changed size" message.
3. **Numbers in the log don't follow the phone's language.** `"%.1f".format(...)` near the "Making a ... GB FAT32 partition" line prints "8,0" in some languages; use `String.format(Locale.ROOT, ...)`.

## Done, as checks (write the tests first; tests 1 and 2 must fail before their fix, and say in the report how you saw that)
1. A test with a zip whose member has a 0x7075 extra field naming it differently from its plain name: the plain name is used.
2. A test with a deflate member whose header size is smaller than its real data: refused with the "damaged" message, and the drive image is unchanged.
3. A test that sets `Locale.setDefault(Locale.GERMANY)` (and restores it) and checks the logged partition size has a dot.
4. All 27 tests already in `Fat32Test` keep passing unchanged, golden hashes included.
5. Commands that must pass: the Android line from `builder-rules.md` with `--tests "*Fat32Test"`, and `:app:assembleDebug`.
6. Size: about 80 changed lines.

## Not provable here (say so in the report)
A real drive on a real phone.
