# Piece 3: the list of systems comes from GitHub, desktop app

Read first: `builder-rules.md` and `catalog-refresh-spec.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/catalog-desktop`, branch `catalog-desktop`, build folder `/tmp/handheld-forge-build/catalog-desktop/`. Running at the same time: an Android helper (Android files only).

## Outcome in the owner's words
"The app must not need updating to get the latest images." The desktop app shows a changed address or a new system by the next day without an update, and "Check for updates" in the version menu also refreshes the list.

## Files
- Read: `handheld_forge/config.py` (the loader and its checks), `handheld_forge/download.py` lines 168-200 (`cache_dir`, `_request`, `fetch_text`), `handheld_forge/settings.py`, `handheld_forge/installer.py` lines 229-265 and 442-468 (`latest_version`, `run_update`), `handheld_forge/gui.py` lines 836-905 (start-up and the version menu), `handheld_forge/cli.py` (where the catalog is loaded), tests `tests/test_config_and_gui.py` (catalog tests) and `tests/test_download.py` (how a test web server is used).
- You own: new `handheld_forge/catalog_refresh.py` (validate, merge, decide when to fetch, save), `newest_build` in `handheld_forge/download.py` (rule 4b of the spec only; test in `tests/test_download.py`), its call sites in `config.py`, `gui.py`, `cli.py` and `installer.py`, new `tests/test_catalog_refresh.py`. Docs wording goes in the report (see `builder-rules.md`).
- Out of scope: Android; `fat32.py` and the BIOS tool; the JSON files themselves; the docs pages (wording goes in the report).

The phone app is done first: rules 4b and 4c in the spec say what it settled, and `core/CatalogRefresh.kt` under `android/app/src/main/java/io/github/ravenor907/handheldforge/` is the reference when the spec leaves something open (read it only for that).

## Done, as checks (write the tests first)
1. `tests/test_catalog_refresh.py` covers every item under "Tests every implementation needs" in `catalog-refresh-spec.md`, with a local test web server and an injected clock; the address is a parameter so tests never touch the network.
2. Start-up never waits for the fetch (it runs on a worker thread and leaves no thread behind when the window closes); a GUI test proves the window builds with the fetch failing.
3. Existing tests that load the built-in list keep passing unchanged, and no test reads a saved copy from the real home folder (point the saved copy at a temporary folder in tests).
4. Commands that must pass: the pytest line from `builder-rules.md` for `tests/test_catalog_refresh.py tests/test_config_and_gui.py tests/test_jobs.py tests/test_download.py`, and the ruff line.
5. Size: about 300 changed lines.

## Not provable here (say so in the report)
The real fetch from GitHub in the installed app (the coordinator checks it after merge).
