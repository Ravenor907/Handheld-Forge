# update-android: reports

## Report (builder 06:18 to 06:39, commit d515e64)

# Piece 4: update button, phone app

## Ran
On commit d515e647f898ec408873de0cc0469346f8837cfc (06:37 to 06:38):
- Android line from builder-rules.md, `--tests "*AppUpdateTest"` plus `:app:assembleDebug`: exit 0. AppUpdateTest 9 tests, 0 failures, 0 errors, 0 skipped. Last output: only the "SDK XML version 4" warning.
- `android/ci/layout-check.sh emulator-5600 final.apk`: exit 0, all 24 screens "ok", last line "Layout check: all screens pass".

Tests first: AppUpdateTest was written and run before AppUpdate.kt existed (build failed), then passed.

The new top bar check fails when the bar wraps (temporary edit, `Modifier.width(36.dp)` on the word Update, then reverted):
    FAIL labs: top bar: Update wraps onto more than one line (86 px tall)    [1080x2340, 450, 1.0]
    FAIL labs: top bar: Update wraps onto more than one line (116 px tall)   [1440x3120, 680, 0.9]
    FAIL labs: top bar: Update wraps onto more than one line (172 px tall)   [1440x3120, 680, 1.3]
    Layout check: FAILED
It also caught a real wrap while building: at 1440x3120, 680, font 1.3 the version wrapped (172 px). Fixed by removing the 10 dp spacers in the bar.

Two things learned about the check:
- Android reports a tappable node as at least 48 dp tall, so each bar word is now a Text inside its own tap box and the check measures the word.
- The height limit is 22 dp times the font scale (a flat 30 dp let two lines through at font 0.9). layout-check.sh now passes the font scale to layout_check.py.

## Device proof
Emulator hf-s25 only (no real device), 06:33 to 06:36. These runs used the code just before the commit; the one later change is that the start-up clean-up also leaves the cache alone while a download is running.
- Ten taps on the version turned Labs on (adb taps, 1080x2340). No unit test: the tap counting still needs the screen.
- Build 1.0, Update, real GitHub: "You have the newest version", gone a few seconds later.
- Throwaway build calling itself 0.9 (versionCode 1, not committed): "Version 1.0 is ready" with "Download and install"; downloaded; Android's "Install unknown apps" page opened; back without allowing showed the sentence with Cancel and Open settings, file kept; allowed, back: Android's installer opened.
- Installer Cancel: file deleted. Second run, installer Update: "App installed", versionName 1.0; no file left in cache/update.
- Cancel at the permission step: file deleted.
- Airplane mode: "Couldn't check for updates. Check your connection and try again." No app crash in the crash log.

## Not verified
- Anything on the S25 or another real phone (Samsung's installer and settings page may differ).
- An update from a build that has the Update button to a later one that also has it.
- The release (minified) build.
- Cancel during the check or during the download, on screen (the download cancel is covered by a unit test).
- The screen rebuilt (font or density change) during a check or download.
- Smoothness of the panel sliding in and out (no frame measurement).
- Tap counting by unit test.
- tools/check.sh (runs at merge).

## For the coordinator (needs a look before shipping)
1. **`android-v1.0` is already published** (2026-11-29 13:17 UTC), and this branch is still versionName 1.0, versionCode 1000. The published 1.0 has no Update button (after installing it on the emulator the bar showed only name and version). A build from this branch needs a higher version, or the 1.0 release has to be redone; otherwise people on 1.0 and this build can't be told apart.
2. **The list on GitHub main is older than this branch:** its labs.json has no SystemRescue (this branch's does). On the emulator, SystemRescue was on screen before tapping Update and gone after, because the fetched list replaces the built-in one. Pushing the new lists to main fixes it.
3. A newer app is only found if it is among the 10 newest releases (the brief's address), so many desktop releases in a row would hide it.

## Changed beyond the brief
- New `android/app/src/main/res/xml/update_paths.xml` (the FileProvider needs it; not in the owned list).
- `android/ci/layout-check.sh` passes the font scale on.
- The start-up cache clean-up (`Storage.cleanOnStart`, called from MainActivity) is skipped while an update file is in the cache; Storage.kt itself is unchanged.
- If the newly fetched list no longer has the picked system, the first system is picked.
- Choices where the brief was open: the Update button is hidden while a job runs (installing would close the app); "Version X is ready" has only the one button, so it stays until the app is closed; "newest release" means the highest version number among the usable ones.
- The panel's buttons: Cancel (while checking, downloading, waiting for permission), Open settings, Close (on an error).
- Size: 503 added, 17 removed (139 of it tests), over the "about 400".

## Docs lines
- Details page: "Tap Update (top of the screen) to refresh the list of systems and look for a newer app. If there is one, Download and install gets it from this project's GitHub releases, checks it and hands it to Android's installer. The first time, Android asks you to switch on \"Allow from this source\" for Handheld Forge."
- Privacy page: "When you tap Update, the app asks api.github.com for the list of releases and, if you choose to install, downloads the new version from GitHub. Nothing is sent except the app's name and version. It never looks for app updates on its own."

## Commit(s)
d515e647f898ec408873de0cc0469346f8837cfc (branch update-android, not pushed)

## Fix round (builder 06:47 to 06:49, commit e043657, from update-android-fix.md)

Before it: verifier PASS on d515e64 (06:43 to 06:46: AppUpdateTest 9 run 0 fail, whole app 33 suites 0 fail) and the reviewer's five findings (06:43 to 06:44), all in the fix brief.

# Piece 4 fix round: the phone's Update button

## Ran
New tests against the old code (only stubs added for `limit` and `cacheLeftovers` so they compile):
```
19 tests completed, 9 failed
JsonTest endlessListsAreRefused :: StackOverflowError
JsonTest endlessObjectsAreRefused :: StackOverflowError
JsonTest sixtyFiveDeepIsRefused :: accepted
AppUpdateTest aDeeplyNestedAnswerGivesAPlainMessage :: StackOverflowError
AppUpdateTest asksForGitHubsLargestPage :: AssertionError
AppUpdateTest aNewerReleaseWithoutAHashFileDoesNotHideAnOlderOne :: NullPointerException (nothing offered)
AppUpdateTest aStatedSizeOverTheLimitIsRefused :: accepted
AppUpdateTest aDownloadThatPassesTheLimitIsStopped :: said "The download was damaged" (all 64 MB were taken)
AppUpdateTest theStartUpCleanUpLeavesTheUpdateFolderAlone :: expected [list.json, ventoy] but was [list.json, update, ventoy]
```
(`sixtyFourDeepParses` passed before and after, as it should.)

After the fixes, `:app:assembleDebug :app:testDebugUnitTest` with `*AppUpdateTest`, `*JsonTest`, `*Catalog*`, `*Ventoy*`: exit 0, only an SDK XML version warning.
Tests/failures: AppUpdate 15/0 (the 9 old ones unchanged), Json 4/0, Catalog 8/0, CatalogRefresh 20/0, Ventoy 4/0, VentoyConfig 4/0, VentoyImport 8/0, BreakVolume 1/0, ExFat 1/0, ImageStore 1/0.

## Fix 5: order of events (line numbers in MainActivity.kt)
- `cleanFolder` (189) holds the Updater's lock while it checks `holdsFile()` and deletes `cache/update`. It runs right in `onCreate` (389), not later on a thread.
- `run` sets the step (197) under the same lock; for a download that is Downloading. The folder and file are made afterwards (233, 234).
- Clean-up first: it removes only old files, and the download then makes the folder again. Download first: the step is already Downloading, so nothing is deleted.
- `Storage.cleanOnStart` (390) now always runs and skips `update` (`AppUpdate.cacheLeftovers`, tested). It still does nothing while a drive job runs, as before; a leftover update is removed by `cleanFolder` even then.
- The lock itself is **not verified by a test** (the Updater is private and needs Android).

## Device proof
none

## Not verified
- The race of fix 5 on a real phone, and the lock logic by a test.
- The layout check and any emulator run (the coordinator runs it after the rebase).
- The size limit against the real 200 MB (tested with small limits). A size is only reported every few MB, so a too big download is stopped a few MB after it starts or passes the limit, not at the first byte.
- GitHub's real answer with 100 releases (it must stay under the existing 4 MB read limit; if it grows past that, the check says it couldn't check).
- The full `tools/check.sh` (run at merge).

## Changed beyond the brief
- `Updater.holdsFile` is now private (nothing outside uses it).
- The folder name is one constant, `AppUpdate.FOLDER`.
- Size: 156 added, 25 removed.

## Docs lines
None needed. If the docs mention the check: "The Update button offers the newest phone release that has both the app and its checksum."

## Commit(s)
e04365745aab74d721db46f3799da8b61f7e1280 (on update-android, on top of d515e64; not pushed)
