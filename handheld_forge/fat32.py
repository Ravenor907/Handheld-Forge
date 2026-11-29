"""The BIOS update drive: one FAT32 partition under 32 GB, the rest of the drive left alone, with
the BIOS files already on it. The phone app writes the same bytes: change docs/designs/briefs/
fat32-spec.md, tests/fat32_golden.json and both apps together.

plan() is pure (no reading or writing), write() puts a plan on a drive and reads it back."""

from __future__ import annotations

import hashlib
import struct
import zipfile
import zlib
from contextlib import closing
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path

from .blockdev import CHUNK, cancelled

MIB = 1 << 20
MAX_END = 30517 * MIB  # under 32 GB, counted either way
MIN_PARTITION = 64 * MIB
MIN_CLUSTERS = 65525  # fewer than this and it would be read as FAT16
RESERVED = 32  # sectors
TAIL = 33  # sectors at the drive's end, where an old GPT keeps its copy
EOC = 0x0FFFFFFF
LABEL = b"BIOS       "
TOO_SMALL = "This drive is too small"
NO_FIT = "These files don't fit on the drive."
BAD_DRIVE = "The drive didn't keep what was written. It may be failing; try another drive."
FORBIDDEN = '"*/:<>?\\|'
SHORT_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!#$%&'()-@^_`{}~"
LFN_AT = (1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)


@dataclass(frozen=True)
class Placed:
    source: int  # index in the list given to plan()
    name: str  # name on the drive
    size: int
    offset: int  # byte offset of its data on the drive (0 for an empty file)


@dataclass(frozen=True)
class Plan:
    drive_bytes: int
    sector: int
    partition_offset: int
    partition_bytes: int
    cluster_bytes: int
    cluster_count: int
    fat_sectors: int
    root_offset: int
    root_bytes: int
    regions: list[tuple[int, bytes]]  # everything but file data, in offset order, no overlaps
    files: list[Placed]
    skipped: list[str]  # names left out because an earlier file has the same one
    inputs: int


# ---------------------------------------------------------------- names


def _clean(name: str) -> str:
    out = "".join(
        "_" if c in FORBIDDEN or ord(c) < 32 or 127 <= ord(c) < 160 or 0xD800 <= ord(c) < 0xE000 else c
        for c in name
    )
    return out.rstrip(". ") or "_"  # Windows drops trailing dots and spaces; "." and ".." are taken


def _key(name: str) -> str:
    """For comparing without case, one character at a time (as Kotlin does)."""
    return "".join(c.upper() if len(c.upper()) == 1 else c for c in name)


def _plain(name: str) -> bytes | None:
    """The 11-byte entry name if `name` is already a valid upper-case 8.3 name."""
    base, dot, ext = name.partition(".")
    if not 1 <= len(base) <= 8 or len(ext) > 3 or (dot and not ext):
        return None
    if any(c not in SHORT_CHARS for c in base + ext):
        return None
    return (base.ljust(8) + ext.ljust(3)).encode("ascii")


def _alias(name: str, used: set[bytes]) -> bytes:
    def strip(part: str) -> str:
        # ASCII only is upper-cased, so Python and Kotlin agree.
        return "".join(c.upper() if "a" <= c <= "z" else c for c in part
                       if c in SHORT_CHARS or "a" <= c <= "z")

    name = name.lstrip(". ")
    base, dot, ext = name.rpartition(".")
    if not dot:
        base, ext = ext, ""
    base, ext = strip(base) or "_", strip(ext)[:3]
    n = 1
    while True:
        tail = f"~{n}"
        short = (base[: min(6, 8 - len(tail))] + tail).ljust(8) + ext.ljust(3)
        if short.encode("ascii") not in used:
            return short.encode("ascii")
        n += 1


def _long_entries(name: str, short: bytes) -> bytes:
    total = 0
    for c in short:
        total = (((total & 1) << 7) + (total >> 1) + c) & 0xFF
    units = name.encode("utf-16-le")
    if len(units) % 26:
        units = (units + b"\0\0").ljust((len(units) // 26 + 1) * 26, b"\xff")
    count = len(units) // 26
    out = bytearray()
    for i in range(count, 0, -1):
        e = bytearray(32)
        e[0] = i | (0x40 if i == count else 0)
        e[11] = 0x0F
        e[13] = total
        for k, at in enumerate(LFN_AT):
            e[at : at + 2] = units[(i - 1) * 26 + k * 2 : (i - 1) * 26 + k * 2 + 2]
        out += e
    return bytes(out)


# ---------------------------------------------------------------- plan


def _cluster_bytes(partition: int, sector: int) -> int:
    if partition <= 260 * MIB:
        size = 512
    elif partition <= 8192 * MIB:
        size = 4096
    elif partition <= 16384 * MIB:
        size = 8192
    else:
        size = 16384
    return max(size, sector)


def _geometry(drive_bytes: int, sector: int) -> tuple[int, int, int, int]:
    """(partition bytes, cluster bytes, FAT sectors, cluster count)"""
    if sector not in (512, 4096):
        raise ValueError(f"This drive uses {sector}-byte sectors, which this app can't set up.")
    partition = min(drive_bytes, MAX_END) // MIB * MIB - MIB
    if partition < MIN_PARTITION:
        raise ValueError(TOO_SMALL)
    cluster = _cluster_bytes(partition, sector)
    total, spc = partition // sector, cluster // sector

    def clusters(f: int) -> int:
        return (total - RESERVED - 2 * f) // spc

    low, high = 1, total // 4  # the smallest FAT that has an entry for every cluster
    while low < high:
        mid = (low + high) // 2
        if mid * sector // 4 >= clusters(mid) + 2:
            high = mid
        else:
            low = mid + 1
    if clusters(low) < MIN_CLUSTERS:
        raise ValueError(TOO_SMALL)
    return partition, cluster, low, clusters(low)


def plan(drive_bytes: int, sector: int, files: list[tuple[str, int]], volume_id: int,
         disk_id: int, now: datetime) -> Plan:
    """Where every byte goes. `files` are (name, size); `now` is local time."""
    partition, cluster, fat_sectors, count = _geometry(drive_bytes, sector)

    kept: list[tuple[int, str, int]] = []
    skipped: list[str] = []
    seen: set[str] = set()
    for i, (name, size) in enumerate(files):
        name = _clean(name)
        if _key(name) in seen:
            skipped.append(name)
            continue
        if len(name.encode("utf-16-le")) > 255 * 2:
            raise ValueError(f"The name {name[:40]}... is too long.")
        if size >= 1 << 32:
            raise ValueError(f"{name} is 4 GB or more, which FAT32 can't hold.")
        seen.add(_key(name))
        kept.append((i, name, size))

    # Names that read as 8.3 are taken first, so no made-up short name can land on one of them.
    used = {s for s in (_plain(_key(name)) for _, name, _ in kept) if s}
    names: list[tuple[bytes, bytes]] = []  # (long-name entries, short name)
    for _, name, _ in kept:
        short, long = _plain(name), b""
        if short is None:
            short = _alias(name, used)
            used.add(short)
            long = _long_entries(name, short)
        names.append((long, short))
    entries = 1 + sum(len(long) // 32 + 1 for long, _ in names)
    if entries > 65536:
        raise ValueError(NO_FIT)
    root_clusters = (entries * 32 + cluster - 1) // cluster
    need = [(size + cluster - 1) // cluster for _, _, size in kept]
    taken = root_clusters + sum(need)
    if taken > count:
        raise ValueError(NO_FIT)

    fat = bytearray(fat_sectors * sector)
    struct.pack_into("<III", fat, 0, 0x0FFFFFF8, EOC, EOC)

    def chain(first: int, n: int) -> None:
        struct.pack_into(f"<{n}I", fat, first * 4, *range(first + 1, first + n), EOC)

    chain(2, root_clusters)
    data_start = MIB + (RESERVED + 2 * fat_sectors) * sector

    year = min(max(now.year, 1980), 2107)
    date = (year - 1980) << 9 | now.month << 5 | now.day
    time = now.hour << 11 | now.minute << 5 | now.second // 2
    root = bytearray(root_clusters * cluster)
    root[0:11], root[11] = LABEL, 0x08
    at = 32
    nxt = 2 + root_clusters
    placed = []
    for (i, name, size), (long, short), n in zip(kept, names, need, strict=True):
        first = nxt if n else 0
        if n:
            chain(first, n)
            nxt += n
        root[at : at + len(long)] = long
        at += len(long)
        struct.pack_into("<11sBBBHHHHHHHI", root, at, short, 0x20, 0, 0, time, date, date,
                         first >> 16, time, date, first & 0xFFFF, size)
        at += 32
        placed.append(Placed(i, name, size, data_start + (first - 2) * cluster if n else 0))

    start, sectors = MIB // sector, partition // sector
    head = bytearray(MIB)  # the first 1 MiB: old tables gone, the new one in sector 0
    struct.pack_into("<I", head, 440, disk_id)
    head[446:462] = b"\0\xfe\xff\xff\x0c\xfe\xff\xff" + struct.pack("<II", start, sectors)
    head[510:512] = b"\x55\xaa"

    boot = bytearray(sector)
    boot[0:11] = b"\xeb\x58\x90MSDOS5.0"
    struct.pack_into("<HBHBHHBHHHII", boot, 11, sector, cluster // sector, RESERVED, 2, 0, 0, 0xF8,
                     0, 63, 255, start, sectors)
    struct.pack_into("<IHHIHH", boot, 36, fat_sectors, 0, 0, 2, 1, 6)
    struct.pack_into("<BBBI11s8s", boot, 64, 0x80, 0, 0x29, volume_id, LABEL, b"FAT32   ")
    boot[510:512] = b"\x55\xaa"
    info = bytearray(sector)
    info[0:4] = b"RRaA"
    info[484:488] = b"rrAa"
    free = count - taken
    struct.pack_into("<II", info, 488, free, 2 + taken if free else 0xFFFFFFFF)
    info[508:512] = b"\0\0\x55\xaa"
    reserved = bytearray(RESERVED * sector)
    for s in (0, 6):
        reserved[s * sector : (s + 2) * sector] = boot + info

    regions = [
        (0, bytes(head)),
        (MIB, bytes(reserved)),
        (MIB + RESERVED * sector, bytes(fat)),
        (MIB + (RESERVED + fat_sectors) * sector, bytes(fat)),
        (data_start, bytes(root)),
    ]
    # The drive's last sectors, less whatever a file is about to cover anyway.
    end = drive_bytes // sector * sector
    last = max((f.offset + f.size for f in placed if f.size), default=0)
    files_end = (last + sector - 1) // sector * sector
    tail = max(end - TAIL * sector, files_end)
    if tail < end:
        regions.append((tail, bytes(end - tail)))
    return Plan(drive_bytes, sector, MIB, partition, cluster, count, fat_sectors, data_start,
                len(root), regions, placed, skipped, len(files))


# ---------------------------------------------------------------- the files to copy


def sources_for(path, name: str | None = None):
    """The (name, size) list for plan() and one opener per file for write(). A zip (known by its
    content) gives every file inside it, folders flattened; anything else is copied as `name`."""
    path = Path(path)
    with open(path, "rb") as f:
        is_zip = f.read(4) == b"PK\x03\x04"
    if not is_zip:
        return [(name or path.name, path.stat().st_size)], [lambda: open(path, "rb")]
    try:
        with zipfile.ZipFile(path) as z:
            found = [i for i in z.infolist() if not i.filename.endswith(("/", "\\"))]
    except zipfile.BadZipFile as e:
        raise ValueError("This zip file is damaged. Download it again.") from e
    if not found:
        raise ValueError("The zip has no files in it.")
    if any(i.flag_bits & 1 for i in found):
        raise ValueError("The zip is password protected. Unpack it and pick the BIOS file.")
    if any(i.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED) for i in found):
        raise ValueError("This kind of zip can't be opened here. Unpack it and pick the BIOS file.")

    def opener(info):
        def open_member():
            with zipfile.ZipFile(path) as z:  # the member keeps the file open until it's closed
                return z.open(info)

        return open_member

    files = [(i.filename.replace("\\", "/").rsplit("/", 1)[-1], i.file_size) for i in found]
    return files, [opener(i) for i in found]


# ---------------------------------------------------------------- write and read back


def _stop(cancel) -> None:
    if cancelled(cancel):
        from .rawwrite import Cancelled

        raise Cancelled()


def _pieces(f: Placed, source, cancel):
    """One file's data, a chunk at a time, read to its very end. A damaged zip or a file that is
    no longer the planned size stops with a plain error."""
    changed = f"{f.name} changed size while it was being copied. Start again."
    done = 0
    try:
        with source() as src:
            while done < f.size:
                _stop(cancel)
                want = min(CHUNK, f.size - done)
                piece = bytearray()
                while len(piece) < want:
                    got = src.read(want - len(piece))
                    if not got:
                        raise OSError(changed)
                    piece += got
                done += want
                yield piece
            if src.read(1):
                raise OSError(changed)
    except (zipfile.BadZipFile, zlib.error, EOFError) as e:
        raise OSError("This zip file is damaged. Download it again.") from e


def _copy(dev, f: Placed, source, sent, cancel) -> bytes:
    """Writes one file's data, whole sectors; returns the SHA-256 of what was written."""
    digest = hashlib.sha256()
    done = 0
    with closing(_pieces(f, source, cancel)) as pieces:
        for piece in pieces:
            n = len(piece)
            digest.update(piece)
            piece += bytes(-n % dev.block_size)
            dev.write((f.offset + done) // dev.block_size, piece)
            done += n
            sent(n)
    return digest.digest()


def write(dev, p: Plan, sources, stage=lambda *_: None, log=print, cancel=None,
          verify: bool = True) -> None:
    """Puts the plan on the drive: zeroed areas and tables, then each file, flush, read back.
    `sources` has one opener per file given to plan(), in that order. Every file is read to its
    end once before the drive is touched, so a damaged zip can't cost the drive its contents."""
    bs = dev.block_size
    if bs != p.sector or dev.block_count != p.drive_bytes // p.sector or len(sources) != p.inputs:
        raise ValueError("This plan was made for a different drive or list of files.")
    total = sum(len(d) for _, d in p.regions) + sum(f.size for f in p.files)
    done = 0
    phase = "write"

    def sent(n: int) -> None:
        nonlocal done
        done += n
        stage(phase, done, total)

    for name in p.skipped:
        log(f"Left out {name}: another file already has that name")
    log("Checking the files")
    for f in p.files:
        with closing(_pieces(f, sources[f.source], cancel)) as pieces:
            for _ in pieces:
                pass
    log(f"Making a {p.partition_bytes / 1e9:.1f} GB FAT32 partition on {dev.name}")
    stage(phase, 0, total)
    for offset, data in p.regions:
        for at in range(0, len(data), CHUNK):
            _stop(cancel)
            piece = data[at : at + CHUNK]
            dev.write((offset + at) // bs, piece)
            sent(len(piece))
    digests = []
    for f in p.files:
        log(f"Copying {f.name}")
        digests.append(_copy(dev, f, sources[f.source], sent, cancel))
    dev.sync()
    if not verify:
        return
    log("Reading back")
    phase, done = "check", 0
    stage(phase, 0, total)
    for offset, data in p.regions:
        for at in range(0, len(data), CHUNK):
            _stop(cancel)
            piece = data[at : at + CHUNK]
            if dev.read((offset + at) // bs, len(piece) // bs) != piece:
                raise OSError(BAD_DRIVE)
            sent(len(piece))
    for f, want in zip(p.files, digests, strict=True):
        digest = hashlib.sha256()
        for at in range(0, f.size, CHUNK):
            _stop(cancel)
            n = min(CHUNK, f.size - at)
            digest.update(dev.read((f.offset + at) // bs, (n + bs - 1) // bs)[:n])
            sent(n)
        if digest.digest() != want:
            raise OSError(BAD_DRIVE)


# ---------------------------------------------------------------- reader (for tests)


@dataclass(frozen=True)
class Entry:
    name: str
    data: bytes


def read_volume(dev) -> list[Entry]:
    """The files in the top folder of a drive made here."""
    bs = dev.block_size
    start = struct.unpack_from("<I", dev.read(0, 1), 454)[0]
    boot = dev.read(start, 1)
    spc, reserved = boot[13], struct.unpack_from("<H", boot, 14)[0]
    fat_sectors, _, _, root = struct.unpack_from("<IHHI", boot, 36)
    fat = dev.read(start + reserved, fat_sectors)
    data_start = start + reserved + boot[16] * fat_sectors

    def chain(c: int) -> bytes:
        out = []
        while 2 <= c < 0x0FFFFFF8:
            out.append(dev.read(data_start + (c - 2) * spc, spc))
            c = struct.unpack_from("<I", fat, c * 4)[0] & EOC
            if len(out) * spc * bs > 1 << 32:
                raise OSError("FAT chain loops")
        return b"".join(out)

    folder = chain(root)
    out, long = [], b""
    for o in range(0, len(folder), 32):
        e = folder[o : o + 32]
        if not e[0]:
            break
        if e[11] == 0x0F:
            long = b"".join(e[a : a + 2] for a in LFN_AT) + long
            continue
        if not e[11] & 0x08:
            if long:
                name = long.decode("utf-16-le").split("\0")[0]
            else:
                base, ext = e[:8].decode("ascii").rstrip(), e[8:11].decode("ascii").rstrip()
                name = f"{base}.{ext}" if ext else base
            first = struct.unpack_from("<H", e, 20)[0] << 16 | struct.unpack_from("<H", e, 26)[0]
            out.append(Entry(name, chain(first)[: struct.unpack_from("<I", e, 28)[0]]))
        long = b""
    return out
