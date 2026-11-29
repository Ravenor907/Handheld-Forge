# Piece 0: SystemRescue drive under Labs (and one flaky test)

## Outcome in the owner's words
"Install a memory and hardware testing drive onto any drive": with Labs on, both apps list **SystemRescue** next to Batocera. Its boot menu has a memory test (Memtest86+); the live system has disk health (smartmontools), stress and a hardware list (lshw).

## Facts checked 2026-11-29 05:15 (system-rescue.org/Download/)
- Image: `https://fastly-cdn.system-rescue.org/releases/13.03/systemrescue-13.03-amd64.iso`, 1,434,386,432 bytes, HTTP 200, accepts ranges.
- Checksum: `https://www.system-rescue.org/releases/13.03/systemrescue-13.03-amd64.iso.sha256` (sha256sum style, `<hash> *<name>`).
- Signature: a GPG `.asc` only. The apps check cosign signatures only, so `signature_url` stays null.
- Newest build: page `https://www.system-rescue.org/Download/`, pattern `systemrescue-(\d+\.\d+)-amd64\.iso`.

## Change
- `handheld_forge/labs.json`: a second entry, id `systemrescue`, name `SystemRescue`, edition `Memory and hardware tests`, `min_drive_gb` 4, format `iso`, `"write": "raw"` (an Arch-based hybrid ISO that finds itself by its volume label, so it's written byte for byte like CachyOS), a warning that the drive is erased, and install steps: choose the USB drive in the boot menu; for a memory test pick the Memtest86+ entry in SystemRescue's boot menu and let it finish at least one pass; for disk health and the hardware list start SystemRescue itself.
- Tests that list the Labs systems: `tests/test_jobs.py:212`, `android/.../core/CoreTests.kt:83` and `:97`, `tests/test_config_and_gui.py:379`. Android demo ids in MainActivity.kt:344 stay Batocera.
- Docs: README.md:70, docs/details.md lines 14, 46, 117, docs/privacy.md (add Batocera's and SystemRescue's hosts to the download list).
- `tests/test_perf_paths.py` `test_cancel_and_drive_errors_leave_no_thread`: failed on GitHub (Python 3.10, dac429a) with `1 != 2`: a thread left by an earlier test ended during this one. Count only threads started by the test (compare the set of threads before and after, and require no new live thread), without loosening what it proves.

## Done when
- `python3 -B tests/check_catalog_links.py` lists SystemRescue as ok with the newest build.
- `tools/check.sh` passes on the commit.
- Not verified here unless done: a real drive made and booted. Say so.
