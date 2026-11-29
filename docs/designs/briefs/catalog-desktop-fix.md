# Piece 3, fix round: the review's findings on the desktop's list of systems, and the rules added since its brief

Read first, in the MAIN checkout (`~/Projects/Handheld-Forge/docs/designs/briefs/`, the newest text; your worktree's copies are older, do not edit either): `builder-rules.md`, `catalog-refresh-spec.md` (new or changed since your piece was built: the end of 4b, 4d, 4f, 4g, 6b and the two new test bullets), and "After the review" below. Worktree `~/Projects/Handheld-Forge-wt/catalog-desktop`, branch `catalog-desktop` (tip 3dc87e8; add one commit on top), build folder `/tmp/handheld-forge-build/catalog-desktop/`. Running at the same time: an Android helper (Android files only).

## Outcome in the owner's words
"The app must not need updating to get the latest images", and a hostile list or server can never freeze the window, leave a process running after the app is closed, hide or fake the erase warning, or write a file where it doesn't belong.

## Files
- Read: `handheld_forge/catalog_refresh.py`, the matcher and `parse_entry` in `handheld_forge/config.py`, `newest_build` in `handheld_forge/download.py`, in `handheld_forge/gui.py` only `refresh_catalog`, `closeEvent`, and the labels named in fix 6, `tests/test_catalog_refresh.py`.
- You own: those places and `tests/test_catalog_refresh.py`, `tests/test_download.py` (lookup tests only).
- Out of scope: Android, the JSON files, the BIOS tool, docs pages, any other part of `gui.py`.

## The fixes
1. **One 2 second budget per file (rule 4f), in place of the 10 second total.** While a fetched file is checked, each helper process gets what is left of the file's 2 seconds; when a match runs out of time the whole file is thrown away and nothing is saved. Out of stack or a bad pattern still drops only its entry.
2. **Nothing slow on the window thread (rule 6b).** Reading the saved copy (at start and in the `done` callback after an asked check) starts no process and runs no pattern that isn't built-in: the copy records what each fetched pattern found, and carries a SHA-256 of itself; a copy that doesn't match its digest is deleted and the built-in list used. Helper processes run only on the fetch thread.
3. **A helper never outlives the app (review 1).** The helper ends by itself a moment after its limit whatever happens to the app (for example `signal.alarm` set first thing in the helper; SIGALRM's default action ends the process even inside a match). The check looks at the stop flag between entries; `cancel()` also kills a helper that is running; at window close all tasks are joined against one shared 3 second deadline, not 3 seconds each.
4. **The 10 seconds and `cancel()` cover connecting and the TLS handshake (review 2).** Today the socket is only known after `connect()` returns, so a server that drips its handshake holds the thread. Make the socket known before it connects, or put the whole connect under the deadline.
5. **The newest-build lookup always runs in the helper (rule 4d)**, whatever the pattern, and a build with any character outside letters, digits, `.`, `-`, `_`, or over 200 characters, is ignored (rule 4b).
6. **Plain text and rule 4g.** The labels and the tooltip that show a system's name or warning (`confirm_warning`, `empty_hint`, the card tooltip; grep for other uses of `.warning` and `.name` in a label) are plain text (`Qt.PlainText`; for the tooltip, escape). Rule 4g's checks: `format`, `write` and a dropped `warning` for a built-in id; the file-name rule for every entry.

## Done, as checks (write the tests first; each new test must fail on 3dc87e8, say in the report how you saw it)
1. Tests in `tests/test_catalog_refresh.py` for the two new bullets in the spec's test list and for the bullet on rule 4f (three never-finishing patterns: the file is refused in about one budget, nothing saved); in `tests/test_download.py` for the lookup (a build with `/` keeps the known build; a built-in pattern on a page it is slow on comes back within the limit). The process tests: count started helper processes by wrapping the one function that starts them; for "gone after its parent is killed", start the helper directly on a never-finishing match, kill nothing, and see it has ended by itself within its limit plus 3 seconds.
2. A handshake test: a local server that accepts the connection and then sends nothing; with a 1 second limit the fetch fails in under 3 seconds and `cancel()` during it returns at once. If the app's code only speaks https there, test at the level your code allows and say so.
3. A GUI test (offscreen): a fetched warning of `<b>x</b>` shows those characters as written on the confirm screen.
4. All 25 tests already in `tests/test_catalog_refresh.py` keep passing, changed only where rule 4f or 6b changes the outcome (list each such change in the report). The whole file stays under 40 seconds.
5. Commands that must pass on the final commit: the pytest line from `builder-rules.md` for `tests/test_catalog_refresh.py tests/test_config_and_gui.py tests/test_jobs.py tests/test_download.py`, and the ruff line.
6. Size: about 350 changed lines. If it is going well over, stop after fixes 1 to 4 and say what is left.

## After the review (06:13 to 06:17, for the report's reader)
Checked and found right: the host comparison, rules 4, 4b and 4e, the saved copy being re-checked, `raw-xz`, the helper's interpreter. Sound beyond-brief changes that stay: builds over 200 characters ignored, plainly written addresses, dropped entries saved as just their id, leaving the confirm screen on an asked refresh, the second read in "Check for updates".

## Not provable here (say so in the report)
The real fetch from GitHub in the installed app; real TLS and web proxy behaviour.
