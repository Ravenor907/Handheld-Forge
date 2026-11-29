# Fix round for `ntfs-desktop` (review of 62d5854, 2026-11-29 10:15)

Same worktree, branch and build folder as `ntfs-desktop.md`; its rules hold (write from the format descriptions and what the tools show; never copy ntfs-3g code). Files: `ntfs.py`, `test_ntfs.py`, `ntfs_golden.json` (regenerate it once at the end; this piece owns it), `ntfs_tools_check.sh`, `ntfs-spec.md`. The goal of every fix: what Windows expects, so the owner's first Windows test passes. Where a fix says "as mkntfs", make an image with `mkntfs -F -Q` of the same size in the `dev` box and copy what `ntfsinfo -v` shows into the code and spec.

1. **$MFT bitmap:** records 0 to 23 marked in use (as mkntfs), records 16 to 23 still empty records. Spec line updated.
2. **$BadClus `$Bad`:** the attribute flags, compression unit, allocated and initialised sizes as mkntfs writes them (sparse flag if mkntfs sets it).
3. **$UpCase:** Windows' table, not the exFAT one. Take the 128 KiB table mkntfs writes (`ntfscat` of `$UpCase` on an mkntfs image) as a data file in the package (`handheld_forge/ntfs_upcase.bin`, zlib-compressed if over 20 KiB, its SHA-256 in the spec), and say in the spec how it was obtained so the phone uses the same file. Name collation and duplicate checks use it.
4. **Size limit in bytes:** refuse drives over 2 TiB (2^41 bytes) at any sector size, with the exFAT "too big" message; a test at 4096-byte sectors just over and just under.
5. **Windows reserved names** (`CON`, `PRN`, `AUX`, `NUL`, `COM1`-`COM9`, `LPT1`-`LPT9`, with or without an extension, any case) go to the skipped list; spec says so; test.
6. **Golden data covers placement:** each golden case also stores per file `(name, size, offset)` and the skipped names, and the test compares them. Add one golden case with names that differ in case folding (`ß`, `ǅ`, a name outside the BMP such as an emoji, Greek final sigma) so the port's sort and dedupe must match.
7. **Spec:** unused records 16 to 23 still carry `FILE`, the fixup and the record number; `$LogFile` stays all FF (2 MiB under 1 GiB, else 4 MiB) and is listed under "not proven until Windows" in the spec.
8. **`ntfs_tools_check.sh`** loads every record 0 to 26 with `ntfsinfo -i` (13, 14, 16 to 23 included).

Done: the commands of `ntfs-desktop.md` checks 3 and 4, every image passing `ntfs_tools_check.sh`, and in the report a field-by-field comparison table against mkntfs for records 0 to 15 (what still differs and why). Size: under 250 changed lines in `ntfs.py`.
