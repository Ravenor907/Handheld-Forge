# The NTFS drive: exact layout (both apps must write the same bytes)

Owner, 2026-11-29 09:55: all the most common formats under Format drive, each able to take a file. This PC and the phone have no NTFS formatter, so the apps write NTFS themselves. `handheld_forge/ntfs.py` is the reference; `tests/ntfs_golden.json` holds the hashes both apps must produce.

Written from the published format descriptions (the Linux-NTFS project's "NTFS Documentation") and from what `ntfsinfo` shows of a volume made by `mkntfs`. All numbers are little-endian. "Zero" is meant wherever nothing is said.

## The planner is a pure function
`plan(drive_bytes, sector, files, volume_id, now)` returns the metadata regions as `(byte offset, bytes)`, in offset order without overlaps, plus, per kept file, `(source index, name, size, data offset)` and the skipped names. No I/O inside it.
- `files` is a list of `(name, size in bytes)`.
- `volume_id` is 64 bits (the caller picks it at random).
- `now` is **UTC** (unlike FAT32, which takes local time), cut to whole seconds. `T = seconds since 1601-01-01 00:00:00 * 10,000,000` (u64). Every time stamp on the volume is `T`.

## Refusals, in this order
1. `sector` not 512 or 4096: "This drive uses N-byte sectors, which this app can't set up."
2. `drive_bytes > 2^41` (2 TiB, at any sector size): the exFAT message "This drive is over 2 TB, which this app can't set up."
3. `drive_bytes < 64 MiB`: "This drive is too small".
4. While going through the names: a kept name over 255 UTF-16 units: "The name <first 40 characters>... is too long."
5. Files don't fit (below): "These files don't fit on the drive."

## Names
- Cleaned exactly as on FAT32 (`fat32-spec.md`): `" * / : < > ? \ |`, control characters (0-31, 127-159) and lone surrogates become `_`; trailing dots and spaces removed; an empty name becomes `_`.
- Files are taken in input order. A cleaned name is **skipped** (added to the skipped list) if it is a name Windows keeps for its devices, or if it equals an earlier kept name or a system name by either of two comparisons: FAT32's "same name without case" (each character upper-cased on its own), or equal NTFS collation keys. The system names are `$MFT $MFTMirr $LogFile $Volume $AttrDef . $Bitmap $Boot $BadClus $Secure $UpCase $Extend`. The skip check comes before the length check.
- **Windows reserved names**: take the part of the cleaned name before its first `.`, drop trailing spaces from that part; if it is all ASCII and, upper-cased, one of `CON PRN AUX NUL COM1` to `COM9` `LPT1` to `LPT9`, the file is skipped (so `con`, `Aux.rom`, `nul.tar.gz` and `CON .txt` are; `CONSOLE`, `COM0`, `COM10` and `a.con` are not). The log says "Left out X: Windows keeps that name for itself".
- The "without case" comparison works on whole code points (also outside the BMP), as Python's `str.upper` does one character at a time. The golden case with folding names checks it.
- **Collation key**: the name's UTF-16 code units, each replaced through the `$UpCase` table. Keys are compared unit by unit; a key that is a prefix of another comes first.
- **$UpCase table**: Windows' table, 65,536 u16 values (131,072 bytes), SHA-256 `41c26bc7a12bdaeb26025c93118697c7e3ef81ee048b00fe5cce2a472e0e0742`. Both apps carry the same file, `handheld_forge/ntfs_upcase.bin`: that table as one zlib stream (117,628 bytes, SHA-256 `7a8e8224aabe60ea7fc1d7c1e4d81fc319118b707109167105d902c31ea90215`; unpack with any zlib reader, Kotlin: `java.util.zip.InflaterInputStream`). It was obtained on 2026-11-29 by formatting an empty image with `mkntfs -F -Q` and reading the result with `ntfscat <image> '$UpCase'`; the bytes are the same on a 63 MiB and a 952 MiB image. Do not repack it: copy the file. It is not the exFAT table.

## Fixed sizes
Cluster 4096. Index block 4096. MFT record size `R = max(1024, sector)` (1024, or 4096 on a 4096-byte-sector drive: a record can't be smaller than a sector).

## Partition and volume
- Partition starts at byte 1 MiB. `P = drive_bytes // 4096 * 4096 - 1 MiB` (its size).
- `total_sectors = P // sector - 1` (the partition's last sector holds the boot sector's copy and is outside the volume). `clusters = total_sectors // (4096 // sector)` (that is `P // 4096 - 1`).
- Cluster numbers (LCN) count from the partition's start: byte offset on the drive is `1 MiB + LCN * 4096`.

### MBR (the first 1 MiB of the drive, written whole, zeros included)
`disk_id` (u32 at 440) = `(volume_id & FFFFFFFF) XOR (volume_id >> 32)`, or 1 if that is 0. One entry at 446: `00`, `FE FF FF`, type `07`, `FE FF FF`, start LBA `1 MiB // sector` (u32), sector count `P // sector` (u32). `55 AA` at 510.

### Boot sector (one sector; at LCN 0 and, the same bytes, in the partition's last sector)
| offset | value |
|---|---|
| 0 | `EB 52 90`, then `NTFS` and four spaces |
| 11 | u16 bytes per sector (`sector`) |
| 13 | u8 sectors per cluster (`4096 // sector`) |
| 21 | u8 `F8` |
| 24 | u16 63, u16 255, u32 hidden sectors = partition start LBA |
| 36 | u32 `00800080` |
| 40 | u64 `total_sectors` |
| 48 | u64 LCN of $MFT, u64 LCN of $MFTMirr |
| 64 | u8 MFT record: `F6` when R = 1024 (2^10), `01` when R = 4096 (one cluster) |
| 68 | u8 clusters per index block: 1 |
| 72 | u64 `volume_id` |
| 84 | `FA F4 EB FD` (stop, if someone boots it) |
| 510 | `55 AA` |

## Where everything sits
One after another from LCN 0, no gaps:

| what | clusters |
|---|---|
| $Boot | 2 (the boot sector, then zeros) |
| $MFT's own $Bitmap | `B = max(2, ceil(S / 4096))`, with `S` = its data size, below |
| $MFT | `ceil(records * R / 4096)` (starts at LCN 4 unless there are over 65,000 files) |
| $MFTMirr | `max(4096, 4*R) / 4096` (1, or 4 when R = 4096) |
| $LogFile | `L / 4096`, `L` = 2 MiB when `P < 1024 MiB`, else 4 MiB |
| $AttrDef | 1 |
| $Secure's $SDS | `ceil(len(SDS) / 4096)` (65) |
| $UpCase | 32 |
| $Bitmap | `ceil(Z / 4096)`, `Z = ceil(ceil(clusters / 8) / 8) * 8` |
| root folder's index blocks | as many as the tree needs (0 if the root record holds it) |
| each file's data, input order | `ceil(size / 4096)` (none for an empty file) |

- `per = max(1, 4096 // R)`; `records = ceil((27 + kept files) / per) * per`.
- `S = ceil(ceil(records / 8) / 8) * 8`.
- If the first index-block LCN plus all file clusters exceeds `clusters`, refuse (files don't fit); check again after the index blocks are counted.

## Regions
In offset order: the first 1 MiB; then $Boot, $MFT bitmap, $MFT, $MFTMirr, $LogFile, $AttrDef, $SDS, $UpCase, $Bitmap, the index blocks (left out when there are none), each its whole clusters; then the tail. File data is not a region. A golden hash is the SHA-256 of all regions' bytes joined in this order.

**Tail**: `end = drive_bytes // sector * sector`; `tail = max(end - 33 * sector, 1 MiB + used_clusters * 4096)` where `used_clusters` includes the files. The region is `end - tail` zeros, with the boot sector copied at byte `1 MiB + P - sector`. (It also clears an old GPT's backup.)

## MFT records
### Record header and fixups
`FILE`; u16 at 4: `0x30` (update sequence array offset); u16 at 6: `R // 512 + 1`; u64 at 8: 0 (log sequence number); u16 at 16: sequence number; u16 at 18: hard link count; u16 at 20: first attribute offset `F = ceil((0x30 + 2 * (R // 512 + 1)) / 8) * 8` (`0x38`, or `0x48` for R = 4096); u16 at 22: flags (1 in use, 2 folder, 4 inside $Extend, 8 view index); u32 at 24: bytes used; u32 at 28: R; u64 at 32: 0; u16 at 40: next attribute id = number of attributes; u32 at 44: record number.

Attributes follow from `F`, then `FF FF FF FF 00 00 00 00`. Bytes used is the offset just after those 8 bytes.

**Fixup** (records and index blocks): u16 `1` at the array offset; for each 512-byte piece `i` (the step is 512 even on 4096-byte sectors): copy the piece's last 2 bytes to array offset `+ 2 + 2i`, then write `01 00` there.

**Sequence number**: records 1 to 23: the record number; record 0 and records 24 up: 1. A **reference** to record `n` is `n | sequence << 48`.

### Attribute headers
Attributes appear in each record in the order given below (that is ascending type, then name). Attribute id (u16 at 14) = its position, from 0.

**Resident**: u32 type, u32 length, u8 0, u8 name length in characters, u16 name offset 24, u16 flags 0, u16 id, u32 value length, u16 value offset `V = ceil((24 + 2*name_len) / 8) * 8`, u8 indexed (1 only for $FILE_NAME), u8 0; name at 24 (UTF-16), value at V. Length = `ceil((V + value length) / 8) * 8`.

**Non-resident**: u32 type, u32 length, u8 1, u8 name length, u16 name offset 64, u16 flags 0, u16 id, u64 first VCN 0, u64 last VCN `clusters - 1`, u16 runs offset `M = ceil((64 + 2*name_len) / 8) * 8`, u16 0, u32 0, u64 allocated size `clusters * 4096`, u64 data size, u64 initialized size (= data size except $Bad: 0); name at 64, runs at M. Length = `ceil((M + runs length) / 8) * 8`.

**Runs** (always one run): header byte `(offset bytes << 4) | length bytes`, the cluster count, the LCN, then a `00` byte. Each number uses the fewest bytes that hold it as a **signed** value. A hole has no LCN (offset bytes 0).

### Attribute values
- **$STANDARD_INFORMATION** (0x10), 72 bytes: T, T, T, T, u32 file attributes, 12 zeros, u32 owner id 0, u32 security id, u64 0, u64 0.
- **$FILE_NAME** (0x30): u64 parent folder reference, T, T, T, T, u64 allocated size, u64 data size, u32 file attributes, u32 0, u8 name length, u8 name space, name (UTF-16). Folder index keys are exactly this value, the same bytes as in the record.
- **$VOLUME_NAME** (0x60): `USB DRIVE` in UTF-16 (18 bytes). **$VOLUME_INFORMATION** (0x70): u64 0, u8 3, u8 1, u16 0.

File attribute bits: hidden+system `0x06`, archive `0x20`, folder `0x10000000` (in $FILE_NAME only, never in $STANDARD_INFORMATION), view index `0x20000000`. Name space: 3 for system names, 1 (Win32 only, no DOS short name) for the user's files.

### The records
`SI(a, s)` = $STANDARD_INFORMATION with file attributes `a`, security id `s`. All $DATA below without a name is unnamed.

For records 0 to 11 the $FILE_NAME has parent = record 5, name space 3, the system name above, and (allocated, size, attributes):

| rec | name | allocated, size | $FILE_NAME attributes |
|---|---|---|---|
| 0 | $MFT | its clusters * 4096, records * R | 0x06 |
| 1 | $MFTMirr | max(4096, 4R) twice | 0x06 |
| 2 | $LogFile | L, L | 0x06 |
| 3 | $Volume | 0, 0 | 0x06 |
| 4 | $AttrDef | 4096, 2560 | 0x06 |
| 5 | . | 0, 0 | 0x10000006 |
| 6 | $Bitmap | its clusters * 4096, Z | 0x06 |
| 7 | $Boot | 8192, 8192 | 0x06 |
| 8 | $BadClus | 0, 0 | 0x06 |
| 9 | $Secure | 0, 0 | 0x20000006 |
| 10 | $UpCase | 131072, 131072 | 0x06 |
| 11 | $Extend | 0, 0 | 0x10000006 |

Each of these records has 1 hard link and `SI(its $FILE_NAME attributes without the folder bit, security id)`, then the $FILE_NAME, then:

| rec | flags | security id | further attributes |
|---|---|---|---|
| 0 | 1 | 256 | $DATA (its run, size records * R); $BITMAP 0xB0 (non-resident, the $MFT bitmap's run of B clusters, data size S) |
| 1 | 1 | 256 | $DATA (mirror run, size max(4096, 4R)) |
| 2 | 1 | 256 | $DATA (log run, size L) |
| 3 | 1 | 257 | $VOLUME_NAME; $VOLUME_INFORMATION; empty resident $DATA |
| 4 | 1 | 256 | $DATA (run, size 2560) |
| 5 | 3 | 258 | the root folder, below |
| 6 | 1 | 256 | $DATA (run, size Z) |
| 7 | 1 | 256 | $DATA (run at LCN 0, size 8192) |
| 8 | 1 | 256 | empty resident $DATA; $DATA named `$Bad`: a hole of `clusters` clusters, data size `clusters * 4096`, initialized 0 |
| 9 | 9 | 257 | $DATA named `$SDS` (run, size len(SDS)); $INDEX_ROOT `$SDH`; $INDEX_ROOT `$SII` |
| 10 | 1 | 256 | $DATA (run, size 131072) |
| 11 | 3 | 257 | $INDEX_ROOT `$I30` (below) |

- **Records 12 to 15**: flags 1, 0 hard links, no $FILE_NAME: `SI(0x06, 256)`, empty resident $DATA.
- **Records 16 to 23** (reserved) and any unused record up to `records`: still whole records, with `FILE`, the fixup, their record number at 44 and their sequence number (16 to 23: their number; others: 1); flags 0 (not in use), 0 hard links, no attributes (bytes used = F + 8).
- **Records 24 $Quota, 25 $ObjId, 26 $Reparse** (inside $Extend): flags `1|4|8`, 1 hard link, `SI(0x20000026, 257)`, $FILE_NAME (parent record 11, name space 3, sizes 0, attributes `0x20000026`), then: $Quota: $INDEX_ROOT `$O` and `$Q`; $ObjId: $INDEX_ROOT `$O`; $Reparse: $INDEX_ROOT `$R`.
- **Records 27 up**: the kept files, input order. Flags 1, 1 hard link: `SI(0x20, 258)`, $FILE_NAME (parent record 5, name space 1, allocated `ceil(size/4096)*4096`, size, attributes `0x20`), $DATA: non-resident, one run, data size = size; an empty file has an empty resident $DATA.

**$MFT bitmap** (B clusters, zero filled): bit `n` set for every `n` from 0 to `26 + kept files`. Records 16 to 23 are marked used although their headers say not in use, so nothing allocates them. (The `mkntfs` on this PC leaves those eight bits clear; see below.)

**$MFT** is all records joined, zero filled to its clusters. **$MFTMirr** is the first `4R` bytes of $MFT, zero filled to max(4096, 4R).

## Indexes
### $INDEX_ROOT value
u32 indexed attribute type, u32 collation rule, u32 4096, u8 1 (clusters per index block), 3 zeros; then the node header: u32 16 (entries offset), u32 size, u32 size again (`size = 16 + length of all entries`), u8 1 if the entries point to index blocks else 0, 3 zeros; then the entries.

### Folder entries (`$I30`: type 0x30, collation 1)
u64 reference, u16 entry length, u16 key length, u16 flags (1 has a subnode, 2 last), u16 0, key, zeros to a multiple of 8, and, with a subnode, u64 VCN of that block (entry length `ceil((16 + key)/8)*8`, plus 8). Each node ends with an end entry (reference 0, no key, flag 2; 16 bytes, or 24 with a subnode). A subnode holds the entries that sort **before** the entry pointing to it; the end entry's subnode holds those after the last.

**$Extend** (not large): entries `$ObjId` (25), `$Quota` (24), `$Reparse` (26), their $FILE_NAME values as in their records.

**Root folder** (record 5): the 12 system names (each referring to its record, `.` to record 5 itself) and every kept file, sorted by collation key. Attributes: `SI(0x06, 258)`, $FILE_NAME (`.`), $INDEX_ROOT `$I30`, and when there are index blocks: $INDEX_ALLOCATION 0xA0 `$I30` (non-resident, one run, data size `blocks * 4096`) and $BITMAP 0xB0 `$I30` (resident, `ceil(ceil(blocks/8)/8)*8` bytes, the first `blocks` bits set).

### Building the tree
1. `items` = the sorted entries, none with a subnode. If the root record with all of them in $INDEX_ROOT (no allocation, no bitmap) fits in R bytes, done.
2. Otherwise split one level into blocks (below), appending to the one block list. The entries that move up become `items`; the root's end entry gets the VCN of the last block made. Try the root record again (now with allocation and bitmap, which count toward its size). Repeat until it fits. If a pass made only one block and the root still doesn't fit, refuse (files don't fit).

**Splitting a level**: `room = 4096 - 64`. From the first entry not yet placed: `used` = size of this block's end entry measured with the *level's* end subnode (24 for upper levels, 16 for leaves); add entries while `used + entry <= room` (an entry's size includes its own subnode VCN). If all remaining entries fit, they form the last block, whose end entry takes the level's end subnode; stop. Otherwise, if exactly one entry would remain, take one fewer into this block. The block gets those entries, and its end entry takes the subnode of the next entry; that next entry moves up, its subnode now this block. Continue after it. Block VCN = its position in the block list (one block = one cluster).

### Index block
`INDX`; u16 at 4: `0x28`; u16 at 6: 9; u64 at 8: 0; u64 at 16: VCN; node header at 24: u32 `0x40 - 24` (entries offset, 40), u32 `40 + length of entries`, u32 `4096 - 24`, u8 1 if the entries have subnodes else 0. Update sequence array at `0x28`, entries from `0x40`. Fixup as for records.

### View indexes ($Secure, $Quota, $ObjId, $Reparse)
Indexed attribute type 0; the entries are never large. Entry: u16 data offset `16 + key`, u16 data length, u32 0, u16 entry length, u16 key length, u16 0, u16 0, key, data, padding; length `ceil((16 + key + data + padding)/8)*8`. End entry: 16 bytes: u32 0, u32 0, u16 16, u16 0, u16 2, u16 0.

## $Secure
**Security descriptor** (self-relative): u8 1, u8 0, u16 `0x8004`, u32 owner offset, u32 group offset (= owner offset + owner length), u32 0, u32 20 (DACL offset); DACL: u8 2, u8 0, u16 size, u16 entry count, u16 0, entries; each entry u8 0 (allow), u8 inherit flags, u16 `8 + SID length`, u32 mask, SID; then owner SID, then group SID (the same).

SIDs: SYSTEM `S-1-5-18`, Administrators `S-1-5-32-544`, Everyone `S-1-1-0`. Owner and group are Administrators in all three.

| id | access list |
|---|---|
| 256 | SYSTEM `0x120089`, Administrators `0x120089` |
| 257 | SYSTEM `0x12019F`, Administrators `0x12019F` |
| 258 | Everyone `0x1F01FF`, inherit flags 3 (files and folders made later get it too) |

**Hash**: `h = 0; for each u32 w of the descriptor: h = (w + rotate_left(h, 3)) mod 2^32`.

**$SDS**: for each id in order: pad to a multiple of 16, then u32 hash, u32 id, u64 offset of this entry, u32 length (`20 + descriptor`), descriptor. Call these bytes `E`. The stream is `E`, zeros up to 0x40000, then `E` again (data size `0x40000 + len(E)`).

The 20 bytes (hash, id, offset, length) are the **info** of an id.
- **$SDH** (collation 0x12): key = u32 hash, u32 id; data = info; padding = `49 00 49 00`. Sorted by (hash, id).
- **$SII** (collation 0x10): key = u32 id; data = info; no padding. Sorted by id.

## $Extend's contents
- **$Quota `$O`** (collation 0x11): one entry: key = Administrators SID, data = u32 256. Then the end entry.
- **$Quota `$Q`** (collation 0x10): two entries, key u32 owner id, data = u32 2, u32 1, u64 0, u64 T, i64 -1, i64 -1, u64 0, SID: id 1 with no SID, id 256 with the Administrators SID. Then the end entry.
- **$ObjId `$O`** and **$Reparse `$R`**: collation 0x13, only the end entry.

## The other system files
- **$AttrDef** (2560 bytes of data, zero filled to the cluster): 160 bytes per row: name in UTF-16 padded to 128 bytes, u32 type, u32 0, u32 0, u32 flags, u64 smallest, i64 largest (-1 = no limit). Rows, in order (type, flags, smallest, largest):
  `$STANDARD_INFORMATION` (10, 40, 30, 48), `$ATTRIBUTE_LIST` (20, 80, 0, -1), `$FILE_NAME` (30, 42, 44, 242), `$OBJECT_ID` (40, 40, 0, 100), `$SECURITY_DESCRIPTOR` (50, 80, 0, -1), `$VOLUME_NAME` (60, 40, 2, 100), `$VOLUME_INFORMATION` (70, 40, C, C), `$DATA` (80, 0, 0, -1), `$INDEX_ROOT` (90, 40, 0, -1), `$INDEX_ALLOCATION` (A0, 80, 0, -1), `$BITMAP` (B0, 80, 0, -1), `$REPARSE_POINT` (C0, 80, 0, 4000), `$EA_INFORMATION` (D0, 40, 8, 8), `$EA` (E0, 0, 0, 10000), `$LOGGED_UTILITY_STREAM` (100, 80, 0, 10000). All numbers in that list are hex.
- **$LogFile**: `L` bytes of `FF` (an empty log).
- **$UpCase**: the unpacked bytes of `ntfs_upcase.bin`.
- **$Bitmap**: its whole clusters, zero filled: bits `0 .. used_clusters-1` set; bits `clusters .. Z*8-1` (past the volume's end) set. Bit `n` is bit `n % 8` of byte `n // 8`.

## Writing and checking
The same steps as FAT32 (`fat32-spec.md`, "Writing and checking", and settled point 8): plan first; read every file to its end once before the drive is touched; write the regions, then each file in whole sectors (zero padded); flush; read back every region and every file (SHA-256), unless the read-back check is switched off. Zip handling is FAT32's (`sources_for`). There is no 4 GB limit.

## Size of what is written
The cluster bitmap is the large part: 1 bit per 4096 bytes, 32 KiB per GiB. At 2 TB it is 58 MiB and all regions together stay under 64 MiB. At exactly 2 TiB the bitmap alone is 64 MiB and the total is about 69.5 MiB. The bitmap must be written whole (old data on the drive would otherwise mark clusters used or free at random), so this is the floor with 4096-byte clusters.

The log is 2 or 4 MiB. Windows' own format makes it larger on big volumes (up to 64 MiB), which would not fit that budget; Windows can resize it (`chkdsk /L`).

## Differences from `mkntfs -F -Q` (same size, same cluster size)
`ntfsinfo -m` agrees on label, volume state and flags, version 3.1, sector, cluster and index block size, volume size in clusters, MFT record size and position, mirror size and attribute table size. It differs in:
- **$MFTMirr position**: here right after $MFT, `mkntfs` puts it mid-volume. The boot sector points to it; any place is valid.
- **Free clusters**: smaller log here (above), no non-resident security descriptor on the root, and the user's files take space.
- **Allocated MFT clusters**: more here when there are files (one record each).

Not shown by that command:
- $UpCase is byte for byte `mkntfs`'s; there is no `$UpCase:$Info` stream.
- Every record has a security id in $STANDARD_INFORMATION; none carries its own $SECURITY_DESCRIPTOR attribute (`mkntfs` does on records 3, 4, 5, 7 and 12 to 15).
- A third descriptor (id 258, everyone) for the root and the files.
- No boot code and no message in the boot sector.
- Records 16 to 23 hold no attributes at all (`mkntfs` gives each a $STANDARD_INFORMATION); neither marks their headers in use. Here their bits in the $MFT bitmap are set; `mkntfs` leaves them clear.
- $MFT is rounded up to whole clusters of records (28 on an empty drive, `mkntfs`: 27), and its $BITMAP has 2 clusters (`mkntfs`: 1).
- The root's $STANDARD_INFORMATION says hidden+system (`mkntfs`: also archive).
- $BadClus's `$Bad` is as `mkntfs` writes it: no sparse flag, compression unit 0, allocated = data size = the volume, initialized 0.

## Not proven until Windows
- Opening the drive in Windows and `chkdsk` on it.
- `$LogFile` left all `FF` (2 MiB under 1 GiB, else 4 MiB): the Linux tools accept it; that Windows starts a new log there, at that size, has not been seen.
- The $MFT bitmap bits of records 16 to 23 (above).

## Tests every implementation needs
- The four cases of `tests/ntfs_golden.json`: the hash, every file's (name, size, data offset) in input order, and the skipped names.
- Plans for 64 MiB, 1 GB, 64 GB and 2 TiB with no file, one file and 300 files; regions in order without overlaps; file data inside the volume and clear of the regions; a 4096-byte-sector plan.
- Skipped duplicates (also a system name), refusals, the app's own reader listing exactly the files written.
- On the desktop, `tests/ntfs_tools_check.sh` on real images (Linux NTFS tools).
