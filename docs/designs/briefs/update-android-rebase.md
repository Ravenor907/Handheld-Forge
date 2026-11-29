# Piece 4, last step before merging: put the Update button on top of today's main

Read first: `builder-rules.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/update-android`, branch `update-android` (two commits: d515e64 the piece, e043657 its fix round, both verified). Build folder `/tmp/handheld-forge-build/update-android/`. Nothing else runs on these files; the emulator port 5600 is yours.

## Outcome in the owner's words
The phone app has both the Update button and the BIOS update drive, and nothing either one did is lost.

## The job
1. `git -c user.name=Ravenor907 -c user.email=Ravenor907@users.noreply.github.com rebase main` in the worktree. Main now holds the BIOS update drive (piece 5b: `MainActivity.kt`, `ForgeService.kt`, `BiosJobTest.kt`, `android/ci/layout-check.sh`, `android/ci/layout_check.py`), the phone rules for the fetched list, and version 1.1.
2. Resolve the conflicts so that **both sides' behaviour stays, and nothing else changes**:
   - `MainActivity.kt`: main added the BIOS pick, the confirm screen, demo names (`confirm-bios`, `done-bios`) and changed a few existing lines; this branch added the `Updater` object, the Update panel, the top bar's Update word, the clean-up call in `onCreate` and the list reload. Keep all of it.
   - `android/ci/layout-check.sh` and `android/ci/layout_check.py`: this branch passes the font scale to `layout_check.py` as one more argument and adds the top bar check on the `labs` demo; main passes extra screen dumps (one per scroll step) as trailing arguments for the `labs-tools` demo and adds the tool buttons check. **The two use the argument list differently: give the font scale one fixed place and let the extra dumps follow it**, in both files. Both checks must still run.
   - Lines in Python files may be at most 110 characters (`ruff check` enforces it).
3. Keep the two commits as two commits (resolve inside the rebase); add a third only if something needs joining that belongs to neither.

## Files
You own, for conflict resolution only: the files the rebase stops on. Out of scope: any new feature, any wording change, the version number (main says 1.1; leave it), docs pages.

## Done, as checks
1. `git log --oneline main..HEAD` shows the piece's commits on top of main; `git status --short` is clean.
2. The Android line from `builder-rules.md` with `:app:assembleDebug :app:testDebugUnitTest` and no `--tests` filter (the whole app): exit 0; give the number run and failed from the result files. `AppUpdateTest` 15, `JsonTest` 4 and `BiosJobTest` 13 must all be there, unchanged.
3. `~/.cache/handheld-forge/check-venv/bin/ruff check --no-cache .` in the worktree: clean.
4. The layout check on the emulator: start `~/ci/android-sdk/emulator/emulator -avd hf-s25 -port 5600 -no-window -no-audio -no-snapshot-save -gpu swiftshader_indirect`, wait until `adb -s emulator-5600 shell getprop sys.boot_completed` says 1, run `android/ci/layout-check.sh emulator-5600 <the debug apk>`, then `adb -s emulator-5600 emu kill`. It must end with "Layout check: all screens pass" at all three setups.
5. Show that both special checks still bite, each with a temporary edit you then undo (never committed): the top bar check fails when the word Update is forced narrow (`Modifier.width(36.dp)`), and the tool buttons check fails when `layout_check.py` is fed a `labs-tools` dump with no "Choose file" button. Paste the failing lines in the report.
6. On the emulator with the final build: the start screen's top bar shows Labs (after ten taps on the version), Update and the version on one line, and the Labs page shows the "BIOS update drive" card. One screenshot each is enough; say what you saw.

## Stop and report instead of guessing when
A conflict can't be resolved without changing what one side does; a test that passed on either side fails after the rebase and the cause is not the join itself.

## Not provable here (say so in the report)
A real phone; a real update from one installed version to the next.
