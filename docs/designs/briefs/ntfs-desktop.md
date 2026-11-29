# Piece `ntfs-desktop` (version 1.3): an NTFS writer in Python, the reference for both apps

Read first: `builder-rules.md` in this folder. Worktree `~/Projects/Handheld-Forge-wt/ntfs-desktop`, branch `ntfs-desktop`, build folder `/tmp/handheld-forge-build/ntfs-desktop/`. Running at the same time: `ext4-android` (Android files only; never touch them) and a landing job for 1.2 (it changes `handheld_forge/gui.py`, `jobs.py`, `cli.py` and the Android screens; you touch none of those).

## The owner's request (2026-11-29 09:49 and 09:55)
"Can we just actually add all the most common formats to the format button? All of them get the add a file afterwards if it's applicable." Formats: exFAT, FAT32, NTFS, ext4. This piece makes NTFS possible. This PC and the phone have no NTFS formatter, so the apps write NTFS themselves, as they already do for exFAT and FAT32.

## Outcome
Later pieces wire it into Format drive. For this piece: `handheld_forge/ntfs.py` turns an empty drive into one NTFS partition across the whole drive, with optional files in its top folder, and the NTFS tools of Linux read it as a clean volume.

## Files
- Read: `handheld_forge/fat32.py` (the shape to copy: a pure `plan()` that returns regions and placed files, `sources_for()`, `write()` that writes and reads back, `read_volume()`), `tests/test_fat32.py` and `tests/fat32_golden.json` (golden hashes), `docs/designs/briefs/fat32-spec.md` (how a spec for both apps is written), `handheld_forge/exfat.py` lines 1 to 30 and `write_mbr_table`, `wipe_ends`, `MBR_MAX_SECTORS`, `TOO_BIG`, `handheld_forge/blockdev.py`.
- You own (new files only): `handheld_forge/ntfs.py`, `tests/test_ntfs.py`, `tests/ntfs_golden.json`, `docs/designs/briefs/ntfs-spec.md`, and a check script `tests/ntfs_tools_check.sh`.
- Out of scope: any screen, `jobs.py`, `cli.py`, the phone app (the next piece ports your spec to Kotlin byte for byte, so the spec must be complete enough for that).

## What to build
1. **Layout** (write it in `ntfs-spec.md` as you settle it, every field and constant, like `fat32-spec.md`): MBR, one partition type 0x07 from 1 MiB to the end of the drive (rounded down to the cluster size), refuse drives over `MBR_MAX_SECTORS` with `exfat.TOO_BIG` and drives under 64 MiB with "This drive is too small". NTFS 3.1, 512-byte sectors in the boot sector's own fields only when the drive's sector is 512; support 4096-byte drive sectors as `fat32.py` does. Cluster 4096 bytes. MFT records 1024 bytes, index blocks 4096 bytes. The usual system files 0 to 15 ($MFT, $MFTMirr, $LogFile, $Volume, $AttrDef, root `.`, $Bitmap, $Boot, $BadClus, $Secure with $SDS/$SDH/$SII, $UpCase, $Extend with whatever Windows needs inside it), records 16 to 23 reserved. $LogFile may be all 0xFF bytes (what Linux tools leave after a clean unmount); size it as Windows expects for the volume size. Volume label "USB DRIVE". Backup boot sector in the last sector of the partition. Volume serial and times come in as arguments (so the output is reproducible).
2. **Files in the top folder:** each file non-resident and in one run of clusters (contiguous), with a Win32 name (no DOS short name needed), sizes and times set, readable by every user (the same security id the root uses). The root index holds the system files and the user files in NTFS collation order; when they don't fit in the index root, use `$INDEX_ALLOCATION` index blocks with a `$BITMAP`, as the format requires. Same name rules as `fat32.py` (`_clean`, the same forbidden letters, the same "skipped" list for duplicate names, case-insensitive), so a maker's zip unpacks the same way on both formats.
3. **API like fat32.py:** `plan(drive_bytes, sector, files, volume_id, now) -> Plan` (pure: `regions` in offset order with no overlaps, `files` with offsets, `skipped`), `write(dev, plan, sources, stage, log, cancel, verify)` that writes the regions and copies the file data, then reads back and compares the regions and file data when `verify` is on, `read_volume(dev)` that lists the top folder's files and sizes (used by tests and later by the job). Reuse `fat32.sources_for` for files and zips if it fits, rather than a copy.
4. **Bytes written stay small:** on a 2 TiB drive the metadata written (regions) must stay under 64 MiB plus the files. Never write the whole drive.

## Done, as checks (write the tests first)
1. `tests/test_ntfs.py`: plan for 64 MiB, 1 GB, 64 GB and 2 TiB drives (no file is written for the big ones: test the plan only and the 64 MiB and 1 GB images); with no file, one file, and 300 files (forces index blocks); regions sorted and not overlapping; the file data offsets inside the partition and not overlapping the metadata; duplicate names skipped; too small and too big refused; read_volume lists exactly the files written; a 4096-byte-sector plan.
2. **Golden hashes** in `tests/ntfs_golden.json` for three fixed plans (64 MiB no file; 1 GB one file; 1 GB 300 small files): the SHA-256 of all region bytes in order. The phone piece must match them.
3. `tests/ntfs_tools_check.sh <image>` runs inside the `dev` box (it has `mkntfs`, `ntfsinfo`, `ntfsls`, `ntfscat`, `ntfsfix`, installed 2026-11-29): `ntfsfix -n` reports no problem, `ntfsinfo -m` reads the volume, `ntfsls` lists exactly the expected names, `ntfscat` of each file gives its bytes (compare SHA-256). Run it on the three golden images and a 4 GB image with one 100 MB file. Partition at 1 MiB: pass the tools the partition (`--offset` is not in all tools; cut the partition out with `dd skip=2048` into a second file under the build folder). Compare also with `mkntfs -F -Q` on an image of the same size, field by field of `ntfsinfo -m`, and explain any difference in the spec.
4. Commands that must pass: `QT_QPA_PLATFORM=offscreen PYTHONPATH=. ~/.cache/handheld-forge/check-venv/bin/python -m pytest -q -p no:cacheprovider --basetemp=/tmp/handheld-forge-build/ntfs-desktop/pytest tests/test_ntfs.py tests/test_fat32.py`, and `~/.cache/handheld-forge/check-venv/bin/ruff check --no-cache .` (lines at most 110 characters).
5. Size: about 700 lines in `ntfs.py`. If it grows past 900, stop and report what's left.

## Rules for writing it
Write from the published format descriptions (for example the Linux-NTFS project's "NTFS Documentation", flatcap.github.io/linux-ntfs) and what `ntfsinfo` shows. Do not copy code from ntfs-3g or the Linux kernel. Use the tools only to check.

## Not provable here (say so in the report)
Windows opening the drive and running chkdsk on it (the owner tests that). Real drives.

## Report
As `builder-rules.md` says. Include in the report what the phone port needs to know that is not in the spec.
