# catalog-android

## Ran
- Gradle in the `dev` box, `:app:assembleDebug :app:testDebugUnitTest`, last run on the committed source (it ran just before the commit, no source change in between): exit 0. Only output: the SDK XML version warning.
  CatalogRefreshTest 10, CatalogTest 6, VerifyTest 4, DownloaderTest 8, ScsiTest 11, ImageWriterTest 8, PreflightTest 5, ProgressTest 3, CustomFileTest 3, ImageKindTest 5: 0 failures, 0 errors, 0 skipped.
- **The brief's filter `--tests "*CoreTests"` matches nothing:** CoreTests.kt holds no class of that name. The literal command passed but ran only CatalogRefreshTest, so I then ran its nine classes by name. Fix the line in the brief or at merge.
- The first attempt hung about 10 minutes on a stray command of mine; nothing was built then.

Check 2 (start never waits): `MainActivity.onCreate` calls `ForgeService.catalog` -> `CatalogStore.lists` -> `CatalogRefresh.load()` (saved copy or assets only, no network). The fetch is `CatalogStore.refreshInBackground`, on its own thread.

## Device proof
none

## Not verified
- The real fetch from GitHub on a phone, and anything on screen (no emulator or phone used).
- The release (minified) build.
- `CatalogStore` and the call sites have no unit tests (Android classes); they only compile.
- Tests were written before the logic, but I never ran them against missing code to see them fail.

## For the coordinator
- **Gap in the spec (from reading the code, not tested):** the host rule covers `iso_url` and `checksum_url` only. A fetched `latest_page` may be on any host, and `Downloader.newestBuild` swaps the matched text into the whole address. A crafted `latest_pattern` that captures the host name could therefore move a known system to another server. Suggested rule for both apps: for a built-in id, require `latest_page` on a built-in host too, and a captured build that is not part of the host. Not changed here, so the two apps stay on the same spec.
- Choices where the spec was open (check the desktop app matches):
  - "No enabled entry left" counts the fetched entries that survived, not the built-in fallbacks.
  - A built-in system simply left out of a good fetched list disappears; only dropped entries fall back.
  - Both built-in lists are used to check every id, so a system can't escape the checks by moving between the files.
  - A fetch counts as successful (24 hour timer, `fetchNow` true) when distros.json is saved; a bad labs.json only logs a line and waits for the next fetch.
  - Redirects are not followed.
  - A saved copy from any other app version (by versionCode) is ignored. A rebuilt app with the same versionCode keeps the saved copy.
- **For the update button piece:** call `CatalogStore.fetchNow(context)` off the main thread, then re-read `ForgeService.catalog` and `ForgeService.bootMenu` and redraw. `MainActivity` holds the old list until then, and a tap on a system the new list removed would fail the job.
- "Next start" means a new screen launch with no job running (`savedInstanceState == null`), even if Android kept the app in memory.

## Changed beyond the brief
- `Labs.catalog` and its asset name removed (nothing used them any more); `Labs.mark` added.
- Size: 443 added, 19 removed (about 250 of code, 192 of tests), over the "about 350" target.

## Docs lines
- Privacy page: "Once a day, when you open it, the app reads its list of systems from raw.githubusercontent.com. Nothing is sent except the app's name and version."
- Details page: "The list of systems updates itself. A changed download address or a new system shows up the next time you start the app, without an app update. If a fetched entry looks wrong or less safe than the built-in one, the app keeps the built-in one."

## Commit(s)
e192710543fd741591e64e1145e745cb9625e752 (branch catalog-android, not pushed)
