# Piece 2: the list of systems comes from GitHub, phone app

Read first: `builder-rules.md` and `catalog-refresh-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/catalog-android`, branch `catalog-android`, build folder `/tmp/handheld-forge-build/catalog-android/`. Running at the same time: the `bios-desktop` helper (Python files only).

## Outcome in the owner's words
"The app must not need updating to get the latest images." When a system's address changes or a new system is added to the list on GitHub, the phone app shows it by the next day without a new app version.

## Files
- Read: `android/app/src/main/java/io/github/ravenor907/handheldforge/core/Catalog.kt`, `core/Json.kt`, `Labs.kt`, `ForgeService.kt` lines 655-684 (`catalog`, `bootMenu`, `catalogText`), `core/Downloader.kt` (only its small text-fetch helper and User-Agent; find them with grep), `MainActivity.kt` lines 185-225 (start-up) and where `ForgeService.catalog` is called (grep), `android/app/build.gradle.kts` lines 1-40 (how the list and keys become assets), tests `core/CoreTests.kt` lines 60-110 and `core/MiniHttp.kt` (the test web server).
- You own: `Downloader.newestBuild` in `core/Downloader.kt` (rule 4b of the spec only), new `core/CatalogRefresh.kt` (pure logic: validate, merge, decide when to fetch; no Android classes, so unit tests run on the PC), a small Android wrapper for the saved copy and the background fetch, the call sites listed above, new `core/CatalogRefreshTest.kt`. The privacy wording goes in the report (see `builder-rules.md`).
- Out of scope: an update button or any new screen element (the next piece adds it and will call your "fetch now" function, so give it exactly this entry point: object `CatalogStore` with `fun fetchNow(context: Context): Boolean`, blocking, to be called off the main thread, true when a valid list was fetched and saved); the desktop app; the JSON files themselves.

## Done, as checks (write the tests first)
1. `CatalogRefreshTest` covers every item under "Tests every implementation needs" in `catalog-refresh-spec.md`, with `MiniHttp` standing in for GitHub and an injected clock. The address is a parameter so tests never touch the network.
2. The app start path never waits for the fetch: the list shown comes from disk or assets, and the fetch runs off the main thread. State in the report which function proves it.
3. Commands that must pass: the Android line from `builder-rules.md` with `--tests "*CatalogRefreshTest" --tests "*CatalogTest" --tests "*VerifyTest" --tests "*DownloaderTest"` (`*CoreTests` matched no class: `CoreTests.kt` is a file holding these classes), and `:app:assembleDebug`.
4. Size: about 350 changed lines.

## Not provable here (say so in the report)
The real fetch from GitHub on a phone (the coordinator checks it on the emulator after merge).
