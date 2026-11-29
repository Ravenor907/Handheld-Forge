# fat32-desktop

## Ran
Both checks ran on the files exactly as committed in 1e9d4226d14db3b9f2d757368f4f33303497ac51.
- pytest line for tests/test_fat32.py and tests/test_drive_tools.py (-rs, no skips listed, so fsck.fat and the older tests all ran): `41 passed, 23 subtests passed in 2.32s`, exit 0.
- `ruff check --no-cache .`: `All checks passed!`, exit 0.
- Outside check of the three golden layouts (one-off script in the build folder, now deleted): `fsck.fat -n -v -l` exit 0 for all three, and 7z extracted the same names and bytes (`case 2 7z names and bytes match [...]`).

## Device proof
none

## Not verified
- A real drive in a real board's BIOS flash tool.
- A real block device (udisks, O_DIRECT) or Windows reading the drive. Only image files through FileDisk, fsck.fat and 7z.
- The golden hashes come from this code; the independent evidence for them is fsck.fat, 7z and the byte-level tests, not a second writer. The phone port will be the second one.
- The full tools/check.sh (the coordinator's, at merge).

## Changed beyond the brief
- **Size: over.** About 450 changed lines were asked; it is 447 lines of fat32.py plus 375 of tests and 14 of golden JSON (836).
- Choices where the spec is silent or clashes with itself (the phone port must copy them, and fat32-spec.md should say them):
  1. "Regions" include the zeroed areas: the whole first 1 MiB (with the MBR in it), all 32 reserved sectors, both FATs, the root directory, the drive's last 33 sectors. Regions never overlap. The golden hash is over their bytes joined in offset order.
  2. If file data reaches into the last 33 sectors, the zeroed tail starts after the file's last sector (otherwise the read-back could never match).
  3. Trailing dots and spaces are removed from names; a name left empty becomes `_`. Control characters means 0-31 and 127-159. Lone surrogates become `_`. Names over 255 UTF-16 units are refused.
  4. Without case: one character at a time upper-casing (as Kotlin does).
  5. Short alias: leading dots and spaces dropped, split at the last dot, characters outside A-Z, 0-9 and `!#$%&'()-@^_\`{}~` removed, only a-z upper-cased, empty base becomes `_`. From ~10 on the base gets shorter. Every name that reads as 8.3 without case is reserved first, so an alias never equals another file's name.
  6. Volume label entry: name and attribute only, no stamps. Creation tenths byte 0. Year clamped to 1980-2107.
  7. Zip: names also split at `\\`; encrypted zips, methods other than stored or deflated (the phone can't open them) and zips with no files are refused before anything is erased. A damaged zip is only noticed while copying, after the drive was erased (message: "This zip file is damaged. Download it again.").
  8. A file that changed size since planning stops the write with an error.
- One of my own tests had a wrong byte count (MBR zeros, 70 instead of 22); fixed before the commit. No older test was touched.
- My first test files landed in docs/designs/briefs/tests/ by mistake; moved to tests/ and the empty folder removed.

## For the next piece (bios-desktop)
`files, sources = fat32.sources_for(path, name)` (name only for a single file; a zip is recognised by content), then `p = fat32.plan(dev.block_count * dev.block_size, dev.block_size, files, volume_id, disk_id, datetime.now())`, then `fat32.write(dev, p, sources, stage, log, cancel, verify)`. Refusals are ValueError, drive and file trouble OSError, cancel is rawwrite.Cancelled. stage counts bytes, "write" then "check". p.skipped holds left-out names (write logs them).

## Docs lines
Nothing a user can see yet (no button until bios-desktop). Suggested for README / docs/details.md once it exists:
"BIOS update drive: formats a drive with one FAT32 partition of up to just under 32 GB (the rest of the drive is left unformatted) and copies your BIOS file, or every file in the maker's zip, to its top folder. The drive is erased. The copy is read back and checked."

## Commit(s)
1e9d4226d14db3b9f2d757368f4f33303497ac51
