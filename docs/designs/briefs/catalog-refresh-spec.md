# The list of systems comes from GitHub (both apps follow this)

Owner, 2026-11-28: "the app must not need updating to get the latest images". Today the list (`handheld_forge/distros.json`, `labs.json`) is built into each app, so a changed address or a new system needs an app update.

## Rules
1. **Where from:** `https://raw.githubusercontent.com/Ravenor907/Handheld-Forge/main/handheld_forge/distros.json` and `.../labs.json`. Nothing else is fetched, and nothing is sent except the app's usual User-Agent.
2. **When:** at app start if the last successful fetch is more than 24 hours old, in the background, never holding up the screen; and whenever the person asks for an update check. 10 second timeout, 256 KB cap per file. A failure is silent except for one log line; the app keeps what it has.
3. **What is shown:** at start, the saved fetched list if it's valid, else the built-in list. An automatic fetch takes effect at the next start (the list never jumps under a finger). A fetch the person asked for takes effect at once if no job is running.
4. **Checking a fetched list, entry by entry.** A bad entry is dropped and the rest are kept; a bad file (not JSON, schema not 1, no enabled entry left) is thrown away whole. An entry is dropped when:
   - it fails the checks the built-in loader already makes (https only, known format, pattern rules, required fields);
   - its `public_key` is set and is not exactly `keys/<name>.pub` (name: letters, digits, `-`, `_` only) naming a key file shipped inside the app;
   - the built-in list has the same id and its first image requires a signature, and the fetched entry names another key, or any of its images does not require a signature where the built-in image at the same position does, or it has an image beyond the built-in's count that does not require one;
   - the built-in list has the same id and a fetched image has no `checksum_url` where the built-in image at the same position has one;
   - the built-in list has the same id and any fetched address (`iso_url`, `checksum_url`, `signature_url` or `latest_page`) is on a host that the built-in entry uses nowhere (in any image's `iso_url`, `checksum_url`, `signature_url` or `latest_page`). So a known system can't be pointed at a new server by the fetched list; a publisher moving servers needs an app update.
   A dropped built-in id falls back to its built-in entry, so a system never disappears because of a bad fetch.
4b. **The newest-build lookup never changes the server** (added 2026-11-29 after the phone builder's report: a fetched `latest_pattern` could capture part of the host name, and the build found on the page is swapped into the whole address). In `newest_build` / `newestBuild`, for every system: after the newest build is swapped in, the host of `iso_url` and of `checksum_url` must be the same as before; if not, one log line and the known build is used.
4c. **Choices the phone app made where this spec was open; the desktop app does the same:** "no enabled entry left" counts the fetched entries that passed the checks, not built-in fallbacks; a built-in system left out of a good fetched list is not shown (only dropped entries fall back); every fetched id is checked against both built-in lists (regular and Labs), so a system can't escape the checks by moving between the files; a fetch counts as successful, and starts the 24 hours, when `distros.json` is saved (a bad `labs.json` only logs a line); redirects are not followed; the saved copy's first line is the app version and the fetch time, and a copy from any other app version is ignored.
5. **Labs** entries never replace a regular system's id (as today).
6. **Saved copy:** the validated text is saved in the app's own data folder, written to a temporary file and renamed. A newer app version's built-in list wins over a saved copy made by an older app version (store the app version with the copy).
7. **Privacy page** (`docs/privacy.md`, written by the coordinator at the end) says this in plain words: once a day the app reads its list of systems from raw.githubusercontent.com.

## Tests every implementation needs
- A good fetched list replaces the built-in one; a new system id appears; a changed address is used.
- Not JSON, wrong schema, over 256 KB, timeout, HTTP error: built-in list stays, nothing saved.
- One bad entry (http address, unknown format): only that entry is dropped; if it was a built-in id, the built-in entry is used.
- Signature downgrade for Bazzite (first image no longer requires a signature, or another key): the built-in Bazzite entry is used.
- For a built-in id: an added image that needs no signature (Bazzite), a dropped `checksum_url` (CachyOS), an address on a host the built-in entry doesn't use (SteamOS), `public_key` set to `keys/../distros.json`: each time the built-in entry is used. A new id on any https host is accepted.
- For a built-in id, a `latest_page` or `signature_url` on a host the built-in entry doesn't use (CachyOS, Bazzite): the built-in entry is used.
- Newest-build lookup: a pattern whose group captures the host name, with a page naming another host, keeps the known build and its addresses; an ordinary newer build is still swapped in.
- No second fetch inside 24 hours; a fetch after 24 hours; an asked-for check always fetches.
- A saved copy from an older app version is ignored.
