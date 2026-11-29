# Piece 2, fix round: the review's four findings on the phone's list of systems

Read first: `builder-rules.md` and `catalog-refresh-spec.md` in this folder (rules 2, 4d and 4e and the last four bullets under "Tests every implementation needs" are new; they are what you build). Worktree `~/Projects/Handheld-Forge-wt/catalog-android`, branch `catalog-android` (it already holds the piece; add one commit on top), build folder `/tmp/handheld-forge-build/catalog-android/`. Running at the same time: nothing on your files.

## Outcome in the owner's words
"The app must not need updating to get the latest images", and a list fetched from GitHub can never make the app hang, crash, skip a safety check or show a Labs system as a regular one, even if the list is hostile.

## Files
- Read: `core/CatalogRefresh.kt`, `core/Catalog.kt`, `core/Downloader.kt` lines 75-95 (`newestBuild`), tests `core/CatalogRefreshTest.kt`, `core/CoreTests.kt` lines 185-275 (`DownloaderTest`), `core/MiniHttp.kt` (all under `android/app/src/`).
- You own: `core/CatalogRefresh.kt`; in `core/Catalog.kt` only `ImageSource.build` and a small shared helper for a time-limited match (put it in `Catalog.kt`); in `core/Downloader.kt` only `newestBuild`; additions to `CatalogRefreshTest.kt` and to `DownloaderTest` in `CoreTests.kt`.
- Out of scope: everything else, including the desktop app, the JSON files, any screen.

## The four fixes
1. **Patterns (rule 4d).** One helper, used by `ImageSource.build` and by `newestBuild`: match a pattern against a text under a 2 second limit (a `CharSequence` wrapper whose `get` checks the clock, cheaply, for example every 1,024th call, and throws); a time-out, a `StackOverflowError` or a bad pattern counts as no match. `newestBuild` must not let a `StackOverflowError` escape (it catches `Exception` only today): one log line, the known build. In `CatalogRefresh.entry`, drop an entry with a `latest_pattern` over 200 characters or any address over 2,000. The limit is a parameter with the 2 second default so tests can use a short one.
2. **`min_drive_gb` (rule 4d).** `Catalog.parse` turns it into an `Int`, which wraps. In `CatalogRefresh.entry`, look at the raw value: when present it must be a whole number from 1 to 4096, and for a built-in id not below the built-in value; otherwise the entry is dropped.
3. **The 10 seconds (rule 2).** `download()` checks its deadline only after a read returns, so a dripping server stretches it. Close the connection at the deadline (a small daemon thread that sleeps and calls `disconnect()`, stopped in `finally`, is enough); the fetch then fails like any other error, nothing saved.
4. **Ids stay in their file (rule 4e).** In `check`, drop an entry whose id is a built-in id of the other file.

## Done, as checks (write the tests first; each new test must fail before its fix, and say in the report how you saw that)
1. New tests in `CatalogRefreshTest` for the four new bullets in the spec's test list, and in `DownloaderTest` for the lookup: a never-finishing pattern on the page and one that runs out of stack both give the known build quickly. Tests that wait on a limit use a short one (a few hundred milliseconds), and the whole test class stays under 30 seconds.
2. The slow-server test uses a raw `ServerSocket` that sends headers, then one byte every 200 ms; with a 500 ms limit the fetch returns false in under 2 seconds.
3. All tests already in `CatalogRefreshTest`, `CatalogTest`, `VerifyTest` and `DownloaderTest` keep passing unchanged.
4. Commands that must pass: the Android line from `builder-rules.md` with `--tests "*CatalogRefreshTest" --tests "*CatalogTest" --tests "*VerifyTest" --tests "*DownloaderTest"`, and `:app:assembleDebug`.
5. Size: about 150 changed lines.

## Not provable here (say so in the report)
The real fetch from GitHub on a phone.
