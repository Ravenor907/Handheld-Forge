#!/usr/bin/env bash
# Checks the ext4 images that Ext4Test writes with -Pext4.out=<folder>, using the real tools.
# Run inside the dev box:  android/ci/ext4-check.sh <folder>
# For each <name>.img (with <name>.files: "sha256  name" per line): cut the partition out, then
# e2fsck must find nothing, dumpe2fs must show the features and the label, and debugfs must list
# exactly those names and give back each file's bytes.
set -euo pipefail
export LC_ALL=C.UTF-8

dir=${1:?usage: ext4-check.sh <folder with the images>}
features="dir_nlink extent extra_isize filetype huge_file large_file sparse_super uninit_bg"
work=$(mktemp -d "$dir/check.XXXXXX")
trap 'rm -rf "$work"' EXIT

fail() { echo "FAIL $name: $*"; exit 1; }

images=0
for img in "$dir"/*.img; do
    [ -e "$img" ] || { echo "No images in $dir"; exit 1; }
    name=$(basename "$img" .img)
    part=$work/part
    rm -f "$part"
    dd if="$img" of="$part" bs=1M skip=$((2048 * 512)) iflag=skip_bytes conv=sparse status=none

    report=$(e2fsck -fn "$part" 2>&1) || fail "e2fsck exit $?: $report"
    if grep -qE 'Fix\?|\? no|WARNING' <<<"$report"; then fail "e2fsck: $report"; fi

    head=$(dumpe2fs -h "$part" 2>/dev/null)
    got=$(sed -n 's/^Filesystem features: *//p' <<<"$head" | tr ' ' '\n' | sort | xargs)
    [ "$got" = "$features" ] || fail "features are '$got'"
    grep -qE '^Filesystem volume name: +USB DRIVE$' <<<"$head" || fail "wrong label"

    # "inode mode (type) uid gid size date time name"; lost+found and the dot entries aren't files.
    debugfs -R "ls -l /" "$part" 2>/dev/null |
        sed -nE 's/^ *[0-9]+ +[0-7]+ \([0-9]+\) +[0-9]+ +[0-9]+ +[0-9]+ +[0-9]+-[A-Za-z]+-[0-9]+ +[0-9:]+ (.*)$/\1/p' |
        { grep -vxE '\.|\.\.|lost\+found' || true; } |
        # debugfs prints non-ASCII bytes as \xNN; no file name here can hold a real backslash.
        while IFS= read -r line; do printf '%b\n' "$line"; done | sort >"$work/listed"
    sed 's/^[0-9a-f]\{64\}  //' "$dir/$name.files" | sort >"$work/wanted"
    diff "$work/wanted" "$work/listed" || fail "the top folder doesn't list the expected names"

    count=0
    while read -r sum file; do
        have=$(debugfs -R "cat \"/$file\"" "$part" 2>/dev/null | sha256sum | cut -d' ' -f1)
        [ "$have" = "$sum" ] || fail "$file has other bytes"
        count=$((count + 1))
    done <"$dir/$name.files"

    echo "ok $name: e2fsck clean, features and label right, $count files match"
    images=$((images + 1))
done
echo "All $images images passed"
