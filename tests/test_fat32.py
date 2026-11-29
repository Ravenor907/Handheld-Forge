"""The BIOS update drive: FAT32 layout, names, writing and reading back (fat32-spec.md)."""

import hashlib
import json
import os
import shutil
import struct
import subprocess
import tempfile
import threading
import unittest
import zipfile
from datetime import datetime
from pathlib import Path

from handheld_forge import fat32
from handheld_forge.blockdev import FileDisk
from handheld_forge.rawwrite import Cancelled

MIB = 1 << 20
NOW = datetime(2026, 11, 29, 5, 2, 31)
FSCK = shutil.which("fsck.fat")
GOLDEN = Path(__file__).with_name("fat32_golden.json")


def plan(drive, sector=512, files=(), volume_id=0x11223344, disk_id=0x55667788, now=NOW):
    return fat32.plan(drive, sector, list(files), volume_id, disk_id, now)


def region(p, offset, length):
    for at, data in p.regions:
        if at <= offset and offset + length <= at + len(data):
            return data[offset - at : offset - at + length]
    raise AssertionError(f"nothing planned at {offset}")


def root_entries(p):
    raw = region(p, p.root_offset, p.root_bytes)
    return [raw[i : i + 32] for i in range(0, len(raw), 32) if raw[i]]


class GeometryTests(unittest.TestCase):
    # drive bytes, sector, partition end, cluster bytes, clusters, FAT sectors
    CASES = [
        (65 * MIB, 512, 68157440, 512, 129022, 1009),
        (256 * MIB, 512, 268435456, 512, 514174, 4017),
        (8 * 10**9, 512, 7999586304, 4096, 1948957, 15227),
        (16 * 10**9, 512, 15999172608, 8192, 1950988, 15243),
        (32 * 10**9, 512, 31999393792, 16384, 1952069, 15251),
        (64 * 10**9, 512, 31999393792, 16384, 1952069, 15251),
        (10**12, 512, 31999393792, 16384, 1952069, 15251),
        (32 * 10**9, 4096, 31999393792, 16384, 1952062, 1907),
    ]

    def test_geometry(self):
        for drive, sector, end, cluster, clusters, fat in self.CASES:
            with self.subTest(drive=drive, sector=sector):
                p = plan(drive, sector)
                self.assertEqual(p.partition_offset, MIB)
                self.assertEqual(p.partition_offset + p.partition_bytes, end)
                self.assertEqual((p.cluster_bytes, p.cluster_count, p.fat_sectors), (cluster, clusters, fat))

    def test_cluster_size_boundaries(self):
        for size, cluster in [(260 * MIB, 512), (261 * MIB, 4096), (8192 * MIB, 4096),
                              (8193 * MIB, 8192), (16384 * MIB, 8192), (16385 * MIB, 16384)]:
            with self.subTest(size=size):
                self.assertEqual(plan(size + MIB).cluster_bytes, cluster)

    def test_mbr_boot_sector_and_fsinfo(self):
        for sector in (512, 4096):
            with self.subTest(sector=sector):
                p = plan(300 * MIB, sector, [("MSI.ROM", 1000)])
                mbr = region(p, 0, MIB)
                start, count = MIB // sector, 299 * MIB // sector
                entry = b"\x00\xfe\xff\xff\x0c\xfe\xff\xff" + struct.pack("<II", start, count)
                self.assertEqual(mbr[440:444], struct.pack("<I", 0x55667788))
                self.assertEqual(mbr[446:462], entry)
                self.assertEqual(mbr[510:512], b"\x55\xaa")
                self.assertEqual(mbr[:440] + mbr[444:446] + mbr[462:510] + mbr[512:], bytes(MIB - 22))
                boot = region(p, MIB, sector)
                self.assertEqual(boot[:11], b"\xeb\x58\x90MSDOS5.0")
                self.assertEqual(struct.unpack_from("<HBHBHHBHHHII", boot, 11),
                                 (sector, p.cluster_bytes // sector, 32, 2, 0, 0, 0xF8, 0, 63, 255,
                                  start, count))
                self.assertEqual(struct.unpack_from("<IHHIHH", boot, 36), (p.fat_sectors, 0, 0, 2, 1, 6))
                self.assertEqual(boot[52:90], bytes(12) + b"\x80\0\x29\x44\x33\x22\x11BIOS       FAT32   ")
                self.assertEqual(boot[510:512], b"\x55\xaa")
                self.assertEqual(region(p, MIB + 6 * sector, sector), boot)
                info = region(p, MIB + sector, sector)
                self.assertEqual((info[:4], info[484:488]), (b"RRaA", b"rrAa"))
                self.assertEqual(info[508:512], b"\0\0\x55\xaa")
                used = 1 + (1000 + p.cluster_bytes - 1) // p.cluster_bytes
                self.assertEqual(struct.unpack_from("<II", info, 488), (p.cluster_count - used, 2 + used))
                self.assertEqual(region(p, MIB + 7 * sector, sector), info)

    def test_fat_chains_and_zeroed_ends(self):
        p = plan(65 * MIB, files=[("A.BIN", 1500), ("B.BIN", 0), ("C.BIN", 512)])
        fat_len = p.fat_sectors * 512
        first = region(p, MIB + 32 * 512, fat_len)
        self.assertEqual(region(p, MIB + 32 * 512 + fat_len, fat_len), first)
        eoc = 0x0FFFFFFF
        self.assertEqual(struct.unpack_from("<8I", first), (0x0FFFFFF8, eoc, eoc, 4, 5, eoc, eoc, 0))
        self.assertEqual(first[32:], bytes(fat_len - 32))
        self.assertEqual(region(p, 65 * MIB - 33 * 512, 33 * 512), bytes(33 * 512))
        ordered = sorted(p.regions)
        self.assertEqual(ordered, p.regions)
        for (a, data), (b, _) in zip(ordered, ordered[1:], strict=False):
            self.assertLessEqual(a + len(data), b)

    def test_full_volume_has_no_next_free_and_files_win_over_the_zeroed_end(self):
        empty = plan(65 * MIB)
        size = (empty.cluster_count - 1) * 512
        p = plan(65 * MIB, files=[("A.BIN", size)])
        self.assertEqual(struct.unpack_from("<II", region(p, MIB + 512, 512), 488), (0, 0xFFFFFFFF))
        end = p.files[0].offset + size
        for at, data in p.regions:
            self.assertFalse(at < end and at + len(data) > p.files[0].offset)


class RefusalTests(unittest.TestCase):
    def refused(self, text, *args, **kw):
        with self.assertRaisesRegex(ValueError, text):
            plan(*args, **kw)

    def test_refusals(self):
        self.refused("too small", 64 * MIB)
        self.refused("too small", 128 * MIB, 4096)
        self.refused("sectors", 300 * MIB, 2048)
        self.refused("4 GB", 32 * 10**9, files=[("A.BIN", 1 << 32)])
        self.refused("don't fit", 65 * MIB, files=[("A.BIN", 64 * MIB)])
        room = plan(65 * MIB).cluster_count - 1
        self.refused("don't fit", 65 * MIB, files=[("A.BIN", room * 512), ("B.BIN", 1)])
        self.refused("too long", 65 * MIB, files=[("a" * 256, 1)])
        plan(32 * 10**9, files=[("A.BIN", (1 << 32) - 1)])


class NameTests(unittest.TestCase):
    def names(self, *names):
        p = plan(65 * MIB, files=[(n, 1) for n in names])
        shorts, long = [], 0
        for e in root_entries(p)[1:]:
            if e[11] == 0x0F:
                long += 1
            else:
                shorts.append((e[:11].decode("ascii"), long))
                long = 0
        return p, shorts

    def test_label_first_and_plain_name(self):
        p, shorts = self.names("MSI.ROM")
        label = root_entries(p)[0]
        self.assertEqual((label[:11], label[11]), (b"BIOS       ", 0x08))
        self.assertEqual(shorts, [("MSI     ROM", 0)])
        e = root_entries(p)[1]
        stamp = (5 << 11) | (2 << 5) | 15
        date = (46 << 9) | (11 << 5) | 29
        self.assertEqual(struct.unpack_from("<BBBHHHHHHHI", e, 11),
                         (0x20, 0, 0, stamp, date, date, 0, stamp, date, 3, 1))

    def test_lower_case_extension_needs_a_long_name(self):
        _, shorts = self.names("GIGABYTE.bin")
        self.assertEqual(shorts, [("GIGABY~1BIN", 1)])

    def test_long_name_entries(self):
        name = "a" * 36 + ".rom"
        p, shorts = self.names(name)
        self.assertEqual(shorts, [("AAAAAA~1ROM", 4)])
        entries = root_entries(p)[1:]
        self.assertEqual([e[0] for e in entries[:4]], [0x44, 3, 2, 1])
        total = 0
        for c in entries[4][:11]:
            total = (((total & 1) << 7) + (total >> 1) + c) & 0xFF
        self.assertEqual({e[13] for e in entries[:4]}, {total})
        units = b"".join(e[1:11] + e[14:26] + e[28:32] for e in reversed(entries[:4]))
        self.assertEqual(units, (name + "\0").encode("utf-16-le") + b"\xff" * 22)

    def test_same_first_six_characters_and_taken_aliases(self):
        _, shorts = self.names("firmware one.bin", "firmware two.bin", "FIRMWA~3.BIN", "firmware 3.bin")
        self.assertEqual([s for s, _ in shorts],
                         ["FIRMWA~1BIN", "FIRMWA~2BIN", "FIRMWA~3BIN", "FIRMWA~4BIN"])

    def test_a_short_alias_never_matches_another_files_name(self):
        _, shorts = self.names("abcdef~1.rom", "abcdefgh.rom")
        self.assertEqual([s for s, _ in shorts], ["ABCDEF~2ROM", "ABCDEF~3ROM"])

    def test_ten_aliases_shorten_the_base(self):
        _, shorts = self.names(*[f"firmware {i}.bin" for i in range(10)])
        self.assertEqual(shorts[-1][0], "FIRMW~10BIN")

    def test_forbidden_characters(self):
        p, shorts = self.names('a"*/:<>?\\|\x01z.rom', "...")
        self.assertEqual([f.name for f in p.files], ["a__________z.rom", "_"])
        self.assertEqual(shorts[0][0], "A_____~1ROM")

    def test_duplicate_is_skipped(self):
        p = plan(65 * MIB, files=[("MSI.ROM", 1), ("msi.rom", 2), ("B.BIN", 3)])
        self.assertEqual([(f.source, f.name) for f in p.files], [(0, "MSI.ROM"), (2, "B.BIN")])
        self.assertEqual(p.skipped, ["msi.rom"])

    def test_root_directory_grows(self):
        p = plan(65 * MIB, files=[(f"F{i}.BIN", 1) for i in range(40)])
        self.assertEqual(p.root_bytes, 3 * 512)
        self.assertEqual(p.files[0].offset, p.root_offset + p.root_bytes)


class GoldenTests(unittest.TestCase):
    def test_golden(self):
        cases = json.loads(GOLDEN.read_text())["cases"]
        self.assertEqual(len(cases), 3)
        for c in cases:
            with self.subTest(c["name"]):
                p = fat32.plan(c["drive_bytes"], c["sector"], [tuple(f) for f in c["files"]],
                               c["volume_id"], c["disk_id"], datetime.fromisoformat(c["now"]))
                h = hashlib.sha256()
                for _, data in p.regions:
                    h.update(data)
                self.assertEqual(h.hexdigest(), c["regions_sha256"])


class ImageTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)

    def disk(self, sector=512, mib=300):
        d = FileDisk(self.dir / f"d{sector}.img", mib * MIB // sector, sector)
        self.addCleanup(d.close)
        return d

    def make(self, dev, path, name=None, **kw):
        files, sources = fat32.sources_for(path, name)
        p = plan(dev.block_count * dev.block_size, dev.block_size, files)
        logs = []
        fat32.write(dev, p, sources, log=logs.append, **kw)
        return p, logs

    def fsck(self, dev, p):
        if not FSCK:
            self.skipTest("fsck.fat is not installed")
        part = self.dir / "part.img"
        with open(dev.name, "rb") as src, open(part, "wb") as out:
            src.seek(p.partition_offset)
            for at in range(0, p.partition_bytes, MIB):
                piece = src.read(min(MIB, p.partition_bytes - at))
                if piece.count(0) != len(piece):
                    out.seek(at)
                    out.write(piece)
            out.truncate(p.partition_bytes)
        r = subprocess.run([FSCK, "-n", part], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotRegex(r.stdout, "(?i)differ|dirty|wrong|bad|invalid|reclaim|orphan")

    def bios(self, name="board.cap", size=3 * MIB + 77):
        path = self.dir / name
        path.write_bytes(os.urandom(size))
        return path

    def test_single_file(self):
        for sector in (512, 4096):
            with self.subTest(sector=sector):
                dev, src = self.disk(sector), self.bios()
                # old data where the drive must be cleared
                dev.write(1, b"\xaa" * (MIB - sector))
                dev.write(dev.block_count - 33, b"\xaa" * (33 * sector))
                stages = []
                p, _ = self.make(dev, src, "GIGABYTE.bin", stage=lambda *a, to=stages: to.append(a))
                [entry] = fat32.read_volume(dev)
                self.assertEqual((entry.name, entry.data), ("GIGABYTE.bin", src.read_bytes()))
                self.assertEqual(dev.read(1, MIB // sector - 1), bytes(MIB - sector))
                self.assertEqual(dev.read(dev.block_count - 33, 33), bytes(33 * sector))
                for name in ("write", "check"):
                    done, total = [(d, t) for n, d, t in stages if n == name][-1]
                    self.assertEqual(done, total)
                self.fsck(dev, p)

    def test_zip_is_flattened(self):
        path = self.dir / "maker.download"  # known by content, not by name
        data = {"folder/GIGABYTE.bin": os.urandom(2 * MIB), "folder/deep/Read me first.txt": b"hi" * 999,
                "empty.txt": b"", "other/gigabyte.BIN": b"second", "BIOS": b"label clash"}
        with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("folder/", b"")
            for name, body in data.items():
                z.writestr(name, body)
        dev = self.disk()
        p, logs = self.make(dev, path)
        got = {e.name: e.data for e in fat32.read_volume(dev)}
        want = {n.rsplit("/", 1)[-1]: b for n, b in data.items() if n != "other/gigabyte.BIN"}
        self.assertEqual(got, want)
        self.assertTrue(any("gigabyte.BIN" in line for line in logs))
        self.fsck(dev, p)

    def test_many_files_and_names(self):
        path = self.dir / "many.zip"
        with zipfile.ZipFile(path, "w") as z:
            for i in range(40):
                z.writestr(f"firmware part {i} ü 😀.bin", bytes([i]) * i * 100)
        dev = self.disk(mib=65)
        p, _ = self.make(dev, path)
        got = [(e.name, e.data) for e in fat32.read_volume(dev)]
        self.assertEqual(got, [(f"firmware part {i} ü 😀.bin", bytes([i]) * i * 100) for i in range(40)])
        self.fsck(dev, p)

    def test_too_big_is_refused_before_the_drive_changes(self):
        dev = self.disk(mib=65)
        dev.write(0, b"\xaa" * 512)
        before = Path(dev.name).read_bytes()
        with self.assertRaisesRegex(ValueError, "don't fit"):
            self.make(dev, self.bios(size=65 * MIB))
        self.assertEqual(Path(dev.name).read_bytes(), before)

    def test_empty_zip_is_refused(self):
        path = self.dir / "e.zip"
        with zipfile.ZipFile(path, "w") as z:
            z.writestr("folder/x/", b"")
            z.writestr("y", b"")
        self.assertEqual(fat32.sources_for(path)[0], [("y", 0)])
        with zipfile.ZipFile(path, "w") as z:
            z.writestr("folder/", b"")
        with self.assertRaisesRegex(ValueError, "no files"):
            fat32.sources_for(path)

    def test_a_file_that_changed_size_is_an_error(self):
        for change in (-1, 1):
            with self.subTest(change=change):
                dev, src = self.disk(mib=65), self.bios(size=1000)
                files, sources = fat32.sources_for(src)
                p = plan(65 * MIB, files=files)
                src.write_bytes(bytes(1000 + change))
                before = Path(dev.name).read_bytes()
                with self.assertRaisesRegex(OSError, "changed size"):
                    fat32.write(dev, p, sources)
                self.assertEqual(Path(dev.name).read_bytes(), before)

    def test_a_damaged_zip_is_a_plain_error(self):
        path = self.dir / "bad.zip"
        with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("a.rom", b"abc" * 1000)
        raw = bytearray(path.read_bytes())
        raw[35] ^= 0xFF  # the first byte of the packed data
        path.write_bytes(raw)
        dev = self.disk(mib=65)
        dev.write(0, b"\xaa" * 512)
        before = Path(dev.name).read_bytes()
        with self.assertRaisesRegex(OSError, "damaged"):
            self.make(dev, path)
        self.assertEqual(Path(dev.name).read_bytes(), before)  # found before anything was erased

    def test_a_zip_that_lies_about_a_size_leaves_the_drive_alone(self):
        path = self.dir / "short.zip"
        with zipfile.ZipFile(path, "w") as z:  # stored, so the bytes sit in the zip as they are
            z.writestr("a.rom", b"abc" * 1000)
        files, sources = fat32.sources_for(path)
        dev = self.disk(mib=65)
        dev.write(0, b"\xaa" * 512)
        before = Path(dev.name).read_bytes()
        p = plan(65 * MIB, files=[("a.rom", 3001)])  # one byte more than the zip really holds
        with self.assertRaises(OSError):
            fat32.write(dev, p, sources)
        self.assertEqual(Path(dev.name).read_bytes(), before)

    def test_zip_names_cannot_leave_the_top_folder(self):
        path = self.dir / "tricks.zip"
        with zipfile.ZipFile(path, "w") as z:
            for name in ("../up.rom", "/abs.rom", "a\\..\\back.rom", "x/.."):
                z.writestr(name, name.encode())
        dev = self.disk(mib=65)
        p, _ = self.make(dev, path)
        got = sorted(e.name for e in fat32.read_volume(dev))
        self.assertEqual(got, ["_", "abs.rom", "back.rom", "up.rom"])
        self.fsck(dev, p)

    def test_names_that_fill_their_long_name_entries_exactly(self):
        names = ["a" * 9 + ".rom", "b" * 22 + ".rom", "c" * 35 + ".rom"]  # 13, 26 and 39 characters
        path = self.dir / "exact.zip"
        with zipfile.ZipFile(path, "w") as z:
            for name in names:
                z.writestr(name, name.encode())
        dev = self.disk(mib=65)
        p, _ = self.make(dev, path)
        got = [(e.name, e.data) for e in fat32.read_volume(dev)]
        self.assertEqual(got, [(n, n.encode()) for n in names])
        self.fsck(dev, p)

    def test_cancel(self):
        stop = threading.Event()
        stop.set()
        with self.assertRaises(Cancelled):
            self.make(self.disk(mib=65), self.bios(), cancel=stop)

    def test_plan_for_another_drive_is_refused(self):
        with self.assertRaisesRegex(ValueError, "different drive"):
            fat32.write(self.disk(mib=65), plan(300 * MIB), [])

    def test_read_back_catches_a_bad_drive(self):
        class Forgets(FileDisk):
            bad = 0

            def write(self, lba, data):
                if lba == self.bad:
                    data = bytes(len(data))
                super().write(lba, data)

        src = self.bios(size=5000)
        files, sources = fat32.sources_for(src)
        p = plan(65 * MIB, files=files)
        for offset in (MIB, p.files[0].offset):
            dev = Forgets(self.dir / "bad.img", 65 * 2048)
            self.addCleanup(dev.close)
            dev.bad = offset // 512
            with self.assertRaisesRegex(OSError, "didn't keep"):
                fat32.write(dev, p, sources)
            fat32.write(dev, p, sources, verify=False)


if __name__ == "__main__":
    unittest.main()
