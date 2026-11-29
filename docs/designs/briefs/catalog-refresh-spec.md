# The list of systems comes from GitHub (both apps follow this)

Owner, 2026-11-28: "the app must not need updating to get the latest images". Today the list (`handheld_forge/distros.json`, `labs.json`) is built into each app, so a changed address or a new system needs an app update.

## Rules
1. **Where from:** `https://raw.githubusercontent.com/Ravenor907/Handheld-Forge/main/handheld_forge/distros.json` and `.../labs.json`. Nothing else is fetched, and nothing is sent except the app's usual User-Agent.
2. **When:** at app start if the last successful fetch is more than 24 hours old, in the background, never holding up the screen; and whenever the person asks for an update check. 10 second timeout, 256 KB cap per file. A failure is silent except for one log line; the app keeps what it has.
3. **What is shown:** at start, the saved fetched list if it's valid, else the built-in list. An automatic fetch takes effect at the next start (the list never jumps under a finger). A fetch the person asked for takes effect at once if no job is running.
4. **Checking a fetched list, entry by entry.** A bad entry is dropped and the rest are kept; a bad file (not JSON, schema not 1, no enabled entry left) is thrown away whole. An entry is dropped when:
   - it fails the checks the built-in loader already makes (https only, known format, pattern rules, required fields);
   - its `public_key` is not a key file shipped inside the app;
   - the built-in list has the same id with a first image that requires a signature, and the fetched entry's first image doesn't, or names another key.
   A dropped built-in id falls back to its built-in entry, so a system never disappears because of a bad fetch.
5. **Labs** entries never replace a regular system's id (as today).
6. **Saved copy:** the validated text is saved in the app's own data folder, written to a temporary file and renamed. A newer app version's built-in list wins over a saved copy made by an older app version (store the app version with the copy).
7. **Privacy page** (`docs/privacy.md`) says this in plain words: once a day the app reads its list of systems from raw.githubusercontent.com.

## Tests every implementation needs
- A good fetched list replaces the built-in one; a new system id appears; a changed address is used.
- Not JSON, wrong schema, over 256 KB, timeout, HTTP error: built-in list stays, nothing saved.
- One bad entry (http address, unknown format): only that entry is dropped; if it was a built-in id, the built-in entry is used.
- Signature downgrade for Bazzite (first image no longer requires a signature, or another key): the built-in Bazzite entry is used.
- No second fetch inside 24 hours; a fetch after 24 hours; an asked-for check always fetches.
- A saved copy from an older app version is ignored.
