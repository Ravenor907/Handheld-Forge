# Report: ntfs-desktop

**One point for the coordinator:** the brief's "under 64 MiB written on a 2 TiB drive" cannot be met at exactly 2 TiB with 4096-byte clusters: the cluster bitmap alone is 64 MiB. Measured: 2 TB (2*10^12 bytes) writes 63.7 MiB, 2 TiB writes 69.4 MiB. The test asserts under 64 MiB up to 2 TB, and "everything but the bitmap under 8 MiB" at every size. Accept, or decide otherwise.

## Ran
(all on the commit in .agent-results.md; build output was in RAM and is deleted)
- pytest tests/test_ntfs.py tests/test_fat32.py: `48 passed, 91 subtests passed in 2.86s`
- ruff check --no-cache .: `All checks passed!`
- tests/test_ntfs.py images <dir>: exit 0
- tests/ntfs_tools_check.sh in the dev box: `OK golden1.img: 0 files`, `OK golden2.img: 1 files`, `OK golden3.img: 300 files`, `OK big.img: 1 files` (4 GB, one 100 MB file), `OK sector4k.img: 60 files`
  The script does: ntfsfix -n, ntfsinfo, ntfsls, ntfscat + SHA-256 per file, lookup of each name by ntfsinfo -F, ntfsresize --info (cluster accounting), ntfscp of three new files into the folder, the same checks again, and a field comparison with mkntfs (differences explained in the spec).

## Device proof
none

## Not verified
- Windows: opening the drive, chkdsk, copying files onto it. This is the main open risk. Points to watch in chkdsk output: $UpCase is the exFAT table (not Windows' own NTFS table); the log is 2 or 4 MiB; user names are Win32 only (no DOS name); records 16 to 23 are empty records.
- Real drives, real 4096-byte-sector hardware.
- Mounting with the Linux kernel's ntfs3 driver or ntfs-3g (needs root/FUSE); only the ntfs-3g command line tools were used.
- 64 GB and 2 TiB: plans only, no image (as the brief says). A file of 4 GB or more: planned, not written.
- The Kotlin port (next piece) against the spec.

## Changed beyond the brief
- Records are 4096 bytes (not 1024) on 4096-byte-sector drives: a record cannot be smaller than a sector (mkntfs does the same).
- $LogFile is 2 MiB under 1 GiB, else 4 MiB (not Windows' usual up to 64 MiB), to keep the bytes written small.
- A user file named like a system file ($MFT, $Extend, ...) goes to the skipped list.
- `write()` is `fat32.write` itself (only the "Making a ... partition" log line says NTFS), so no copied code. It calls the private `fat32._clean` and `fat32._key`, and `fat32.TOO_SMALL`, `NO_FIT`, `BAD_DRIVE`.
- `read_volume` returns (name, size, offset), not file bytes.
- The check script takes an optional sector size and expects `<image>.sha256` beside the image.
- The spec has no separate "settled" section: it was written together with the code.
- ntfs.py is 683 lines (limit 900).

## For the phone port and the wiring piece (not all in the spec)
- `plan(drive_bytes, sector, files, volume_id, now)`: no disk_id argument (derived from volume_id). `volume_id` is 64 random bits. `now` is **UTC** (a naive datetime is taken as UTC), while fat32.plan takes local time: the job must pass UTC.
- Reuse `fat32.sources_for` for input. Its zip error texts say "BIOS file", which reads oddly under Format drive: the job piece may want neutral wording (fat32.py is not mine).
- Nothing needs adding to pyproject.toml: exfat_upcase.bin is already packaged.
- A plan for a big drive holds the whole bitmap in memory (about 60 MiB at 2 TB, as bytes in `regions`, with temporary copies while building). On the phone, watch the heap: the bitmap and the log could be generated while writing, as long as the bytes are the same.
- Kotlin: the `/` in plan arithmetic is integer division; FAT32's same-name comparison is per code point in Python (`fat32._key`) and per char in Kotlin (the known difference in fat32-spec.md applies here too, but NTFS's own collation key comparison is identical in both).
- Golden inputs are in tests/ntfs_golden.json (volume ids up to 2^64-1: use unsigned or raw Long bits). The golden hash covers regions only, not file data.

## Docs lines
- docs/details.md: "Format drive can make an NTFS drive: one partition across the whole drive (up to 2 TB), named USB DRIVE, with an optional file or zip in its top folder. It takes files of 4 GB and more." (only once the screens offer it)
- README.md: add "NTFS" to the formats Format drive offers (only once the screens offer it).
- docs/privacy.md: none.

## Commit(s)
- 62d5854a8191db5cf97c70d45aac08ef225b9444 NTFS writer in Python: an empty drive with files in its top folder, its exact layout written down for the phone, tests and a check with the Linux NTFS tools

## Fix round (coordinator filed 10:35)
# ntfs-desktop fix round (commit 8acdfd1c3fe2a1fb379279430dd178f40a5bf4cc)

**For the coordinator, two things first:**
1. **pyproject.toml needs one change (not made, not in my files):** add "ntfs_upcase.bin" to [tool.setuptools.package-data]. Without it an installed app cannot use ntfs.py (tests run from the source tree, so they pass).
2. **Fix 1's "as mkntfs" is not what this mkntfs does.** Its $MFT bitmap is ff ff 00 07: records 16 to 23 are NOT marked used, and their headers are not in use. I did what the brief says in words (bits 0 to 23 set, 16 to 23 empty and not in use). Not known which chkdsk prefers. To follow mkntfs instead: drop "or n < QUOTA" in plan(), change the one test, the spec line, and regenerate the golden hashes.

## Ran (all on the commit)
- pytest test_ntfs.py test_fat32.py: "54 passed, 94 subtests passed"
- ruff check: "All checks passed!"
- test_ntfs.py images: exit 0
- ntfs_tools_check.sh on golden1, golden2, golden3, golden4, big, sector4k (4096): each ends "OK ...: N files" (0, 1, 300, 10, 1, 60)
- Tests first: before the code changes the new tests for the bitmap, $UpCase, reserved names, the log line, the 2 TiB limit and golden placement failed. The $Bad test passed at once.
- $AttrDef bytes: same SHA-256 as mkntfs (d7de5b1b...).

## Per fix
1. $MFT bitmap: done (see 2 above).
2. $BadClus $Bad: **no change needed**: flags 0, no sparse flag, compression unit 0, allocated = data = volume size, initialized 0 are what we already wrote; ntfsinfo shows no difference in record 8. A test now pins it.
3. $UpCase: mkntfs's table in handheld_forge/ntfs_upcase.bin (zlib, 117,628 bytes); spec has both SHA-256s and how it was obtained. The tools check compares it.
4. Limit: over 2^41 bytes refused at 512 and 4096.
5. Reserved names skipped; the log now says why.
6. Golden: placed and skipped per case, a fourth case with folding names, regenerated once.
7. Spec: updated, with a "Not proven until Windows" part.
8. Tools check: all records 0 to 26. ntfsinfo refuses 16 to 23 ("Error loading node", on mkntfs volumes too) because they are not in use, so for those the script expects the refusal and reads FILE, flags and record number itself (the fixup is covered by the Python test). ntfsinfo can exit 0 after an error, so the script now reads its output as well.

## Records 0 to 15 against mkntfs -F -Q (63 MiB partition, ntfsinfo -v field by field; times and sequence numbers of the update array left out)
| rec | field | ours | mkntfs | why |
|---|---|---|---|---|
| 0 | $DATA size and initialized, $FILE_NAME size | 28672 | 27648 | records rounded up to whole clusters (28, not 27) |
| 0 | $BITMAP allocated | 8192 | 4096 | 2 clusters, as the first brief's layout has it |
| 1, 2, 6, 11 | none seen in headers and attribute fields | | | |
| 3, 4, 7, 12-15 | $STANDARD_INFORMATION | 72 bytes with security id | 48 bytes, no id | we use $Secure ids everywhere |
| 3, 4, 7, 12-15 | $SECURITY_DESCRIPTOR | none | own descriptor in the record | same; **candidate if chkdsk complains** |
| 5 | $STANDARD_INFORMATION | 72 bytes, id 258, attributes 0x06 | 48 bytes, 0x26 | our own "everyone" access; archive bit not copied |
| 5 | root security | id 258, Everyone full | non-resident descriptor, 8 entries (Administrators, SYSTEM, Users...) | chosen so any user can use the files |
| 8 | all | same | same | |
| 9 | $SDS, $SDH, $SII | 3 descriptors (262500 bytes) | 2 (262396) | the third is id 258 |
| 10 | $UpCase:$Info | none | 32 bytes | not asked; **candidate if Windows complains** |
| 12-15 | bytes used | 184 | 288 | follows from the two rows above |

Index entries of records 5 and 11 were not compared field by field (the filter skipped them). $MFTMirr sits right after $MFT (mkntfs: mid-volume); free and allocated cluster counts differ for that reason, the smaller log and the files.

## For the phone port (not in, or easy to miss in, the spec)
- Copy ntfs_upcase.bin byte for byte.
- The "without case" duplicate rule upper-cases by code point (Python str.upper, skipped if the result is more than one character). Kotlin's Char-based upper-casing misses pairs outside the BMP, and Unicode versions can differ; the golden folding case covers some of this but has no cased letter outside the BMP.
- Regions changed (bitmap, $UpCase): all four golden hashes are new.

## Device proof
none

## Not verified
Windows opening the drive and running chkdsk; real drives; the installed package (see pyproject above); the whole tools/check.sh.

## Changed beyond the brief
- write() logs "Windows keeps that name for itself" for reserved names (it would have said another file had the name).
- Tools check also compares $UpCase's SHA-256 and reads ntfsinfo's output for errors.

## Docs lines
none (nothing user-visible until Format drive uses it)

## Commit(s)
8acdfd1c3fe2a1fb379279430dd178f40a5bf4cc

Coordinator, 10:37: followed mkntfs for the bitmap (bits 16 to 23 clear), added ntfs_upcase.bin to pyproject package data, golden hashes regenerated; tests 54 pass, ntfs-3g tool checks pass on all 6 images (commit above).
