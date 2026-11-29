#!/bin/bash
# Lands one finished piece of work: rebases its branch on main, runs every check (tools/check.sh) on
# that exact commit and, only if they all pass, moves main forward to it (no merge commit). Then it
# removes the piece's worktree, branch and RAM build folders. Run it after the piece's verifier and
# review are done and its REPORT.md is copied to docs/designs/briefs/<piece>.report.md.
#   tools/land.sh <piece>        the checks' output: ~/.cache/handheld-forge/check-<piece>.log
# As a background job that outlives the chat (its last lines say what happened):
#   systemd-run --user --unit=hf-land-<piece> --collect bash -c 'tools/land.sh <piece> > ~/.cache/handheld-forge/land-<piece>.out 2>&1'
set -euo pipefail
unset LISTEN_FDS LISTEN_PID LISTEN_FDNAMES LISTEN_PIDFDID  # a job started by systemd breaks podman otherwise
piece=${1:?piece name, e.g. fat32-android}
repo=$(cd "$(dirname "$0")/.." && pwd)
wt=$HOME/Projects/Handheld-Forge-wt/$piece
log=$HOME/.cache/handheld-forge/check-$piece.log
[ -d "$wt" ] || { echo "land: no worktree $wt"; exit 2; }
if [ -n "$(git -C "$wt" status --porcelain)" ]; then
  echo "land: $wt has files that aren't committed:"; git -C "$wt" status --short; exit 2
fi
git -C "$wt" rebase -q main
tip=$(git -C "$wt" rev-parse HEAD)
echo "land: checking $piece at $tip ($(date +%H:%M:%S))"
if ! "$wt/tools/check.sh" > "$log" 2>&1; then
  echo "land: the checks FAILED ($(date +%H:%M:%S)); nothing merged. Last lines of $log:"; tail -n 25 "$log"; exit 1
fi
grep -E 'passed|run, ' "$log" || true
if [ "$(git -C "$wt" rev-parse HEAD)" != "$tip" ] || [ -n "$(git -C "$wt" status --porcelain)" ]; then
  echo "land: the worktree changed while the checks ran; nothing merged"; exit 1
fi
git -C "$repo" merge -q --ff-only "$tip" || { echo "land: main moved while the checks ran; nothing merged, run again"; exit 1; }
git -C "$repo" worktree remove --force "$wt"
git -C "$repo" branch -q -d "$piece"
rm -rf /tmp/handheld-forge-build/"$piece"*
echo "land: $piece is merged, main is $tip ($(date +%H:%M:%S))"
