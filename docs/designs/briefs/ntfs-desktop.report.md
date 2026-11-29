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
