# The BIOS update drive: exact layout (both apps must write the same bytes)

Owner, 2026-11-29 05:02: "format any drive as FAT32 with one partition under 32 GB, the rest of the drive left unformatted, then add a BIOS file from the phone's Downloads."

## The planner is a pure function
`plan(drive_bytes, sector, files, volume_id, disk_id, now)` returns every metadata region as `(byte offset, bytes)` plus, per file, the byte offset its data starts at. No I/O inside it. `files` is a list of `(name, size)`, known up front. The same inputs give the same bytes in Python and Kotlin; tests compare SHA-256 values of the regions.

## Partition
- `sector` is the drive's logical block size: 512 or 4096. Anything else: refuse.
- Partition starts at 1 MiB. It ends at `min(drive_bytes, 30517 MiB)` rounded down to a whole MiB (30517 MiB = 31,999,393,792 bytes, under 32 GB counted in either unit). Everything after it stays unpartitioned and untouched.
- Refuse when the partition would be under 64 MiB ("This drive is too small").
- Before writing: zero the first 1 MiB (old tables) and the last 33 sectors of the drive (an old GPT's backup copy).
- MBR (sector 0): zeros; `disk_id` (4 bytes) at 440; one entry at 446: `00`, `FE FF FF`, type `0C`, `FE FF FF`, start LBA (u32 LE), sector count (u32 LE); `55 AA` at 510. On 4096-byte sectors the rest of the sector is zero.

## FAT32 volume
- Cluster size from the partition's size: up to 260 MiB one cluster = 512 bytes; up to 8 GiB 4096; up to 16 GiB 8192; above that 16384. Never smaller than `sector`. If that gives fewer than 65,525 clusters: refuse as too small. (At sector 4096 this rule, not the 64 MiB one, sets the smallest drive: about 257 MiB. Same message.)
- Reserved sectors 32, two FATs, root directory starts at cluster 2.
- FAT size in sectors: the smallest `f` with `f * sector / 4 >= clusters + 2`, where `clusters = floor((total_sectors - 32 - 2*f) / sectors_per_cluster)`.
- Boot sector (partition sector 0, copy at sector 6): `EB 58 90`, OEM `MSDOS5.0`, bytes per sector, sectors per cluster, reserved 32, FATs 2, root entries 0, total16 0, media `F8`, fatsz16 0, sectors per track 63, heads 255, hidden sectors = partition start LBA, total32, fatsz32, flags 0, version 0, root cluster 2, FSInfo sector 1, backup boot sector 6, 12 zero bytes, drive number `80`, 0, boot signature `29`, `volume_id` (u32 LE), label `BIOS` padded to 11 with spaces, type `FAT32   `, `55 AA` at 510.
- FSInfo (sector 1, copy at 7): `52 52 61 41` at 0, `72 72 41 61` at 484, free cluster count at 488 (u32 LE: all clusters minus the root directory's and the files' clusters), next free cluster at 492 (u32 LE: 2 plus the number of used clusters; `FFFFFFFF` when none is free), `00 00 55 AA` at 508.
- Both FATs: entry 0 = `0FFFFFF8`, entry 1 = `0FFFFFFF`, then the root directory's chain, then each file's chain in order, all contiguous, each ending in `0FFFFFFF`; the rest zero. The whole FAT area is written (zeros included).
- Root directory: as many clusters as its entries need, zero filled. First entry: volume label `BIOS`, attribute `08`. Then each file in order.
- File names: if the name is already a valid upper-case 8.3 name, one plain entry. Otherwise long-name entries (UTF-16, checksum of the short name, last-first order) followed by a short alias built the Windows way (strip invalid characters, upper-case, first six characters, `~1`, counting up until unused). Names are compared without case; a second file with the same name is skipped and logged. Characters FAT forbids (`" * / : < > ? \ |` and control characters) are replaced with `_`.
- Entry fields: attribute `20`, created, written and accessed stamps from `now` (local time), first cluster high and low words, size. An empty file has first cluster 0 and no chain.
- Files are laid out one after another right behind the root directory. A file of 4 GiB or more, or files that don't fit: refuse before anything is erased.

## Writing and checking
1. Plan first; refuse early with a plain message. Nothing is erased before the plan succeeds.
2. Write the zeroed areas and metadata, then each file's data, then flush.
3. Read back: every metadata region and every file (SHA-256 against what was written), unless Labs' "skip the read-back check" is on.
4. The drive is safe to unplug when the job reports done (flush and eject as the other drive tools do).

## Input
- A single file: copied under the name the user confirms (default: its own name).
- A `.zip` (by content, starts with `PK\x03\x04`): every file inside is copied into the top folder by its base name; folders are flattened; clashes keep the first and log the rest. Unpacked size and names come from the zip's directory, so the plan is exact before erasing.

## Tests every implementation needs
- Geometry for drive sizes 64 MiB + 1 MiB (smallest), 256 MiB, 8 GB, 16 GB, 32 GB, 64 GB and 1 TB at sector 512, and 32 GB at 4096: partition end, cluster size, cluster count, FAT size.
- Refusals: too small, a 128 MiB drive at sector 4096 (too small by the cluster rule), bad sector size, file too big, files don't fit.
- Names: `MSI.ROM` (plain), `GIGABYTE.bin` (lower-case extension needs a long name), a 40-character name, two names with the same first six characters, forbidden characters, a duplicate.
- A whole image built into a sparse file: `fsck.fat -n` reports no errors where that tool exists (the desktop's host has it; it can't skip the partition table, so the test copies the partition's bytes, from its start to its end, into a second sparse file and checks that), and reading the files back through the app's own reader gives the same bytes.
- Golden values: SHA-256 of all metadata regions (in offset order) for three fixed inputs, written into `tests/fat32_golden.json` by the desktop piece and asserted by both apps' tests.

## Settled by the desktop writer (2026-11-29; the phone must do the same)
Where the text above was silent or clashed, `handheld_forge/fat32.py` decides, and `tests/fat32_golden.json` holds the resulting hashes:
1. "Regions" include the zeroed areas: the whole first 1 MiB (the MBR is in it), all 32 reserved sectors, both FATs, the root directory, and the drive's last 33 sectors. Regions never overlap. A golden hash is over the regions' bytes joined in offset order.
2. If file data reaches into the last 33 sectors, the zeroed tail starts after the file's last sector.
3. Names: trailing dots and spaces are removed; a name left empty becomes `_`; control characters are 0-31 and 127-159; a lone surrogate becomes `_`; a name over 255 UTF-16 units is refused.
4. "The same name without case" compares one character at a time, upper-cased (as Kotlin's `uppercaseChar` does). Known difference, left as it is (phone review, 2026-11-29): for letters outside the basic plane (such as Deseret) and a few Greek letters with an iota below, the two apps can disagree on whether two names are the same; no BIOS file is named that way.
5. Short alias: leading dots and spaces dropped, split at the last dot, characters outside A-Z, 0-9 and ``!#$%&'()-@^_`{}~`` removed, only a-z upper-cased, an empty base becomes `_`. From `~10` on the base gets shorter. Every name that reads as 8.3 without case is reserved first, so an alias never equals another file's name.
6. Volume label entry: name and attribute only, no time stamps. Creation tenths byte is 0. Years are clamped to 1980-2107.
7. Zip: names are also split at `\`; only the last part is used, so `..` and absolute paths can't leave the top folder. Password-protected zips, methods other than stored or deflated, and zips with no files are refused before anything is erased.
8. **Before the drive is touched, every file is read to its end once** (zip members with their CRC check). A damaged zip ("This zip file is damaged. Download it again.") or a file that is no longer the planned size ("<name> changed size while it was being copied. Start again.") stops the job with the drive as it was. The same errors during the copy itself stop it too.
