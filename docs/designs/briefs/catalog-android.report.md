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


---

# Phone list fix round: report

## Ran
Commit `42555bba413d087c43d18d12eba7162eec2a5757`. Android line from builder-rules.md, tests `*CatalogRefreshTest`, `*CatalogTest`, `*VerifyTest`, `*DownloaderTest`, plus `:app:assembleDebug`.

- **Final run on the commit** (`--rerun-tasks`, 05:59): exit 0. CatalogRefreshTest 17 (6.7 s), CatalogTest 6, DownloaderTest 10, VerifyTest 4: 0 failures, 0 errors, 0 skipped. app-debug.apk built (8,616,039 bytes). Last output line: only the "SDK XML version 4" warning.
- **New tests on the old code** (with temporary stand-ins so they compile: a `timedMatch` with no limit and a 3-argument `newestBuild` that ignores the limit): `37 tests completed, 6 failed`:
  - patternsAndAddressesCannotHangOrBloatTheList: timed out after 15 s
  - aMatchIsGivenUpEvenWhenTheEngineNeverReadsThroughTheWrapper: timed out after 5 s
  - newestBuildGivesUpOnAPatternThatHangsOrRunsOutOfStack: timed out after 15 s
  - drippedHeadersAreCutOffAtTheLimit: assertion failed after 6 s
  - aDriveSizeOutOfRangeOrBelowTheBuiltInOneFallsBack: assertion failed
  - anIdStaysInItsOwnFile: assertion failed (its first version passed on the old code, because the address check dropped the made-up entry; it now moves the real built-in entries)
- **Two new tests that did NOT fail on the old code:** aDrippedBodyIsCutOffAtTheLimit (the brief's slow-server test) and aListCutOffAtTheLimitIsNotTakenAsWhole. The old code already checked the clock after each read, so a dripped body was cut off; the real hole was dripped headers.
- With the brief's approach (a side thread calling `disconnect()`), aDrippedBodyIsCutOffAtTheLimit then FAILED (6 s): on Java 17, `disconnect()` waited for the server. Hence the change below.

## Device proof
none

## Not verified
- The real fetch from GitHub on a phone.
- Anything on Android itself (no device or emulator): the time limit, the stack limit and the connection cut-off ran only on Java 17.
- **A phone cannot stop a running match.** Android's `Matcher` copies the text with `toString()` before matching (checked in AOSP libcore `Matcher.java`), so the clock in the wrapper never runs there. The app stops waiting after 2 s, but the abandoned thread keeps using a processor core until the match ends or the app is closed. The spec line "Phone: the text is wrapped so that reading a character checks the clock" should be corrected.
- **Still open, needs a decision (outside this brief):** the 2 s limit is per entry, with no total limit. The saved copy is the fetched text with the bad entries still in it, so every app start checks them again, 2 s each. `ForgeService` reads the list through `CatalogStore.lists` (line 663); I did not check whether that is on the screen thread. A hostile 256 KB list with hundreds of never-ending patterns could stall the app for many minutes. Suggested fix: a total time budget per list (over budget: throw the file away), or save only the entries that passed.
- The desktop side of these rules.
- `tools/check.sh` (the coordinator runs it at merge).

## Changed beyond the brief
- `timedMatch` also runs each match on its own thread with a bounded wait, because the wrapper alone does nothing on a phone. One extra test covers it.
- The fetch runs the whole request on a side thread and waits at most the limit, then calls `disconnect()` from another thread. The brief's "daemon thread that calls disconnect" was not enough (see Ran).
- `ImageSource.build` is now worked out once per object (`by lazy`), not on every use.
- `newestBuild` has a second 3-argument form for the test's short limit; the existing call and tests are unchanged.
- Tests use `(.*a){20}$`, not the spec's `(a+)+$`: Java 17 finishes the latter in 1 ms, so it proves nothing.
- A built-in id is also dropped when `min_drive_gb` is left out and the default (16) is below the built-in value. Only Batocera (32, Labs) is affected. The desktop app should do the same.
- Size: 202 changed lines (80 app code, 122 tests), over the "about 150".
- **Left behind:** `/tmp/handheld-forge-build/catalog-android/probe/` (one small throwaway `P.java`). The safety check blocked my removal of it, so it is left for a person to delete. The rest of the build folder is deleted.

## Docs lines
none

## Commit(s)
`42555bba413d087c43d18d12eba7162eec2a5757` Phone app: a fetched list can't hang or crash the app: patterns and the whole fetch have a time limit, wild drive sizes are dropped, and each system stays in its own list


---

# Second fix round (d213a72, 06:04 to 06:08)

## Ran
"Gradle line" means: sh $B/run.sh   (the builder-rules Android line: :app:assembleDebug :app:testDebugUnitTest --tests "*CatalogRefreshTest" --tests "*CatalogTest" --tests "*VerifyTest" --tests "*DownloaderTest"), in the dev box, 12 workers, output under /tmp/handheld-forge-build/catalog-android/.

1. Tests written first, code still 42555bb -> exit 1: "41 tests completed, 4 failed":
   - aFileWithSeveralSlowPatternsIsRefusedWithinOneBudget (6.0 s, AssertionError)
   - aSavedCopyThatRunsOutOfTimeIsDeleted (6.0 s, AssertionError)
   - builtInListsAreParsedWithoutStartingAThread (AssertionError)
   - aBuildThatCouldNotBeReadInTimeIsTriedAgain ("the interrupt was swallowed")
2. The retry test with that interrupt assert replaced by a plain Thread.interrupted(), on 42555bb -> exit 1: "expected:<7> but was:<null>" (the failed read was remembered). Test file restored after.
3. With the fix -> exit 0.
4. MAX_PATTERN = 201 by hand -> exit 1: patternsAndAddressesCannotHangOrBloatTheList "expected:<[fine, edge, ...]> but was:<[wordy, fine, edge, ...]>", so only the length rule drops wordy. 200 put back before the commit.
5. Gradle line --rerun-tasks on d213a7220578fd9f30d0f95d9377acbe064f03c3 -> exit 0 (only an SDK XML version warning). CatalogRefreshTest 19 tests, 0 failures, 6.6 s; CatalogTest 8; DownloaderTest 10; VerifyTest 4; all 0 failures. The two budget tests took 2.0 s each. app-debug.apk was built.

How the two CatalogTest tests work:
- No thread: counts the JVM's total started threads (reached by name, the Android compile classpath lacks java.lang.management) over 20 parses of both built-in lists and a read of every build; must grow by less than 20.
- Retry: the test interrupts its own thread, so the first timed wait fails at once (stand-in for running out of time) on a 500,000 character address; the next read must give the build. It also checks the interrupt flag is set again. It relies on the match still running when the wait begins, which the long address makes near certain.

## Device proof
none

## Not verified
- The real fetch from GitHub on a phone.
- Android's own matcher and network code (tests run on Java 17); no emulator run.
- The InterruptedException handling in CatalogRefresh.download and the "no new thread" path in timedMatch have no test of their own.
- If the thread running a check is interrupted, the flag now stays set, so later pattern matches in that check fail at once and those entries are dropped (not the whole file). Nothing in the app was checked for interrupting that thread.
- The 2 seconds count from the start of checking the entries, so on a very busy phone a good fetched list could be refused (and a good saved copy deleted), leaving the built-in list. This is what rule 4f asks.
- Full tools/check.sh (runs at merge).

## Changed beyond the brief
Nothing. (CoreTests.kt and CatalogRefreshTest.kt got only the new tests and the listed change to patternsAndAddressesCannotHangOrBloatTheList, with `slow` moved to a class field and one java.io.File import.) About 117 changed lines.

## Docs lines
none

## Commit(s)
d213a7220578fd9f30d0f95d9377acbe064f03c3 on catalog-android (not pushed)


---

# After the second fix round (coordinator, b0afb39, 06:09 to 06:12)
- Verifier on d213a72, 06:08 to 06:09: PASS (41 tests in the four classes, 0 failed; CatalogRefreshTest 6.6 s; 117 changed lines; only the four allowed files).
- Reading the fix, the coordinator found one gap in rule 4f: a match that ran out of time could come back a fraction of a millisecond before the list's deadline, and when it was the last entry nothing looked at the clock again, so the list was kept and saved with the slow pattern in it. New test `aSlowPatternInTheLastEntryRefusesTheFileToo` failed on d213a72 (20 tests, 1 failed, 06:10). Fix: the time left is counted in whole milliseconds before and after every entry (b0afb39). On b0afb39 with `--rerun-tasks`, 06:10 to 06:11: CatalogRefreshTest 20, CatalogTest 8, DownloaderTest 10, VerifyTest 4, 0 failures, 0 errors; the debug build is made. No second verifier run on b0afb39: the landing job runs every test on that exact commit.
- Layout check on the emulator (`hf-s25`) with b0afb39's build, 06:11 to 06:12: all 24 screen checks pass.
