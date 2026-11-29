# Piece 2, second fix round: one time budget per list, and the second review's findings

Read first: `builder-rules.md` and `catalog-refresh-spec.md` in `~/Projects/Handheld-Forge/docs/designs/briefs/` (the main checkout holds the newest text: rule 4f, the changed rule 4d and one new test bullet are what you build). Worktree `~/Projects/Handheld-Forge-wt/catalog-android`, branch `catalog-android` (tip 42555bb; add one commit on top), build folder `/tmp/handheld-forge-build/catalog-android/`. Running at the same time: the desktop list builder, on other files.

## Outcome in the owner's words
"The app must not need updating to get the latest images", and a hostile list can cost the app at most 2 seconds per file, once, and never a built-in system.

## Files
- Read: `core/Catalog.kt`, `core/CatalogRefresh.kt`, `core/Downloader.kt` lines 75-100, `core/CatalogRefreshTest.kt`, `core/CoreTests.kt` (`CatalogTest`, `DownloaderTest`), all under `android/app/src/`.
- You own: `core/Catalog.kt` (`timedMatch`, `ImageSource.build`, `Catalog.parse`), `core/CatalogRefresh.kt`, and the tests in `CatalogRefreshTest.kt` and `CoreTests.kt`.
- Out of scope: everything else, including `Downloader.kt` (unless it no longer compiles), the desktop app, the JSON files, any screen.

## The fixes
1. **Built-in lists are never timed (rule 4d).** Today `ImageSource.build` is `by lazy` with the 2 second limit for every list, so a busy phone that takes over 2 seconds once makes `Catalog.parse` throw on a built-in entry, and the time-out is remembered as "no build". Change: `Catalog.parse(text, matchMs: Long? = null)`. With `null` (the built-in lists, every caller of today) each image's build is worked out inside `parse`, in-process, with no thread and no limit, as before commit 42555bb, and stored in the image. With a number the match goes through `timedMatch` with that limit. An image made outside `parse` (`at()`, `copy()`, tests) works its build out on first use with the 2 second limit; a time-out is not remembered (the next read tries again). `build` must stay out of `equals`, `hashCode` and the constructor.
2. **One budget per file (rule 4f).** In `CatalogRefresh.check`, one deadline of 2 seconds (`MATCH_MS`) for the whole file. Each entry is parsed with what is left of it (`Catalog.parse(..., matchMs = left)`). When the budget is used up, before or after an entry, the whole file is thrown away (`check` returns null): `fetchOne` then saves nothing, as for any bad file. In `load()`, a saved copy that `check` refuses is deleted. Out of stack or a pattern that doesn't compile still drops only its entry.
3. **`timedMatch`:** `Thread.start()` moves inside the guarded part (an "unable to create thread" error is a failure, not a crash). Where an `InterruptedException` is caught here and in `CatalogRefresh.download`, set the thread's interrupt flag again (`Thread.currentThread().interrupt()`) before failing.
4. **Tests.**
   - New: a good list with three added entries whose pattern never finishes (`endless` on the `slow` address): `fetch()` is false, nothing is saved, one log line, and it takes under 4 seconds.
   - New: the same text written by hand as a saved copy (`"1000 <clock>\n" + text` in `distros.json` in the test's folder): `load()` gives the built-in list in under 4 seconds and the file is gone.
   - New, in `CatalogTest`: `Catalog.parse(builtIn)` starts no thread (compare `Thread.getAllStackTraces().size` or use a pattern count; your choice, but it must fail on 42555bb), and an image whose first timed read failed gives its build on a later read (use `timedMatch`'s limit parameter or a stand-in; say how).
   - Changed, because rule 4f changes the outcome: in `patternsAndAddressesCannotHangOrBloatTheList` take the `slow` entry out (it now lives in the new test) and make `wordy` a 201-character pattern that does match its own address, so only the length rule can drop it (today it would also be dropped for not matching). Show in the report that `wordy` is kept when `MAX_PATTERN` is raised to 201 by hand, then put 200 back.
   - No other existing test may change.

## Done, as checks (tests first; each new test must fail on 42555bb, say in the report how you saw it)
1. The Android line from `builder-rules.md` with `--tests "*CatalogRefreshTest" --tests "*CatalogTest" --tests "*VerifyTest" --tests "*DownloaderTest"` and `:app:assembleDebug`, with `--rerun-tasks` on the final commit: exit 0.
2. `CatalogRefreshTest` stays under 30 seconds in total.
3. Size: about 120 changed lines.

## Not taken from the review (no work for you; for the report's reader)
A fetched list can raise a built-in system's `min_drive_gb` up to 4096 so that no drive fits. Left as it is: a fetched list can already hide a system by leaving it out (rule 4c).

## Not provable here (say so in the report)
The real fetch from GitHub on a phone; Android's own matcher and network code (the tests run on Java 17).
