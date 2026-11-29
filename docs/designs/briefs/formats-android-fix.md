# Fix round for `formats-android` (review of adebb8c, 2026-11-29 11:01)

Same worktree, branch and build folder as `formats-android.md`; its rules hold. No emulator, no device (the coordinator runs the layout check at landing). Tests first, see them fail.

The review found one high and one medium point, and three low ones. All five are taken:

1. **High: a picked file the format won't keep is dropped silently after the erase.** NTFS (`core/Ntfs.kt` `names()`: CON, NUL, AUX, COM1 and the like, with or without an extension) and ext4 (`core/Ext4.kt`: `lost+found`) put such a name in `skipped`, which is only logged; the done screen then says "one empty NTFS drive". Fix: the plan refuses a reserved name with `IllegalArgumentException` and a plain message ("Windows keeps the name CON.txt for itself. Give the file another name." / "ext4 keeps the name lost+found for itself. Give the file another name."), for a single file and for any member of a zip. `BiosJob.look` must hit the same check, so the pick is refused on the confirm screen (red message, file dropped) before Erase can be tapped, and `BiosJob.run` refuses it again before any write. Repeated names in a zip stay as now (the first goes on, the rest are left out and logged).
2. **Medium: the wake lock in `ForgeService.runBios` is 60 minutes;** a big exFAT, NTFS or ext4 file on a slow stick takes longer. Use the same 4 hours as `runImport`.
3. **Low: exFAT accepts names Windows keeps for itself** (`core/ExFatFiles.kt` plan). Refuse them the same way as NTFS (one shared check, so the list of reserved names lives in one place), before the erase.
4. **Low: the exFAT repeated-name check** (`ExFatFiles.kt:36`, `uppercaseChar`) can disagree with `ExFatVolume`'s up-case table, so `add` could throw "is already on the drive" after the erase. Use the same up-case mapping `ExFatVolume` uses for the plan's check.
5. **Low: with no file picked, switching to NTFS or ext4 runs no check,** so a drive over 2 TB is refused only after Erase is tapped. Run the plan check (`BiosJob.look` with no file, or the same check) when the format changes, and show the message in red with Erase off.

Done: the whole-app unit test line of `formats-android.md`, 0 failed; each fix has a test that failed before it (say how in the report). Size: under 200 changed lines without tests.
