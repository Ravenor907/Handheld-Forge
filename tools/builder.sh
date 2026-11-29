#!/bin/bash
# Starts one builder helper on one piece of work, as its own background job (it keeps running when
# the chat stops): a new branch and worktree from main, a start prompt that points at the piece's
# brief, and a user unit hf-<piece>. Output: ~/.cache/handheld-forge/<piece>.out; the helper's own
# progress.log, REPORT.md and .agent-results.md are at the top of its worktree.
#   tools/builder.sh <piece>     piece = the brief's name in docs/designs/briefs/, also the branch
#   systemctl --user status hf-<piece>      is it still running?
set -euo pipefail
piece=${1:?piece name, e.g. fat32-desktop}
repo=$(cd "$(dirname "$0")/.." && pwd)
wt=$HOME/Projects/Handheld-Forge-wt/$piece
cache=$HOME/.cache/handheld-forge
[ -f "$repo/docs/designs/briefs/$piece.md" ] || { echo "builder: no brief docs/designs/briefs/$piece.md"; exit 2; }
mkdir -p "$cache" "$(dirname "$wt")"
git -C "$repo" worktree add -q -b "$piece" "$wt" main
cat > "$cache/prompt-$piece.txt" <<P
You are the builder for one piece of Handheld Forge version 1.0: "$piece".
Your worktree is $wt (branch $piece); you are already in it. Work only there.
Read docs/designs/briefs/builder-rules.md first, then your brief docs/designs/briefs/$piece.md and the spec it names, all inside your worktree. Follow them exactly: the files to read, the files you own, the checks under "Done" (write the tests first), the size limit, and the rules (build output only under /tmp/handheld-forge-build/$piece/, at most 12 threads, no push, no real devices, no writes under ~/.claude, commits as Ravenor907 <Ravenor907@users.noreply.github.com>, no long dashes).
Append progress lines to progress.log at the top of the worktree after each step. Before stopping, commit your work on branch $piece, then write .agent-results.md and REPORT.md at the top of the worktree as builder-rules.md says (neither is committed). If something blocks you or a file outside your area is needed, stop and say so in REPORT.md instead of guessing.
P
systemd-run --user --unit="hf-$piece" --collect --property=WorkingDirectory="$wt" \
  bash -c "claude -p --agent builder --model sonnet --permission-mode auto \"\$(cat '$cache/prompt-$piece.txt')\" > '$cache/$piece.out' 2>&1"
echo "builder: hf-$piece started in $wt at $(date +%H:%M:%S)"
