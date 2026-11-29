# Rules for every helper on Handheld Forge (helpers don't see the owner's memory)

- **Your area only.** Work in the worktree and on the branch your brief names. Read the files it lists; read others only when a grep proves you need them. Never edit files your brief doesn't own. If you need one, stop and say so in the report.
- **Never edit `README.md`, `docs/details.md` or `docs/privacy.md`,** even where a brief mentions them: two helpers would change the same lines. Put the wording those pages need into `REPORT.md` under **Docs lines**; the coordinator writes the pages once at the end.
- **Build output in RAM only:** `/tmp/handheld-forge-build/<piece>/`, never inside the repo or worktree. Delete it when done. Python: run with `PYTHONDONTWRITEBYTECODE=1`.
- **Threads:** at most 12 for your builds and tests (`--max-workers=12` for Gradle).
- **Desktop tests:** `QT_QPA_PLATFORM=offscreen PYTHONPATH=. ~/.cache/handheld-forge/check-venv/bin/python -m pytest -q -p no:cacheprovider --basetemp=/tmp/handheld-forge-build/<piece>/pytest tests/<file>` and `~/.cache/handheld-forge/check-venv/bin/ruff check --no-cache .`
- **Android build and tests** (inside the `dev` box, B = `/tmp/handheld-forge-build/<piece>`):
  `mkdir -p $B && echo 'allprojects { layout.buildDirectory.set(new File("'$B'/out/${project.name}")) }' > $B/ram.gradle`
  `distrobox enter dev -- bash -c 'cd <worktree>/android && ANDROID_HOME=$HOME/Android/Sdk ./gradlew --no-daemon -q --max-workers=12 -I '$B'/ram.gradle --project-cache-dir '$B'/cache -Pkotlin.project.persistent.dir='$B'/kotlin :app:assembleDebug :app:testDebugUnitTest --tests "<your test class>"'`
  If podman says "disk I/O error: bad file descriptor", run `unset LISTEN_FDS LISTEN_PID LISTEN_FDNAMES LISTEN_PIDFDID` first.
- **While working** run only your own tests. The full `tools/check.sh` is run once by the coordinator at merge.
- **Tests define correctness.** Never delete, skip or loosen a test to get green; if one seems wrong, report it. Write the tests named in your brief before the code they check.
- **No push. No writes under `~/.claude`. No sudo.** No real phones or tablets; an emulator only if your brief says so.
- **Commits:** `git -c user.name=Ravenor907 -c user.email=Ravenor907@users.noreply.github.com commit`. Plain words, no AI or co-author lines, no long dashes (the "—" mark) anywhere people read: messages, app text, docs, commits.
- **App wording:** short plain words, like the rest of the app. A feature sits where a person would look for it first.
- **Nothing unused:** remove what your change makes dead.
- **Progress:** after each step append `HH:MM <percent>% <plain words>` to `progress.log` at the top of your worktree (read the clock with `date +%H:%M`; never commit this file).
- **Stop and report instead of guessing when:** a file outside your area is needed, a rule above blocks you, or anything can't be undone.
- **Before stopping**, write `.agent-results.md` at the top of the worktree: `commit: <full hash>`, then one line per command run: `$ <command> -> exit <code>`. And `REPORT.md` (not committed) with exactly these parts: **Ran** (each command, last lines of output), **Device proof** (or "none"), **Not verified**, **Changed beyond the brief**, **Docs lines**, **Commit(s)**.
