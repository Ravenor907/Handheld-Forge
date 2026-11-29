# Piece 2b: the rules added after the desktop review, phone app (small)

Read first: `builder-rules.md` and, in `catalog-refresh-spec.md`, the end of rule 4b (what a build may hold), rule 4g and the first of the two newest test bullets. Worktree `~/Projects/Handheld-Forge-wt/catalog-android-rules`, branch `catalog-android-rules`, build folder `/tmp/handheld-forge-build/catalog-android-rules/`. Running at the same time: other helpers, on other files (not `core/CatalogRefresh.kt`, `core/Downloader.kt` or their tests).

## Outcome in the owner's words
A list fetched from GitHub can't drop a known system's warning, change how it is written, or name a file that doesn't belong.

## Files
- Read: `core/CatalogRefresh.kt` (`entry`), `core/Catalog.kt` (the fields), `core/Downloader.kt` lines 75-100 (`newestBuild`), `core/CatalogRefreshTest.kt`, `DownloaderTest` in `core/CoreTests.kt` (all under `android/app/src/`).
- You own: `CatalogRefresh.entry`, `Downloader.newestBuild`, additions to those two test classes.
- Out of scope: everything else. The phone shows names and warnings as plain text already (Compose `Text`); do not change screens.

## The fixes
1. Rule 4g in `CatalogRefresh.entry`: for a built-in id, `format` or `write` different from the built-in entry's, or a `warning` dropped or emptied where the built-in entry has one: the entry is dropped (built-in one used). For every entry: the file-name rule (1 to 200 characters from letters, digits, `.`, `-`, `_`, `+`; no leading dot).
2. Rule 4b in `newestBuild`: a build with any character outside letters, digits, `.`, `-`, `_`, or over 200 characters: one log line, the known build.

## Done, as checks (tests first; each must fail before its fix, say how you saw it)
1. `CatalogRefreshTest`: CachyOS with its warning dropped, with `write` changed, Batocera (Labs) with `format` changed: built-in entry used. A new id with an `iso_url` ending in `/..` and one ending in `/.hidden`: dropped; the same id with an ordinary name: kept. The built-in lists themselves pass the file-name rule (a test over both files).
2. `DownloaderTest`: a page naming a build with a `/` in it keeps the known build and its addresses.
3. Commands that must pass: the Android line from `builder-rules.md` with `--tests "*CatalogRefreshTest" --tests "*CatalogTest" --tests "*VerifyTest" --tests "*DownloaderTest"`, and `:app:assembleDebug`.
4. Size: about 80 changed lines.

## Not provable here (say so in the report)
Nothing device-specific; the full check runs at merge.
