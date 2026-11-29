# catalog-desktop

## Ran
All on commit 3dc87e8f5c88b9ecdb7b77655fb2a04bf189b077, 06:10 on 29 Nov:
- pytest line from builder-rules.md for tests/test_catalog_refresh.py tests/test_config_and_gui.py tests/test_jobs.py tests/test_download.py: "72 passed, 7 subtests passed in 17.01s", exit 0.
- ruff check --no-cache .: "All checks passed!", exit 0.

Before the commit, same source:
- tests/test_store.py test_installer.py test_break.py test_perf_paths.py: "159 passed", exit 0.
- The shipped distros.json and labs.json run through the new rules: all 5 entries accepted, none dropped.
- Guards broken one at a time (host, signature, checksum, deadline, close cancel, size cap, match budget, build host): each made the tests fail, or, for the deadline, hang until stopped. After that only a line wrap and a time bound on the test's drip server changed.
- The two late tests (unshowable text, two fetches at once) were seen failing before their fix.

The main test file was written first, but its first run stopped on a syntax error in the file itself, so most tests were never seen failing against missing code. I also fixed two mistakes of my own in it (a helper that counted Labs cards, a long line).

A traceback in the pytest output (ConnectionResetError in tests/test_download.py's own test server) comes from an existing cancel test; the run passes.

## Device proof
none

## Not verified
- The real fetch from GitHub in the installed app (no network was used).
- How the window looks (offscreen tests only, no screenshots). Systems now sit three to a row, so today's three look as before in code; a fourth starts a second row.
- Behind a web proxy. A stalled DNS lookup is not covered by the 10 second limit (it runs on a background thread, so the window never waits).
- Rule 2's automatic fetch runs only when the window opens. Command line users get the saved list, and refresh it only with "handheld-forge update".
- Not guarded, outside the spec (worth a look, also on the phone): an address ending in "/.." gives the file name "..", and a new system's name or warning could be read as rich text by some window labels.

## Changed beyond the brief
- Size: app code 534 lines added, 96 removed (about 300 of the added are the new module; part of config.py is only re-indented), plus about 440 lines of new tests. Well over "about 300".
- config.py: the pattern matcher with its helper process, host_of, the one-entry loader split out (parse_entry), get_distro takes a labs list.
- A 10 second total for one list's new patterns (otherwise a 256 KB list of slow patterns could take many minutes).
- A newest "build" over 200 characters is ignored (swapped into addresses it could use huge amounts of memory).
- Fetched addresses must be plainly written (no user name, backslash, space or non-ASCII); text that can't be drawn drops the entry.
- Saved copy: dropped entries are saved as just their id, so a hostile entry costs nothing at the next start.
- Format "raw-xz" is accepted, since the desktop app writes it (the phone app does not accept it).
- An asked check that finishes while a confirm screen is open goes back to the start first, so the picked system can't change under the erase button.
- "Check for updates" reads the list twice (the window, and the update process it starts). The second one keeps the menu entry and command line paths working.

## Docs lines
- Privacy page: "Once a day, when you open it, the app reads its list of systems from raw.githubusercontent.com. Nothing is sent except the app's name and version." (Desktop also: "Check for updates reads it again.")
- Details page: "The list of systems updates itself. A changed download address or a new system shows up the next time you start the app, without an app update. Check for updates reads it right away. If a fetched entry looks wrong or less safe than the built-in one, the app keeps the built-in one."

## Commit(s)
3dc87e8f5c88b9ecdb7b77655fb2a04bf189b077 (branch catalog-desktop, not pushed)


## Fix round after the review (builder 06:18 to 06:27, commit 283268c)

# catalog-desktop fix round: all six fixes in, commit 283268c

## Ran
P = `~/.cache/handheld-forge/check-venv/bin/python -m pytest -q -p no:cacheprovider --basetemp=/tmp/handheld-forge-build/catalog-desktop/pytest` with `QT_QPA_PLATFORM=offscreen PYTHONPATH=. PYTHONDONTWRITEBYTECODE=1`
- New tests on the unchanged code of 3dc87e8, `P tests/test_catalog_refresh.py tests/test_download.py`: `16 failed, 39 passed`.
- On 283268c, `P tests/test_catalog_refresh.py tests/test_config_and_gui.py tests/test_jobs.py tests/test_download.py`: `89 passed, 7 subtests passed in 34.91s` (exit 0).
- On 283268c, `~/.cache/handheld-forge/check-venv/bin/ruff check --no-cache .`: `All checks passed!` (exit 0).
- On 283268c, `P tests/test_catalog_refresh.py`: `40 passed in 20.89s` (limit 40 s).
- No matching helper process left running afterwards (`pgrep`).

## Device proof
none

## How "fails on 3dc87e8" was seen
The tests were written first and run against the untouched code (the 16 failures above). Several fail there only because the one function that starts helpers (`start_helper`) did not exist yet. Three new tests PASS on 3dc87e8, so they guard behaviour rather than prove a fix:
- `test_a_pattern_that_does_not_compile_drops_its_entry_alone`
- `test_the_built_in_lists_pass_their_own_rules` (the new rules refuse no built-in system)
- `test_the_limit_covers_the_handshake`: here Python already applies the socket limit to the whole TLS handshake, so a silent or dripping server timed out on the old code too. The old fault shows in `test_cancel_ends_a_handshake_at_once`, which does fail on 3dc87e8.

## Existing tests changed (rule 4f)
- `test_patterns_that_never_finish`: its first part now expects the whole file refused and nothing saved (was: only the bad entry dropped, and the saved text checked). The lookup part is unchanged.
- `test_many_slow_entries_share_one_budget` (patched the removed 10 s total): replaced by `test_never_finishing_patterns_share_one_budget`.

## Not verified
- The real fetch from GitHub in the installed app; real TLS and web proxy behaviour.
- The handshake tests use a local server that never completes TLS; no successful https fetch was run.
- Looking up the server's name (DNS) cannot be cut off by the 10 s limit or by `cancel()`; closing the window still waits 3 s at most.
- Closing the window during a lookup inside a running job was not tested (the window waits for the job to stop first; the helper ends by its own alarm either way).
- The spec's test line "saved copy: deleted" for never-finishing patterns cannot happen under rule 6b (reading a copy runs no fetched pattern), so it has no test. A damaged copy is deleted and tested. The spec line may want updating.
- File names ending `.part` or `.verified` are not refused (rule 4g does not name them); worth a look, as the image store uses those endings itself.
- The full `tools/check.sh` (coordinator, at merge). No on-screen check beyond offscreen tests.

## Changed beyond the brief
- Size: about 530 changed lines (code about 260, tests about 270), over the "about 350". All six fixes are in.
- Every label made by `label()` is now plain text, not only the ones named; the two rich-text places set themselves back as before. Three now-redundant lines removed.
- The newest-build lookup also keeps the known build when the swapped file name would break the 4g name rule (for example `images.txt`).
- `own_build` and its cache removed; each image now carries what a fetched pattern found (`ImageSource.found`).
- A damaged saved copy writes one log line. Saved copies in the 3dc87e8 layout count as damaged (never released).
- Slip: one of my shell commands hung waiting for input and was stopped; it had made an empty file `/tmp/handheld-forge-build/catalog-desktop-edit.py` (outside my scratch folder), which I removed. My scratch folder is deleted.

## Docs lines
- docs/details.md, if the list of systems is described there: "A list read from GitHub can't change how a built-in system's drive is written or remove its erase warning." No change to the privacy wording.

## Commit(s)
283268c9d6dd6014c486c606b99eca70298b0a9c (on branch catalog-desktop, on top of 3dc87e8; not pushed)

## After the fix round's checks (coordinator, 06:28 to 06:32)
- Verifier on 283268c: PASS. 89 tests in the four files, ruff clean, `tests/test_catalog_refresh.py` alone 40 tests in 20.4 s, no helper process left, and the new tests fail 16 on the old code. One brief check sits in another file than named: the slow built-in pattern lookup test is in `tests/test_catalog_refresh.py`.
- The "Traceback" line seen in the passing run comes from the local test server in `tests/test_download.py` when the app hangs up on it; it is the test's own server, not the app.
- Review of the fix (it went beyond its brief): no high or medium finding; the beyond-brief changes are sound (no label lost its rich text, nothing reads the removed build cache, the saved copy can't crash the start and is written through a rename).
- Fixed by the coordinator with failing tests first (e1799a7; 90 tests pass, ruff clean, 06:31):
  1. A match that failed (a helper that died, a pattern that doesn't compile) did not use up the file's 2 second budget (rule 4f). Test `test_matches_that_fail_use_up_the_budget_too`.
  2. Found reading the fix: a fetched file name ending in `.verified`, `.part`, `.part.expected` or `.tmp` was accepted, so a download could be saved as the mark that says another image is checked. Now refused (rule 4g, written for both apps). Test: five more names in `test_file_names`.
- Not taken, on purpose: a gap a few microseconds wide where cancel misses a socket that is just about to connect (the connect's own 10 seconds still apply; closing the window still waits 3 seconds at most); looking up the server's name can't be cut off; a hostile entry that would be dropped anyway can still use up the budget (any entry can, by rule 4f); a damaged saved copy deleted at the very moment a new one lands costs one more fetch.
