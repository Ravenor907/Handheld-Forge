# Piece 4: update button, phone app

Read first: `builder-rules.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/update-android`, branch `update-android`, build folder `/tmp/handheld-forge-build/update-android/`. Running at the same time: a desktop helper (Python files only). Piece 2 (`catalog-android`) is already merged: use its "fetch now" entry point, `CatalogStore.fetchNow(context)` (blocking; call it off the main thread). Its report is `docs/designs/briefs/catalog-android.report.md`.

## Outcome in the owner's words
"An update button." On the phone's main screen, in the top bar next to the version number, there is an **Update** button. Tapping it checks GitHub: the list of systems is refreshed, and if a newer app version is out the app says "Version X is ready" with one button that downloads it and hands it to Android's installer. If there's nothing newer it says "You have the newest version" for a few seconds. No check happens until the button is tapped.

## Facts
- Releases: `https://api.github.com/repos/Ravenor907/Handheld-Forge/releases?per_page=10`. Take the newest release that is not a draft or prerelease, whose tag starts with `android-v` and that has an asset ending in `.apk`. The last one is tag `android-v0.10.0` with assets `HandheldForge-0.10.0.apk` and `HandheldForge-0.10.0.apk.sha256`.
- Versions compare as lists of whole numbers (0.10.0 is older than 1.0).
- The download must match the `.sha256` asset before it's offered to the installer; a release without that asset is treated as no update. Android itself refuses an APK signed with another key.

## Files
- Read: `MainActivity.kt` lines 160-225 (state, version taps), 500-530 (the top bar with Labs and the version) and 639-740 (`Choose`), `ui/Components.kt` (button and text styles), `core/Downloader.kt` (reuse its fetch and download code; no second HTTP stack), `core/Verify.kt` (checksum parsing), `core/Json.kt`, `ForgeService.kt` lines 676-684 (`versionName`), `AndroidManifest.xml`, `android/ci/layout-check.sh`, test `core/MiniHttp.kt`.
- You own: new `core/AppUpdate.kt` (pure: pick the release, compare versions, check the hash), new `core/AppUpdateTest.kt`, the top bar and a small state holder in `MainActivity.kt`, the manifest (install permission `REQUEST_INSTALL_PACKAGES` and a `FileProvider` for the downloaded file in the app's cache), and `android/ci/layout-check.sh` with `android/ci/layout_check.py` (check 2). Docs wording goes in the report (see `builder-rules.md`).
- Out of scope: the desktop app; checking for updates on its own at start; the Labs tools.

## Done, as checks (write the tests first)
1. `AppUpdateTest`: picks the right release from a list with a draft, a prerelease, a desktop-only tag and one without an APK; version comparisons (0.10.0 < 1.0, 1.0 = 1.0, 1.0 < 1.01, 1.9 < 1.10); hash mismatch and missing hash file are refused; a network error gives a plain message and no crash. `MiniHttp` stands in for GitHub; the address is a parameter.
2. The top bar fits: with Labs on, the bar shows the app name, Labs, Update and the version on one line at the owner's S25 settings (1440x3120, density 680, font 0.9) and at the other two setups of `android/ci/layout-check.sh`. Start the emulator (`~/ci/android-sdk/emulator/emulator -avd hf-s25 -port 5600 -no-window -no-audio -no-snapshot-save -gpu swiftshader_indirect`), run `android/ci/layout-check.sh emulator-5600 <apk>`, all its checks pass, then stop the emulator. The check must really look at the bar: extend `layout_check.py` so that on the `labs` demo screen the texts "Labs", "Update" and the version (starts with "v") are each on screen, one line tall, share one row (their vertical ranges overlap) and do not overlap sideways; show in the report that this new check fails when the bar is made to wrap. Tapping the version ten times still turns Labs on: a unit test if the tap counting can be reached without the screen, else say "not verified" in the report.
3. The downloaded APK is deleted after the installer is opened or the check is cancelled; nothing is kept.
4. Commands that must pass: the Android line from `builder-rules.md` with `--tests "*AppUpdateTest"`, `:app:assembleDebug`, and the layout check above.
5. Size: about 400 changed lines.

6. Android only lets an app open the installer after the person allows "install unknown apps" for it. Before opening the installer check `packageManager.canRequestPackageInstalls()`; when false, say in one plain sentence what to switch on and open that settings page (`Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` for this package); the downloaded file is kept until the person comes back or cancels.

## Not provable here (say so in the report)
A real update from one installed version to the next (it needs a published 1.0 release; the coordinator tests it with a test web server build after merge).
