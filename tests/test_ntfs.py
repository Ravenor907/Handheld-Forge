"""NTFS drives: layout, names, folder index, writing and reading back (ntfs-spec.md).

`python tests/test_ntfs.py images DIR` writes the images that tests/ntfs_tools_check.sh checks."""

import hashlib
import json
import os
import struct
import sys
import tempfile
import threading
import unittest
import zipfile
from datetime import datetime
from pathlib import Path

from handheld_forge import exfat, ntfs
from handheld_forge.blockdev import FileDisk
from handheld_forge.rawwrite import Cancelled

MIB = 1 << 20
GB = 10**9
NOW = datetime(2026, 11, 29, 9, 55, 12)
GOLDEN = Path(__file__).with_name("ntfs_golden.json")
# $UpCase as mkntfs writes it (Windows' table)
UPCASE_SHA256 = "41c26bc7a12bdaeb26025c93118697c7e3ef81ee048b00fe5cce2a472e0e0742"


def plan(drive, sector=512, files=(), volume_id=0x1122334455667788, now=NOW):
    return ntfs.plan(drive, sector, list(files), volume_id, now)


def small_files(n=300):
    stems = ("file", "File", "_data", "Zeta", "ärger", "[x]", "a b", "über", "~tmp")
    return [(f"{stems[i % len(stems)]} {i:03d}.bin", i % 7 * 1000) for i in range(n)]


def region(p, offset, length):
    for at, data in p.regions:
        if at <= offset and offset + length <= at + len(data):
            return data[offset - at : offset - at + length]
    raise AssertionError(f"nothing planned at {offset}")


def body(name, size):
    seed = hashlib.sha256(name.encode()).digest()
    return (seed * (size // len(seed) + 1))[:size]


def golden_cases():
    return json.loads(GOLDEN.read_text())["cases"]


def golden_plan(c):
    return ntfs.plan(c["drive_bytes"], c["sector"], [tuple(f) for f in c["files"]], c["volume_id"],
                     datetime.fromisoformat(c["now"]))


def write_image(path, drive_bytes, sector, files, volume_id, now):
    """An image file with the plan written to it; also `<path>.sha256` listing each file."""
    p = ntfs.plan(drive_bytes, sector, [(n, len(b)) for n, b in files], volume_id, now)
    Path(path).unlink(missing_ok=True)
    with FileDisk(path, drive_bytes // sector, sector) as dev:
        sources = [lambda b=b: __import__("io").BytesIO(b) for _, b in files]
        ntfs.write(dev, p, sources, log=lambda *_: None)
    lines = [f"{hashlib.sha256(files[f.source][1]).hexdigest()}  {f.name}\n" for f in p.files]
    Path(f"{path}.sha256").write_text("".join(lines), encoding="utf-8")
    return p


def check_layout(test, p):
    """What every plan must hold, whatever its size."""
    for (a, data), (b, _) in zip(p.regions, p.regions[1:], strict=False):
        test.assertLessEqual(a + len(data), b)
    for at, data in p.regions:
        test.assertEqual((at % p.sector, len(data) % p.sector), (0, 0))
    last_at, last = p.regions[-1]
    test.assertLessEqual(last_at + len(last), p.drive_bytes)
    end = p.partition_offset + p.cluster_count * p.cluster_bytes
    used = []
    for f in p.files:
        if not f.size:
            test.assertEqual(f.offset, 0)
            continue
        test.assertEqual((f.offset - p.partition_offset) % p.cluster_bytes, 0)
        test.assertGreaterEqual(f.offset, p.partition_offset)
        test.assertLessEqual(f.offset + f.size, end)
        stop = f.offset + -(-f.size // p.cluster_bytes) * p.cluster_bytes
        used.append((f.offset, stop))
        for at, data in p.regions:
            test.assertFalse(at < stop and at + len(data) > f.offset, f.name)
    used.sort()
    for (_, stop), (start, _) in zip(used, used[1:], strict=False):
        test.assertLessEqual(stop, start)


class GeometryTests(unittest.TestCase):
    SIZES = [64 * MIB, GB, 64 * GB, 2 << 40]

    def test_plans(self):
        for drive in self.SIZES:
            for files in ([], [("one.bin", 5000)], small_files()):
                with self.subTest(drive=drive, files=len(files)):
                    p = plan(drive, files=files)
                    self.assertEqual(p.partition_offset, MIB)
                    self.assertEqual(p.partition_offset + p.partition_bytes, drive // 4096 * 4096)
                    self.assertEqual(p.cluster_bytes, 4096)
                    self.assertEqual(p.record_bytes, 1024)
                    self.assertEqual(p.cluster_count, p.partition_bytes // 4096 - 1)
                    self.assertEqual(len(p.files), len(files))
                    check_layout(self, p)

    def test_bytes_written_stay_small(self):
        for drive in (64 * MIB, GB, 64 * GB, 2 * 10**12, 2 << 40):
            with self.subTest(drive=drive):
                p = plan(drive, files=small_files())
                total = sum(len(d) for _, d in p.regions)
                bitmap = p.cluster_count // 8
                self.assertLess(total - bitmap, 8 * MIB)
                if drive <= 2 * 10**12:  # at 2 TiB the cluster bitmap alone is 64 MiB
                    self.assertLess(total, 64 * MIB)

    def test_mbr_and_boot_sectors(self):
        for sector in (512, 4096):
            with self.subTest(sector=sector):
                drive = 300 * MIB + 3 * sector
                p = plan(drive, sector)
                start, count = MIB // sector, p.partition_bytes // sector
                mbr = region(p, 0, MIB)
                entry = b"\x00\xfe\xff\xff\x07\xfe\xff\xff" + struct.pack("<II", start, count)
                self.assertEqual(mbr[440:444], struct.pack("<I", 0x55667788 ^ 0x11223344))
                self.assertEqual(mbr[446:462], entry)
                self.assertEqual(mbr[510:512], b"\x55\xaa")
                self.assertEqual(mbr[:440] + mbr[444:446] + mbr[462:510] + mbr[512:], bytes(MIB - 22))
                boot = region(p, MIB, sector)
                self.assertEqual(boot[:11], b"\xeb\x52\x90NTFS    ")
                self.assertEqual(struct.unpack_from("<HB", boot, 11), (sector, 4096 // sector))
                self.assertEqual(boot[21], 0xF8)
                self.assertEqual(struct.unpack_from("<HHI", boot, 24), (63, 255, start))
                self.assertEqual(struct.unpack_from("<Q", boot, 40)[0], count - 1)
                self.assertEqual(struct.unpack_from("<Q", boot, 48)[0], 4 + 0)
                self.assertEqual(boot[64], 0xF6 if sector == 512 else 1)
                self.assertEqual(boot[68], 1)
                self.assertEqual(struct.unpack_from("<Q", boot, 72)[0], 0x1122334455667788)
                self.assertEqual(boot[510:512], b"\x55\xaa")
                last = MIB + p.partition_bytes - sector
                self.assertEqual(region(p, last, sector), boot)

    def test_4096_byte_sectors(self):
        p = plan(32 * GB, 4096, small_files(40))
        self.assertEqual((p.record_bytes, p.cluster_bytes), (4096, 4096))
        check_layout(self, p)

    def test_the_mirror_matches_the_first_four_records(self):
        for sector in (512, 4096):
            p = plan(100 * MIB, sector, [("a", 1)])
            size = 4 * p.record_bytes
            mirror = struct.unpack_from("<Q", region(p, MIB, sector), 56)[0]
            self.assertEqual(region(p, MIB + mirror * 4096, size), region(p, p.mft_offset, size))

    def test_security_hash(self):
        sd = ntfs.security_descriptor(ntfs.ADMINS, [(ntfs.SYSTEM, 0x120089, 0), (ntfs.ADMINS, 0x120089, 0)])
        self.assertEqual(ntfs.security_hash(sd), 0xF80312F0)  # what mkntfs stores for the same one


def record(p, n):
    """MFT record n of a plan, with the fixup undone."""
    raw = region(p, p.mft_offset + n * p.record_bytes, p.record_bytes)
    return raw, ntfs._unfix(raw, b"FILE")


class WindowsTests(unittest.TestCase):
    def test_mft_bitmap_leaves_16_to_23_clear_and_empty_as_mkntfs(self):
        for sector in (512, 4096):
            p = plan(64 * MIB, sector, [("a", 1)])
            rec = record(p, 0)[1]
            attr = ntfs._attributes(rec)[ntfs.BITMAP_ATTR, ""]
            bits = region(p, p.partition_offset + ntfs._first_lcn(attr) * 4096, 4096)
            used = [n for n in range(p.mft_records) if bits[n // 8] >> n % 8 & 1]
            self.assertEqual(used, list(range(16)) + list(range(24, 28)))
            for n in range(16, 24):
                raw, fixed = record(p, n)
                self.assertEqual(raw[:4], b"FILE")
                self.assertEqual(raw[510:512], b"\x01\x00")
                self.assertEqual(struct.unpack_from("<H", fixed, 22)[0], 0)  # not in use
                self.assertEqual(struct.unpack_from("<I", fixed, 44)[0], n)
                first = struct.unpack_from("<H", fixed, 20)[0]
                self.assertEqual(fixed[first : first + 4], b"\xff" * 4)  # no attributes

    def test_badclus_bad_stream_as_mkntfs(self):
        p = plan(64 * MIB)
        a = ntfs._attributes(record(p, 8)[1])[ntfs.DATA, "$Bad"]
        size = p.cluster_count * 4096
        self.assertEqual(len(a), 80)
        self.assertEqual(struct.unpack_from("<H", a, 12)[0], 0)  # flags: mkntfs sets no sparse flag
        self.assertEqual(struct.unpack_from("<QQ", a, 16), (0, p.cluster_count - 1))
        self.assertEqual(struct.unpack_from("<HH", a, 32), (72, 0))  # runs offset, compression unit
        self.assertEqual(struct.unpack_from("<QQQ", a, 40), (size, size, 0))

    def test_upcase_is_the_windows_table(self):
        p = plan(64 * MIB)
        attr = ntfs._attributes(record(p, 10)[1])[ntfs.DATA, ""]
        data = region(p, p.partition_offset + ntfs._first_lcn(attr) * 4096, 131072)
        self.assertEqual(hashlib.sha256(data).hexdigest(), UPCASE_SHA256)
        spec = (GOLDEN.parent.parent / "docs/designs/briefs/ntfs-spec.md").read_text(encoding="utf-8")
        self.assertIn(UPCASE_SHA256, spec)
        packed = (Path(ntfs.__file__).with_name("ntfs_upcase.bin")).read_bytes()
        self.assertIn(hashlib.sha256(packed).hexdigest(), spec)

    def test_two_tib_is_the_limit_at_any_sector_size(self):
        limit = 1 << 41
        for sector in (512, 4096):
            with self.subTest(sector=sector):
                with self.assertRaisesRegex(ValueError, exfat.TOO_BIG):
                    plan(limit + sector, sector)
                for drive in (limit - sector, limit):
                    check_layout(self, plan(drive, sector))


class RefusalTests(unittest.TestCase):
    def refused(self, text, *args, **kw):
        with self.assertRaisesRegex(ValueError, text):
            plan(*args, **kw)

    def test_refusals(self):
        self.refused("This drive is too small", 64 * MIB - 512)
        self.refused("This drive is too small", 32 * MIB, 4096)
        self.refused(exfat.TOO_BIG, (exfat.MBR_MAX_SECTORS + 1) * 512)
        self.refused("sectors", 300 * MIB, 2048)
        self.refused("don't fit", 64 * MIB, files=[("A.BIN", 64 * MIB)])
        self.refused("too long", 64 * MIB, files=[("a" * 256, 1)])
        plan(exfat.MBR_MAX_SECTORS * 512)
        plan(64 * MIB, files=[("a" * 255, 1)])
        plan(8 * GB, files=[("A.BIN", 5 * GB)])

    def test_the_last_cluster_can_be_filled(self):
        low, high = 0, 64 * MIB // 4096
        while low < high:  # the largest one file that fits
            mid = (low + high + 1) // 2
            try:
                plan(64 * MIB, files=[("A.BIN", mid * 4096)])
                low = mid
            except ValueError:
                high = mid - 1
        p = plan(64 * MIB, files=[("A.BIN", low * 4096)])
        self.assertEqual(p.files[0].offset + low * 4096, MIB + p.cluster_count * 4096)
        check_layout(self, p)


class NameTests(unittest.TestCase):
    def test_duplicates_and_forbidden_characters_as_on_fat32(self):
        p = plan(64 * MIB, files=[("MSI.ROM", 1), ("msi.rom", 2), ('a:b?.rom', 3), ("...", 4)])
        self.assertEqual([(f.source, f.name) for f in p.files], [(0, "MSI.ROM"), (2, "a_b_.rom"), (3, "_")])
        self.assertEqual(p.skipped, ["msi.rom"])

    def test_a_system_files_name_is_left_out(self):
        p = plan(64 * MIB, files=[("$mft", 1), ("$Extend", 1), ("ok", 1)])
        self.assertEqual([f.name for f in p.files], ["ok"])
        self.assertEqual(p.skipped, ["$mft", "$Extend"])


    def test_windows_reserved_names_are_left_out(self):
        bad = ["CON", "prn", "Aux.rom", "nul.tar.gz", "COM1", "com9.bin", "LPT1.txt", "lpt9", "CON .txt"]
        good = ["CONSOLE", "COM0", "COM10", "LPT", "a.con", "xNUL", " CON"]
        p = plan(64 * MIB, files=[(n, 1) for n in bad + good])
        self.assertEqual([f.name for f in p.files], good)
        self.assertEqual(p.skipped, bad)

    def test_the_log_says_why_a_name_was_left_out(self):
        with tempfile.TemporaryDirectory() as tmp, FileDisk(Path(tmp) / "d.img", 64 * 2048) as dev:
            lines = []
            p = plan(64 * MIB, files=[("CON", 0), ("a", 0), ("A", 0)])
            sources = [lambda: __import__("io").BytesIO(b"")] * 3
            ntfs.write(dev, p, sources, log=lines.append)
        self.assertIn("Left out CON: Windows keeps that name for itself", lines)
        self.assertIn("Left out A: another file already has that name", lines)


class GoldenTests(unittest.TestCase):
    def test_golden(self):
        cases = golden_cases()
        self.assertEqual(len(cases), 4)
        for c in cases:
            with self.subTest(c["name"]):
                h = hashlib.sha256()
                p = golden_plan(c)
                self.assertEqual([[f.name, f.size, f.offset] for f in p.files], c["placed"])
                self.assertEqual(p.skipped, c["skipped"])
                for _, data in p.regions:
                    h.update(data)
                self.assertEqual(h.hexdigest(), c["regions_sha256"])


class ImageTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)

    def disk(self, sector=512, size=64 * MIB):
        d = FileDisk(self.dir / f"d{sector}.img", size // sector, sector)
        self.addCleanup(d.close)
        return d

    def zip(self, files):
        path = self.dir / "maker.download"
        with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
            for name, size in files:
                z.writestr(name, body(name, size))
        return path

    def make(self, dev, path, **kw):
        files, sources = ntfs.fat32.sources_for(path)
        p = plan(dev.block_count * dev.block_size, dev.block_size, files)
        ntfs.write(dev, p, sources, log=lambda *_: None, **kw)
        return p

    def listed(self, dev):
        bs = dev.block_size
        out = {}
        for e in ntfs.read_volume(dev):
            data = dev.read(e.offset // bs, -(-e.size // bs))[: e.size] if e.size else b""
            self.assertNotIn(e.name, out)
            out[e.name] = data
        return out

    def check(self, sector, size, files):
        dev = self.disk(sector, size)
        dev.write(0, b"\xaa" * MIB)
        dev.write(dev.block_count - 33, b"\xaa" * (33 * sector))
        if files:
            stages = []
            p = self.make(dev, self.zip(files), stage=lambda *a: stages.append(a))
            for name in ("write", "check"):
                done, total = [(d, t) for n, d, t in stages if n == name][-1]
                self.assertEqual(done, total)
        else:
            p = plan(size, sector)
            ntfs.write(dev, p, [], log=lambda *_: None)
        self.assertEqual(dev.read(1, MIB // sector - 1), bytes(MIB - sector))
        self.assertEqual(self.listed(dev), {n: body(n, s) for n, s in files})
        names = [e.name for e in ntfs.read_volume(dev)]
        self.assertEqual(names, sorted(names, key=ntfs.collation_key))
        return p

    def test_no_file(self):
        for size in (64 * MIB, GB // 512 * 512):
            with self.subTest(size=size):
                self.check(512, size, [])

    def test_one_file(self):
        for sector in (512, 4096):
            with self.subTest(sector=sector):
                self.check(sector, 64 * MIB, [("GIGABYTE.bin", 3 * MIB + 77)])

    def test_300_files_use_index_blocks(self):
        for sector, size in ((512, 64 * MIB), (4096, 100 * MIB), (512, GB // 4096 * 4096)):
            with self.subTest(sector=sector, size=size):
                p = self.check(sector, size, small_files())
                self.assertTrue(any(d.startswith(b"INDX") for _, d in p.regions))

    def test_deep_index_with_long_names(self):
        # six names to a block, so the index needs several levels
        files = [(f"{i:04d}" + "n" * 240, 0) for i in range(300)]
        self.check(512, 64 * MIB, files)

    def test_every_count_around_the_first_split(self):
        for n in range(1, 40):
            with self.subTest(n=n):
                self.check(512, 64 * MIB, [(f"f{i:02d}", 1) for i in range(n)])

    def test_too_big_is_refused_before_the_drive_changes(self):
        dev = self.disk()
        dev.write(0, b"\xaa" * 512)
        before = Path(dev.name).read_bytes()
        path = self.dir / "big.bin"
        path.write_bytes(bytes(64 * MIB))
        with self.assertRaisesRegex(ValueError, "don't fit"):
            self.make(dev, path)
        self.assertEqual(Path(dev.name).read_bytes(), before)

    def test_cancel_and_wrong_drive(self):
        stop = threading.Event()
        stop.set()
        with self.assertRaises(Cancelled):
            self.make(self.disk(), self.zip([("a", 1)]), cancel=stop)
        with self.assertRaisesRegex(ValueError, "different drive"):
            ntfs.write(self.disk(), plan(300 * MIB), [])

    def test_read_back_catches_a_bad_drive(self):
        class Forgets(FileDisk):
            bad = 0

            def write(self, lba, data):
                if lba == self.bad:
                    data = bytes(len(data))
                super().write(lba, data)

        src = self.dir / "a.bin"
        src.write_bytes(os.urandom(5000))
        files, sources = ntfs.fat32.sources_for(src)
        p = plan(64 * MIB, files=files)
        for offset in (MIB, p.files[0].offset):
            dev = Forgets(self.dir / "bad.img", 64 * 2048)
            self.addCleanup(dev.close)
            dev.bad = offset // 512
            with self.assertRaisesRegex(OSError, "didn't keep"):
                ntfs.write(dev, p, sources, log=lambda *_: None)


def make_images(folder):
    """The golden volumes with real file bytes, and a 4 GB one with one 100 MB file."""
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    cases = golden_cases()
    for n, c in enumerate(cases, 1):
        files = [(name, body(name, size)) for name, size in c["files"]]
        write_image(folder / f"golden{n}.img", c["drive_bytes"], c["sector"], files, c["volume_id"],
                    datetime.fromisoformat(c["now"]))
    write_image(folder / "big.img", 4 * GB, 512, [("hundred.bin", body("hundred.bin", 100 * 10**6))],
                7, NOW)
    write_image(folder / "sector4k.img", GB // 4096 * 4096, 4096,
                [(name, body(name, size)) for name, size in small_files(60)], 9, NOW)


if __name__ == "__main__":
    if sys.argv[1:2] == ["images"]:
        make_images(sys.argv[2])
    else:
        unittest.main()
