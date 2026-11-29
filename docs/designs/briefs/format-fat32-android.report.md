# format-fat32-android

## Ran
Before the change (new tests written first), the two new test classes: exit 1, did not compile.
    BiosJobTest.kt:250:9 Null cannot be a value of a non-null type 'Function0<InputStream>'.
    FormatChoiceTest.kt:13:9 Unresolved reference 'formatScreen'.
    FormatChoiceTest.kt:19:26 Unresolved reference 'FormatJob'.
    BUILD FAILED in 9s
After: :app:assembleDebug :app:testDebugUnitTest (no filter): exit 0, only an SDK XML version warning printed.
    From the result files: total 342, skipped 0, failed 0 (335 before plus 7 new).
    BiosJobTest tests=15 (13 unchanged, 2 added); FormatChoiceTest tests=5. No existing test line changed or removed.
bash -n layout-check.sh: exit 0. ast parse of layout_check.py: exit 0. ruff: "All checks passed!", exit 0.

Layout check, Python part, on hand-made dumps:
    Old script (HEAD~1), confirm-format dump without exFAT/FAT32: "ok   confirm-format" (exit 0), so it missed the bug.
    New script, both texts, and Choose file after the tap: "ok   confirm-format" (exit 0)
    New script, neither text:
        FAIL confirm-format: the Format drive screen offers no FAT32
        FAIL confirm-format: "Choose file" is not on the FAT32 screen   (exit 1)
    New script, both texts, no Choose file after the tap:
        FAIL confirm-format: "Choose file" is not on the FAT32 screen   (exit 1)
    confirm-format-fat32 with the erase button: ok (exit 0); missing main label: FAIL (exit 1)
    --center with.xml FAT32 printed "300 425".

Size: about 360 changed lines without tests (limit 500).

## Device proof
none

## Not verified
- The layout check on the emulator, including the new tap on FAT32 (never run against adb).
- How the screens look on a real phone. In particular, at the large font (1.3) whether "Choose file" is on the
  screen without scrolling; if it is below the fold, the layout check will fail there.
- A real drive, and a real drive in a board's BIOS flash tool.
- The service wiring (startBios / runBios with no file) has no unit test; BiosJob, which it calls, does.

## Changed beyond the brief
Small choices the brief did not spell out:
- layout-check.sh taps FAT32 on confirm-format and dumps again, because neither demo is "FAT32 with no file".
  layout_check.py got a "--center" mode to find where to tap.
- Empty FAT32 done screen: if the drive was not let go of cleanly, it adds "Eject it in Android's storage
  settings before you unplug it."
- A failed FAT32 job is now titled "The drive wasn't finished" (was "The BIOS drive wasn't made"), and the
  notifications read "The drive is formatted" / "The drive wasn't finished".
- The erase button is off for reading or unknown size only with FAT32; exFAT ignores the picked file.
- Leaving the confirm screen resets the choice to exFAT and forgets the file.
- ForgeService got FORMAT_NAME ("Format drive"), shared with the tile, as the job name for an empty FAT32 drive.
- The FORMAT entry's edition text is now "exFAT or FAT32".
- core/Fat32.kt was not changed.

## Docs lines
README.md:
    Format drive: erase a USB drive as exFAT or FAT32. With FAT32 you can put a file on it, for example a BIOS update.
docs/details.md (replaces the Labs "BIOS update drive" text for Android):
    On the start screen tap Format drive, pick the drive, then tap the Format drive button. Under "Format as" choose
    "exFAT" (Big files, most devices; the default) or "FAT32" (BIOS updates, older devices). With FAT32,
    "Put a file on it (optional)" has "Choose file": a BIOS file or the maker's zip (everything in the zip is
    copied). A single file can be renamed under "Name on the drive". "Erase and format" does it. FAT32 makes one
    partition of just under 32 GB at most; space beyond that is left unformatted. Labs is not needed.
    Labs keeps its settings, "Test a drive" and "Check a drive".
1.2 release notes:
    Format drive now offers exFAT or FAT32, and with FAT32 can put a file on the drive after formatting.
    The BIOS update drive moved here from Labs.

## Commit(s)
d2be8bbd4c7e4f14c60762e3b3d352e2703f2e73
