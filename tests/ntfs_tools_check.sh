#!/usr/bin/env bash
# Checks a drive image made by handheld_forge/ntfs.py with Linux's NTFS tools. Run it where
# they are installed (this PC: the dev box):
#   distrobox enter dev -- bash tests/ntfs_tools_check.sh <image> [sector size]
# <image>.sha256 lists the expected files ("<sha256>  <name>"). The partition is cut out into
# <image>.part and, to compare, mkntfs formats <image>.ref of the same size. Both are removed.
# `python tests/test_ntfs.py images <dir>` makes such images.
set -euo pipefail

img=$1
sector=${2:-512}
part=$img.part
ref=$img.ref
want=$img.sha256
fail() { echo "FAIL $img: $*" >&2; exit 1; }

start=$(od -An -tu4 -j454 -N4 "$img" | tr -d ' ')
count=$(od -An -tu4 -j458 -N4 "$img" | tr -d ' ')
rm -f "$part" "$ref"
dd if="$img" of="$part" bs="$sector" skip="$start" count="$count" conv=sparse status=none
truncate -s $((count * sector)) "$part"

out=$(ntfsfix -n "$part" 2>&1) || fail "ntfsfix: $out"
grep -qiE 'corrupt|error|fail|mismatch|inconsisten' <<<"$out" && fail "ntfsfix said: $out"
grep -q 'processed successfully' <<<"$out" || fail "ntfsfix said: $out"

info=$(ntfsinfo -f -m "$part" 2>&1) || fail "ntfsinfo -m: $info"
grep -q 'Volume Name: USB DRIVE' <<<"$info" || fail "label: $info"
grep -q 'Volume Version: 3.1' <<<"$info" || fail "version"
# every record 0 to 26: those in use load and every attribute in them dumps. 16 to 23 are
# empty and not in use, so ntfsinfo must refuse them; their headers are read directly.
# ntfsinfo can exit 0 after an error, so what it says is checked too.
read_at() { od -An "-t$1" --skip-bytes="$2" --read-bytes="$3" "$part" | tr -d ' '; }
rec=$(read_at u1 64 1)
rec=$((rec > 127 ? 1 << (256 - rec) : rec * 4096))
mft=$(($(read_at u8 48 8) * 4096))
for i in $(seq 0 26); do
    dump=$(ntfsinfo -f -v -i "$i" "$part" 2>&1) || fail "ntfsinfo -i $i: $(tail -3 <<<"$dump")"
    if ((i >= 16 && i < 24)); then
        grep -q 'Error loading node' <<<"$dump" || fail "record $i should be empty"
        at=$((mft + i * rec))
        [ "$(read_at c $at 4)" = FILE ] || fail "record $i has no FILE"
        [ "$(read_at u2 $((at + 22)) 2)" = 0 ] || fail "record $i in use"
        [ "$(read_at u4 $((at + 44)) 4)" = "$i" ] || fail "record $i number"
    else
        grep -q "Dumping Inode $i " <<<"$dump" || fail "ntfsinfo -i $i: $(tail -3 <<<"$dump")"
        grep -q 'End of inode reached' <<<"$dump" || fail "ntfsinfo -i $i stopped early"
        bad=$(grep -E '^(Error|Failed)|corrupt|Error loading' <<<"$dump" || true)
        [ -z "$bad" ] || fail "ntfsinfo -i $i: $bad"
    fi
done
upcase=$(ntfscat -f "$part" '$UpCase' | sha256sum | cut -d' ' -f1)
[ "$upcase" = 41c26bc7a12bdaeb26025c93118697c7e3ef81ee048b00fe5cce2a472e0e0742 ] || fail '$UpCase differs'

got=$(ntfsls -f "$part" | sort) || fail "ntfsls"
expected=$(cut -c67- "$want" | sort)
[ "$got" = "$expected" ] || fail "ntfsls differs: $(diff <(echo "$got") <(echo "$expected") | head -5)"
n=0
while IFS= read -r line; do
    name=${line:66}
    sum=$(ntfscat -f "$part" "$name" | sha256sum | cut -d' ' -f1) || fail "ntfscat $name"
    [ "$sum" = "${line:0:64}" ] || fail "wrong bytes in $name"
    ntfsinfo -f -F "$name" "$part" >/dev/null 2>&1 || fail "ntfsinfo -F $name"
    n=$((n + 1))
done <"$want"

# every cluster a file or table uses is marked used, and nothing is used twice
consistent() {
    ntfsresize --info --force "$part" >"$part.log" 2>&1 || fail "ntfsresize $1: $(tail -5 "$part.log")"
    grep -qiE 'corrupt|error|inconsisten|mismatch' "$part.log" && fail "ntfsresize $1: $(cat "$part.log")"
    rm -f "$part.log"
}
consistent "as made"
# ntfs-3g can add files of its own to the folder (this changes only the cut-out copy)
echo hello >"$part.new"
for name in aaa.new 'file 000a.new' zzzz.new; do
    ntfscp -f "$part" "$part.new" "$name" >/dev/null 2>&1 || fail "ntfscp $name"
    [ "$(ntfscat -f "$part" "$name")" = hello ] || fail "added file $name reads wrong"
done
consistent "after adding files"
[ "$(ntfsls -f "$part" | wc -l)" = $((n + 3)) ] || fail "files were lost when adding more"
rm -f "$part.new"

truncate -s $((count * sector)) "$ref"
mkntfs -F -Q -q -L 'USB DRIVE' -s "$sector" -c 4096 -p "$start" -H 255 -S 63 "$ref" >/dev/null 2>&1 || fail "mkntfs"
echo "-- ntfsinfo -m: ours (<) and mkntfs (>)"
diff <(ntfsinfo -f -m "$part" 2>&1 | grep -v 'Name of device') \
     <(ntfsinfo -f -m "$ref" 2>&1 | grep -v 'Name of device') || true
rm -f "$part" "$ref"
echo "OK $img: $n files"
