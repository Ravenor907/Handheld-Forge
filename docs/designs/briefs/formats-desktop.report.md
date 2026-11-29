# formats-desktop

**Needs the coordinator:** 4 tests in `tests/test_drive_tools.py` (a file this piece does not own) fail on the commit, so check 4 is not green yet. They are `Fat32CliTests`: they fake `jobs.format_drive` as "the exFAT job" (it is now the one entry for every format), and one expects `--file` without FAT32 to be refused, which the brief now allows. The patch at the end fixes it; with it the whole folder passes.

## Ran
Commit 5b8f04b978a391122842be2022216b9883025ae3.
- Whole `tests` folder on the commit: `4 failed, 414 passed, 103 subtests passed` (pytest exit 1; the four above).
- Same on a throwaway copy of the commit with the patch: `417 passed, 103 subtests passed`.
- `ruff check --no-cache .`: `All checks passed!`
- Size: about 333 changed lines without the tests.

How the new tests failed before the change (17 failed, 33 passed in the two files):
- `FormatFsJobs` (12 tests: files on exFAT and ext4, ext4 error, read-back, cancel, refusals, NTFS): `format_drive` took no file system or file (`TypeError`).
- `FormatCli` (2): no `--fs` option and no `jobs.format_files` (`AttributeError`).
- `test_all_four_formats_take_a_file`: only two tiles, no `fat_ntfs`.
- `test_the_format_worker_calls_the_job`: the worker did not pass a format, file or name.
- `test_format_drive_offers_fat32_without_labs`: old tile subtitle.

Rewrites of older tests, all forced by the design (one "format" job for every format; a file with every format):
- GUI start checks: `("format", {})` and `("fat32", {...})` are now `("format", {"fs", "path", "name"})`; `finish(w, "fat32", ...)` is now `finish(w, "format", fs="fat32", ...)`.
- "exFAT hides the file row" is now "the file stays when the format changes, without the BIOS hint".
- Start tile subtitle text.
- `test_the_fat32_worker_calls_the_job` became `test_the_format_worker_calls_the_job` (all four formats, checks the `format_drive` call).
- No job test was changed; `bios_drive` and its tests are as before.

## Device proof
none (headless screenshots of the start and confirm screens were looked at).

## Not verified
- A real drive through udisks: mount, ownership of the ext4 top folder (`take-ownership`), the new partition appearing after the exFAT fallback, the password window.
- Whether this udisks can make ext4, and an NTFS drive opened by Windows.
- exFAT or ext4 with a file on a real drive: read-back drops the cached copy the same way adding Ventoy images does, but that was not measured.
- The file chooser itself (faked), and the working screen during a real job.
- `tools/check.sh` (the coordinator's, at merge).

## Changed beyond the brief
- exFAT and ext4 with a file are unmounted but not ejected (the brief says unmount), so the done page and command line say "Eject it in the file manager before you unplug it." If you would rather have them ejected like FAT32 and NTFS, it is a small change.
- Before anything on the drive changes, exFAT and ext4 read the whole file through (so a damaged zip costs nothing), as FAT32 already did.
- A file the newly picked format can't hold (4 GB or more on FAT32) is dropped and the page says why.
- A file name Windows keeps for itself (CON and the like) is refused for NTFS instead of leaving an empty drive.
- The BIOS hint under the name field shows only with FAT32, like the done page.
- File chooser title is now "Pick a file for the drive (a zip is unpacked)".
- The done text for exFAT no longer says "named USB DRIVE" (the brief's wording); the confirm page still does.
- Command line: the empty exFAT message is now "Done. One empty exFAT drive. Unplug it and plug it back in to use it."
- Known and unchanged: an empty FAT32 drive is still named BIOS (`fat32.py`). Two file-error messages from `fat32.py` still say "pick the BIOS file" for any format.
- On a short window the name field is below the fold; the page scrolls.
- This session passed 100k context; no hand-off was updated (not this piece's file).

## Docs lines
`README.md` Format drive cell: "Erases a drive as exFAT, FAT32, NTFS or ext4, and can put a file on it, for example a BIOS update."

`docs/details.md` table row: "Your own file, Ventoy, Format drive (exFAT, FAT32, NTFS or ext4, with a file)". Check the phone column against the formats-android piece.

`docs/details.md`, replace the desktop "Format drive" bullet: "**Format drive.** Pick your drive and press **Format drive**. Under **Format as** choose **exFAT** (big files, most devices), **FAT32** (BIOS updates, older devices), **NTFS** (Windows PCs) or **ext4** (Linux PCs). With any of them you can press **Choose file** to put a file on it: one file, or every file in a zip. It is read back from the drive. A single file can be renamed first. FAT32 makes one partition of up to just under 32 GB (the rest is left unformatted); a BIOS flash button needs the exact name the board's manual gives, for example MSI.ROM or GIGABYTE.bin. FAT32 and NTFS ask for your password once and eject the drive. exFAT and ext4 use the system's tools with no password; after copying a file, eject the drive in the file manager before unplugging it."

(After the review: exFAT and ext4 now eject too, so the last sentence becomes "Each format asks the system to eject the drive at the end; the page says when it's safe to unplug.")

`docs/details.md` "Password" bullet: replace its last sentence with "Format drive as exFAT or ext4 uses the system's tools with no password (exFAT falls back to the app's own formatter, with one password, if they're missing); FAT32 and NTFS ask once."

`docs/details.md` command line:
```
handheld-forge format --device /dev/sdb                              # one exFAT partition
handheld-forge format --device /dev/sdb --fs ntfs                    # or fat32, ext4
handheld-forge format --device /dev/sdb --fs ext4 --file notes.zip   # a file, or all files in a zip
handheld-forge format --device /dev/sdb --fat32 --file bios.zip      # --fat32 is --fs fat32; for a single file add --name MSI.ROM
```

1.3 release notes: "**Format drive** now offers exFAT, FAT32, NTFS and ext4, and every one of them can put a file on the drive. On the command line: `format --fs exfat|fat32|ntfs|ext4` with `--file`."

## Commit(s)
5b8f04b978a391122842be2022216b9883025ae3

## Patch for tests/test_drive_tools.py
```diff
--- a/tests/test_drive_tools.py
+++ b/tests/test_drive_tools.py
@@ -459,7 +459,7 @@
         with mock.patch.dict(os.environ, {"XDG_CONFIG_HOME": str(self.dir)}), \
                 mock.patch.object(cli, "list_drives", return_value=[self.drive]), \
                 mock.patch.object(jobs, "bios_drive", return_value=result) as fat, \
-                mock.patch.object(jobs, "format_drive") as exfat_job, \
+                mock.patch.object(jobs, "_format_udisks", return_value=([], False)) as exfat_job, \
                 redirect_stdout(out), redirect_stderr(err):
             self.assertFalse(settings.load().labs)
             code = cli.main(["format", "--device", "/dev/sdz", "--yes", *args])
@@ -493,16 +493,16 @@
         self.assertNotIn("safe to unplug", out)
         self.assertIn("Eject", out)
 
-    def test_a_file_without_fat32_is_refused(self):
+    def test_a_name_without_a_file_is_refused(self):
         src = self.dir / "b.rom"
         src.write_bytes(b"x")
-        for args in (["--file", str(src)], ["--name", "MSI.ROM"], ["--fat32", "--name", "MSI.ROM"]):
+        for args in (["--name", "MSI.ROM"], ["--fat32", "--name", "MSI.ROM"]):
             with self.subTest(args=args):
                 code, fat, exfat_job, out = self.run_cli(*args)
                 self.assertEqual(1, code)
                 fat.assert_not_called()
                 exfat_job.assert_not_called()
-                self.assertIn("--fat32" if args[0] == "--file" else "--file", out)
+                self.assertIn("--file", out)
 
     def test_a_file_that_does_not_fit_is_refused_before_asking(self):
         src = self.dir / "big.bin"
```

## After the review (coordinator, 2026-11-29 10:52 to 10:56, 9d264c6)
Reviewer: nothing high or medium; four low findings, all taken, plus the open choice and the wording:
- exFAT and ext4 re-check the drive before anything changes (still listed, still a safe USB target, same size as on the confirm screen); the raw formats already re-check through `with_drive`.
- ext4 goes on a GPT table (Linux partition type), so it has no 2 TB limit; only exFAT keeps it.
- A file named `lost+found` is refused for ext4 before the erase.
- Files must fit in 93% of the drive for ext4 (root's 5% and the tables) and 98% of (drive minus 1 MiB) for exFAT, so a file that can't fit is refused before the erase.
- exFAT and ext4 eject at the end like FAT32 and NTFS (one behaviour; owner wants it simple).
- `fat32.py`'s two zip messages say "pick the file", not "the BIOS file".
Tests: new ones failed first (8 of 16 in FormatFsJobs), then all desktop tests 421 pass, ruff clean. `tests/integration_jobs.py` (real udisks on a loop device) now passes `recheck=False` to its first format too; not run here (it needs the CI job).
