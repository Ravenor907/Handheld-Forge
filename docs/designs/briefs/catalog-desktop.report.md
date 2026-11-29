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
