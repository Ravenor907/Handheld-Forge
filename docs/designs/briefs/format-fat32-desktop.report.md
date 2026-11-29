# format-fat32-desktop

**Needs the coordinator:** one test in `tests/test_jobs.py` (a file this piece does not own) fails on the commit, so check 4 is not green yet. `test_cli_is_a_labs_tool` runs the `bios` command, which the brief removes. The brief says the BIOS job tests are in `tests/test_drive_tools.py`, but they are in `tests/test_jobs.py`. The patch at the end of this report fixes it. It drops the Labs gate checks, because the feature no longer sits behind Labs.

## Ran
Commit 236966f3218ad2e932ebd1a46b98e9e6200a0f34.
- Whole `tests` folder on the commit: `1 failed, 376 passed, 33 subtests passed` (the one above: `invalid choice: 'bios'`).
- Same, on a throwaway copy of the commit with the patch applied: `377 passed, 33 subtests passed`.
- `ruff check --no-cache .`: `All checks passed!`
- Size: 169 added and 126 removed lines without the tests (295 changed).

How the new tests failed before the change (13 failures, 24 passed):
- `Fat32EmptyJobTests` (empty drive, failed eject, cancel, internal drive): `TypeError ... not 'NoneType'`, the job took no empty path.
- `Fat32CliTests`: `--fat32` and `--file` gave `SystemExit: 2`; the bios-is-gone test gave `SystemExit not raised`. `test_plain_format_is_still_exfat` passed before too, as it should (it guards today's behaviour).
- `test_format_drive_offers_fat32_without_labs`: the tile still said "Empty exFAT drive for files".
- `test_the_fat32_worker_calls_the_job`: `ValueError: fat32`.

I removed one line I had written in the new GUI test (it expected the tick box to untick after a faked start, which nothing asks for). No older test was loosened apart from the rewrite below.

Old test to new test:
- `test_labs_bios_drive` became `test_format_drive_offers_fat32_without_labs`. Kept: confirm title, drive tile, erased wording, name field and its default, chosen name reaching the job, no keep card or Secure Boot box, one check line, zip shows names and no name field, damaged zip says why and picks nothing, safe to unplug only after an eject, names never read as markup, flash button hint, error screen, other confirm screens have no name field.
- Changed with the design: the Labs card checks became "Labs has no BIOS card"; "Erase and make" is "Erase and format"; Go back goes to the start screen; turning Labs off leaves the Format drive confirm open; done title "Drive formatted" and button "Make another" (was "Done"); error title "The drive wasn't finished".
- `test_cli_is_a_labs_tool`: see the patch; `Fat32CliTests::test_fat32_with_a_file` already covers the same call.
- The BIOS job tests in `tests/test_jobs.py` are untouched and pass; `jobs.bios_drive` and `jobs.bios_files` keep their names so they still do.

## Device proof
none (headless screenshots of the confirm screens were looked at).

## Not verified
- A real drive through udisks (password window, 4096-byte sectors, eject).
- A real drive in a board's BIOS flash tool.
- The file chooser itself (faked in the test), and the working screen during a real job.
- The command line against a real drive (the job is faked in those tests).
- `tools/check.sh` (the coordinator's, at merge).

## Changed beyond the brief
- Command line: `--name` without `--file` is refused too; `format --fat32` says whether it is safe to unplug, and follows the "skip the read-back check" setting as `bios` did.
- Working screen: "Formatting the drive" with no file, "Copying the files to the drive" with one.
- Stopped message now says "format it again" instead of "make it again".
- A new list of systems arriving now closes any confirm screen (the exception for the old Labs confirm is gone).
- Worth deciding (not changed): an empty FAT32 drive is still named **BIOS** (the volume label in `fat32.py`). Changing it touches the shared spec and the phone app too.
- Worth knowing: with a file chosen, the password note and tick box are below the fold at 620 x 760; the page scrolls.
- This session passed 100k context; no hand-off was updated (not this piece's file).

## Docs lines
README table: `Labs (Batocera, SystemRescue, drive test, check)`, and put "BIOS update drive" with Format drive as "Format drive: exFAT or FAT32 (with a file)". Same row in `docs/details.md` line 14.

`docs/details.md`, replace the "BIOS update drive (Labs)" bullet: "**Format drive.** Pick your drive and press **Format drive**. Under **Format as** choose **exFAT** (big files, most devices) or **FAT32** (BIOS updates, older devices). FAT32 makes one partition of up to just under 32 GB (the rest is left unformatted). With FAT32 you can also press **Choose file** to put a file on it: a BIOS file, or every file in the maker's zip. It is read back and the drive is ejected. A single file can be renamed first; a BIOS flash button needs the exact name the board's manual gives, for example MSI.ROM or GIGABYTE.bin. It asks for your password once."

`docs/details.md` command line, replace the `bios` line:
```
handheld-forge format --device /dev/sdb --fat32                      # empty FAT32
handheld-forge format --device /dev/sdb --fat32 --file bios.zip      # for a single file add --name MSI.ROM
```

1.2 release notes: "The BIOS update drive is no longer hidden in Labs: pick **Format drive**, then **FAT32**, and choose a file if you want one. On the command line, `bios` is now `format --fat32 --file`."

## Commit(s)
236966f3218ad2e932ebd1a46b98e9e6200a0f34

## Patch for tests/test_jobs.py
```diff
--- a/tests/test_jobs.py	2026-11-29 09:46:16.122001566 -0800
+++ b/tests/test_jobs.py	2026-11-29 09:50:53.315579815 -0800
@@ -210,16 +210,13 @@
         self.assertEqual(bytes(MB), self.dev.read_bytes()[:MB])
         self.assertEqual(0, os.stat(self.dev).st_blocks)
 
-    def test_cli_is_a_labs_tool(self):
+    def test_cli_format_fat32_needs_no_labs(self):
         src = self.dir / "b.rom"
         src.write_bytes(b"x" * 100)
         env = {"XDG_CONFIG_HOME": str(self.dir)}
-        args = ["bios", "--device", "/dev/sdz", str(src), "--name", "MSI.ROM", "--yes"]
+        args = ["format", "--device", "/dev/sdz", "--fat32", "--file", str(src), "--name", "MSI.ROM", "--yes"]
         with mock.patch.dict(os.environ, env), mock.patch.object(jobs, "bios_drive") as job, \
                 mock.patch.object(cli, "list_drives", return_value=[self.drive]):
-            self.assertEqual(1, cli.main(args))
-            job.assert_not_called()
-            settings.save(settings.Settings(labs=True))
             job.return_value = (["MSI.ROM"], True)
             self.assertEqual(0, cli.main(args))
         self.assertEqual((self.drive, src, "MSI.ROM"), job.call_args.args[:3])
```
