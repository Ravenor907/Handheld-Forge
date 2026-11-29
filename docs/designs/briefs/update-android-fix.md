# Piece 4, fix round: five review findings on the phone's Update button

Read first: `builder-rules.md` in this folder and the piece's brief `update-android.md`. Worktree `~/Projects/Handheld-Forge-wt/update-android`, branch `update-android` (it already holds the piece at d515e64; add one commit on top), build folder `/tmp/handheld-forge-build/update-android/`. Running at the same time: the `bios-android` helper, which adds a Labs screen in `MainActivity.kt` and uses the emulator on port 5600. So: keep your changes in `MainActivity.kt` inside the `Updater` object and the one clean-up line in `onCreate`, and **do not start an emulator or run the layout check** (the coordinator runs it after the rebase). Do not touch the version number (the coordinator sets 1.1 on main).

## Outcome in the owner's words
The Update button never crashes the app, never says "newest version" when a newer one is out, and never loses or keeps a downloaded file by accident.

## Files
- Read: `core/AppUpdate.kt`, `core/AppUpdateTest.kt`, `core/Json.kt`, `Storage.kt` lines 30-50 (`cleanOnStart`), `MainActivity.kt` only the `Updater` object and `onCreate`, `core/Downloader.kt` lines 240-300 (`download`).
- You own: `core/AppUpdate.kt`, `core/AppUpdateTest.kt`, `core/Json.kt`, new `core/JsonTest.kt`, `Storage.kt` (only `cleanOnStart`), `MainActivity.kt` (only the `Updater` object and the clean-up call in `onCreate`).

## The five fixes
1. **A deeply nested answer must not crash the app.** `Json.parse` has no depth limit: 4 MB of `[[[[` overflows the stack, and that is an Error no `catch (e: Exception)` sees, so the whole app dies. Give `Json.parse` a depth limit of 64 for lists and objects together; deeper input fails with its usual `IllegalArgumentException` ("JSON: nested too deep at <position>"). This also protects the fetched list of systems (`CatalogRefresh`, `Catalog`, `Ventoy` use the same reader).
2. **Ask GitHub for 100 releases, not 10** (`per_page=100`, GitHub's largest page): this repo publishes desktop releases too, and ten of those in a row would hide the newest phone one.
3. **Pick the newest release that has both files.** Today `pick` takes the newest release with an APK and gives up when its `.sha256` file is missing, so an older release that has both is never offered. A release counts only when it has an `.apk` and that APK's `.sha256`.
4. **A size limit on the download.** The app is a few MB. Refuse a download whose stated size is over 200 MB, and stop one that passes 200 MB while it runs (size unknown or wrong); the file is deleted, the message is "The update is too big to be right, so it was stopped." Make the limit a parameter with that default so the test can use a small one. Do it inside `AppUpdate.download` (its progress callback sees both numbers); leave `Downloader.kt` alone.
5. **The start-up clean-up and a download can't cross.** `Storage.cleanOnStart` runs later on its own thread and wipes the whole cache folder, `update/` included; `MainActivity.onCreate` only asks `Updater.holdsFile()` at the moment it queues the clean-up. A screen rebuilt while the step is Checking or Ready queues a clean-up that can delete a download started right after. Close it: the clean-up always runs (the image store part must no longer be skipped), it never deletes `cache/update` itself, and the `update` folder is emptied through the `Updater` under the same lock that `run` and `drop` use, only when `holdsFile()` is false at that moment. Since `run` sets the step to Downloading under that lock before the file is made, no order of the two can delete a running download or keep a leftover past the next start.

## Not taken (do not change)
The text for the "Allow from this source" step; the installer opening when a drive job ends; a cancelled check still replacing the list of systems.

## Done, as checks (write the tests first; say in the report how you saw each new test fail before its fix)
1. `JsonTest`: 100,000 `[` in a row and 100,000 `{"a":` in a row each fail with `IllegalArgumentException` (not an Error); 64 nested lists parse; 65 fail.
2. `AppUpdateTest`: a nested-bracket answer from `MiniHttp` gives the plain "Couldn't check for updates" message; the address constant asks for 100 per page; newest release without a checksum plus an older one with both: the older one is picked (and `check` offers it only when it is newer than the current version); a download whose stated size is over the limit is refused, one that passes the limit while running is stopped, both leave no file.
3. Fix 5: a unit test if the lock logic can be reached without Android (for example the decision as a small pure function); otherwise write "not verified by a test" in the report and explain the order of events by lines.
4. All 9 tests already in `AppUpdateTest` keep passing unchanged, and so do the tests of the other users of `Json`: run the Android line from `builder-rules.md` with `--tests "*AppUpdateTest" --tests "*JsonTest" --tests "*Catalog*" --tests "*Ventoy*"`, and `:app:assembleDebug`.
5. Size: about 150 changed lines.

## Not provable here (say so in the report)
The race of fix 5 on a real phone; the layout check (the coordinator runs it).
