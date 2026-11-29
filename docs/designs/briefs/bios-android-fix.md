# Piece 5b, fix round: four small findings on the phone's BIOS update drive

Read first: `builder-rules.md` in this folder and the piece's brief `bios-android.md`. Worktree `~/Projects/Handheld-Forge-wt/bios-android`, branch `bios-android` (it already holds the piece at 6ac94e6; add one commit on top), build folder `/tmp/handheld-forge-build/bios-android/`. Running at the same time: nothing else on your files. **Do not start an emulator or run the layout check** (the coordinator runs it on the final commit).

## Outcome in the owner's words
The BIOS helper only ever erases the drive that was confirmed, and when something goes wrong it says plainly what state the drive is in.

## Files
- Read: `ForgeService.kt` only `runBios`, `startBios` and the `BiosJob` object; `BiosJobTest.kt`; `MainActivity.kt` only the `BiosConfirm` call (where `ForgeService.startBios` is called) and the done screen's line `ok && bios ->`; `android/ci/layout-check.sh` only the scroll loop for `labs-tools`.
- You own: those places and nothing else. Never `core/Fat32.kt` or its test.

## The four fixes
1. **Only the confirmed drive.** The drive is found again by its USB path when the job starts, so a drive swapped after the confirm screen (same port) would be erased without a word. `startBios` passes the confirmed drive's size in bytes (the `stick.sizeBytes` the confirm screen showed; when it is unknown the job is refused the same way), `BiosJob.run` takes it as `expectedBytes` and, inside `withDrive` before planning, refuses when the opened drive's `sizeBytes` differs: "This isn't the drive you confirmed. Check the drive and start again." Nothing is written.
2. **An error after the erase says the drive is unfinished.** Cancel already says "The drive is unfinished, so make it again before using it." or "The drive wasn't changed."; the error branch of `runBios` shows only the bare message. Add the same sentence after the message in the error branch, by the same `erased` flag. Put the choice of sentence in one small pure function in `BiosJob` that both branches use, so a test reaches it.
3. **The done screen names at most six files.** A zip with many files makes the done screen list every name. Show the first six and " and N more", as the confirm screen does (one shared helper, not two copies).
4. **The layout check's scroll loop can't end early on a stale dump.** In `android/ci/layout-check.sh`, delete the local dump file before each new dump inside the scroll loop, and fail the script with a plain message when a dump did not arrive (instead of comparing against the old one).

## Not taken (do not change)
A zip with tens of thousands of members is slow (written down for piece 5a); the picked file being lost when the screen is rebuilt while "Reading the file..." shows; the wording "It's safe to unplug." (to be proven on a real phone).

## Done, as checks (write the tests first; say in the report how you saw each new test fail before its fix)
1. `BiosJobTest`: a drive whose size differs from `expectedBytes` is refused with that message, the drive image is unchanged and the gate is free afterwards; the right size still works (the existing tests pass with the right size given).
2. `BiosJobTest`: the sentence function gives "The drive is unfinished, so make it again before using it." when erased and "The drive wasn't changed." when not; and a job that fails after its first write reports erased (use a drive that fails on a later write).
3. A test for the six-names helper: 6 names give no "more", 7 give "and 1 more".
4. All 10 tests already in `BiosJobTest` keep passing; you may add the new `expectedBytes` argument to their calls and nothing else in them.
5. Commands that must pass: the Android line from `builder-rules.md` with `--tests '*BiosJobTest' --tests '*Fat32Test' --tests '*DriveGateTest'`, `:app:assembleDebug`, and `bash -n android/ci/layout-check.sh`.
6. Size: about 90 changed lines.

## Not provable here (say so in the report)
A real drive swapped on a real phone; the layout check itself (the coordinator runs it).
