# Fix round for `ext4-android` (review of 5476a4e, 2026-11-29 10:12)

Same worktree, branch and build folder as `ext4-android.md`; its rules hold. Only `Ext4Test.kt`, `android/ci/ext4-check.sh` and, for fix 3, `core/Ext4.kt`. No emulator, no device.

The review found no bug in the writer, but paths only the test's own reader checks. Fixes:
1. **More images for the real tools** in `imagesForTheRealTools` and `ext4-check.sh`: a 1 GB image with 4096-byte sectors (give `FileDisk` the sector size; the script takes an optional sector size and cuts the partition at the right offset), a 4 GB image with 3000 empty files (inodes in use beyond group 0: `INODE_ZEROED`, its inode bitmap and table, `itable_unused`), and one sparse 2 TB image with no file (metadata only; many groups, descriptor table, backups). All must pass `e2fsck -fn` and the script's other checks.
2. **One fixed checksum:** assert the group descriptor checksum of group 0 of one image equals the value `dumpe2fs` prints for that image (hard-coded in the test, with the command that gave it in a comment).
3. **Read-back** compares the full padded last block (the zero padding too), with a test that fails when the padding differs.
4. `ext4-check.sh`: `IFS=` on its `read` lines, so a name with a leading space is read right; a test image with such a name, if the name rules let it through.

Done: the commands of `ext4-android.md` check 3, with every image of check 2 plus the new ones passing; say in the report how test 3 failed before the fix. Size: under 200 changed lines.
