"""An empty NTFS 3.1 drive with files in its top folder, written from the published format
descriptions. The phone app writes the same bytes: change docs/designs/briefs/ntfs-spec.md,
tests/ntfs_golden.json and both apps together.

plan() is pure (no reading or writing), write() puts a plan on a drive and reads it back."""

from __future__ import annotations

import struct
import zlib
from dataclasses import dataclass
from datetime import datetime, timezone
from functools import cache
from importlib import resources

from . import exfat, fat32

MIB = 1 << 20
CLUSTER = 4096
INDEX_BLOCK = 4096
MIN_DRIVE = 64 * MIB
MAX_DRIVE = 1 << 41  # 2 TiB, at any sector size
TAIL = 33  # sectors at the drive's end, where an old GPT keeps its copy
LABEL = "USB DRIVE"

# MFT record numbers
MFT, MIRR, LOGFILE, VOLUME, ATTRDEF, ROOT, BITMAP, BOOT, BADCLUS, SECURE, UPCASE, EXTEND = range(12)
QUOTA, OBJID, REPARSE, FIRST_FILE = 24, 25, 26, 27

# attribute types
SI, FILE_NAME, VOLUME_NAME, VOLUME_INFO, DATA = 0x10, 0x30, 0x60, 0x70, 0x80
INDEX_ROOT, INDEX_ALLOCATION, BITMAP_ATTR = 0x90, 0xA0, 0xB0

# file attribute bits
HIDDEN_SYSTEM, ARCHIVE = 0x06, 0x20
DIRECTORY_BIT, VIEW_BIT = 0x10000000, 0x20000000

# record flags
IN_USE, IS_DIRECTORY, IN_EXTEND, VIEW_INDEX = 1, 2, 4, 8

# name spaces
WIN32, WIN32_AND_DOS = 1, 3

SYSTEM_NAMES = ("$MFT", "$MFTMirr", "$LogFile", "$Volume", "$AttrDef", ".", "$Bitmap", "$Boot",
                "$BadClus", "$Secure", "$UpCase", "$Extend")
# names Windows keeps for its devices, with or without an extension
RESERVED_NAMES = frozenset(["CON", "PRN", "AUX", "NUL"] + [f"{p}{n}" for p in ("COM", "LPT")
                                                          for n in range(1, 10)])

SYSTEM = bytes.fromhex("010100000000000512000000")  # S-1-5-18
ADMINS = bytes.fromhex("01020000000000052000000020020000")  # S-1-5-32-544
EVERYONE = bytes.fromhex("010100000000000100000000")  # S-1-1-0

SEC_READ, SEC_WRITE, SEC_ALL = 256, 257, 258  # security ids: system, system read-write, everyone

ATTRIBUTES = (  # $AttrDef: name, type, flags, smallest size, largest size (-1: no limit)
    ("$STANDARD_INFORMATION", 0x10, 0x40, 0x30, 0x48),
    ("$ATTRIBUTE_LIST", 0x20, 0x80, 0, -1),
    ("$FILE_NAME", 0x30, 0x42, 0x44, 0x242),
    ("$OBJECT_ID", 0x40, 0x40, 0, 0x100),
    ("$SECURITY_DESCRIPTOR", 0x50, 0x80, 0, -1),
    ("$VOLUME_NAME", 0x60, 0x40, 2, 0x100),
    ("$VOLUME_INFORMATION", 0x70, 0x40, 0xC, 0xC),
    ("$DATA", 0x80, 0, 0, -1),
    ("$INDEX_ROOT", 0x90, 0x40, 0, -1),
    ("$INDEX_ALLOCATION", 0xA0, 0x80, 0, -1),
    ("$BITMAP", 0xB0, 0x80, 0, -1),
    ("$REPARSE_POINT", 0xC0, 0x80, 0, 0x4000),
    ("$EA_INFORMATION", 0xD0, 0x40, 8, 8),
    ("$EA", 0xE0, 0, 0, 0x10000),
    ("$LOGGED_UTILITY_STREAM", 0x100, 0x80, 0, 0x10000),
)


@dataclass(frozen=True)
class Plan:
    drive_bytes: int
    sector: int
    partition_offset: int
    partition_bytes: int
    cluster_bytes: int
    cluster_count: int
    record_bytes: int
    mft_offset: int
    mft_records: int
    regions: list[tuple[int, bytes]]  # everything but file data, in offset order, no overlaps
    files: list[fat32.Placed]
    skipped: list[str]  # names left out because an earlier file has the same one
    inputs: int


# ---------------------------------------------------------------- names and order


@cache
def upcase_bytes() -> bytes:
    """$UpCase as Windows has it (65536 upper-case code units), kept zlib-compressed."""
    return zlib.decompress(resources.files(__package__).joinpath("ntfs_upcase.bin").read_bytes())


@cache
def upcase_table() -> tuple[int, ...]:
    return struct.unpack("<65536H", upcase_bytes())


def collation_key(name: str) -> tuple[int, ...]:
    """NTFS file name order: UTF-16 units upper-cased by $UpCase, a shorter name first."""
    table = upcase_table()
    raw = name.encode("utf-16-le")
    return tuple(table[u] for u in struct.unpack(f"<{len(raw) // 2}H", raw))


# ---------------------------------------------------------------- small pieces


def _up(v: int, to: int) -> int:
    return -(-v // to) * to


def _signed(v: int) -> bytes:
    """The fewest little-endian bytes that hold v as a signed number."""
    n = 1
    while not -(1 << (8 * n - 1)) <= v < 1 << (8 * n - 1):
        n += 1
    return v.to_bytes(n, "little", signed=True)


def _run(lcn: int | None, clusters: int) -> bytes:
    """The mapping pairs of one run; lcn None is a hole."""
    length = _signed(clusters)
    offset = b"" if lcn is None else _signed(lcn)
    return bytes([len(offset) << 4 | len(length)]) + length + offset + b"\0"


def _resident(atype: int, value: bytes, name: str = "", indexed: bool = False) -> bytearray:
    raw = name.encode("utf-16-le")
    at = _up(24 + len(raw), 8)
    out = bytearray(_up(at + len(value), 8))
    struct.pack_into("<IIBBHHHIHBB", out, 0, atype, len(out), 0, len(name), 24, 0, 0, len(value), at,
                     indexed, 0)
    out[24 : 24 + len(raw)] = raw
    out[at : at + len(value)] = value
    return out


def _nonresident(atype: int, lcn: int | None, clusters: int, size: int, name: str = "",
                 initialized: int | None = None) -> bytearray:
    raw = name.encode("utf-16-le")
    at = _up(64 + len(raw), 8)
    runs = _run(lcn, clusters)
    out = bytearray(_up(at + len(runs), 8))
    struct.pack_into("<IIBBHHHQQHHIQQQ", out, 0, atype, len(out), 1, len(name), 64, 0, 0, 0,
                     clusters - 1, at, 0, 0, clusters * CLUSTER, size,
                     size if initialized is None else initialized)
    out[64 : 64 + len(raw)] = raw
    out[at : at + len(runs)] = runs
    return out


def _fixup(block: bytearray, usa: int) -> bytes:
    """The update sequence: the last two bytes of every 512 move into the array."""
    block[usa : usa + 2] = b"\x01\x00"
    for i in range(len(block) // 512):
        end = i * 512 + 510
        block[usa + 2 + i * 2 : usa + 4 + i * 2] = block[end : end + 2]
        block[end : end + 2] = b"\x01\x00"
    return bytes(block)


def _sequence(number: int) -> int:
    return number if 0 < number < 24 else 1


def _ref(number: int) -> int:
    return number | _sequence(number) << 48


def _record(size: int, number: int, flags: int, attrs: list[bytearray], links: int = 0) -> bytes | None:
    """One MFT record, or None if the attributes don't fit in it."""
    count = size // 512 + 1
    first = _up(0x30 + 2 * count, 8)
    body = bytearray()
    for instance, a in enumerate(attrs):
        struct.pack_into("<H", a, 14, instance)
        body += a
    body += b"\xff\xff\xff\xff\0\0\0\0"
    if first + len(body) > size:
        return None
    out = bytearray(size)
    struct.pack_into("<4sHHQHHHHIIQHHI", out, 0, b"FILE", 0x30, count, 0, _sequence(number), links,
                     first, flags, first + len(body), size, 0, len(attrs), 0, number)
    out[first : first + len(body)] = body
    return _fixup(out, 0x30)


# ---------------------------------------------------------------- security ($Secure)


def security_descriptor(owner: bytes, aces: list[tuple[bytes, int, int]]) -> bytes:
    """Self-relative: header, access list of (who, mask, inherit flags), owner, group."""
    entries = b"".join(struct.pack("<BBHI", 0, flags, 8 + len(sid), mask) + sid for sid, mask, flags in aces)
    acl = struct.pack("<BBHHH", 2, 0, 8 + len(entries), len(aces), 0) + entries
    at = 20 + len(acl)
    return struct.pack("<BBHIIII", 1, 0, 0x8004, at, at + len(owner), 0, 20) + acl + owner + owner


def security_hash(sd: bytes) -> int:
    h = 0
    for (word,) in struct.iter_unpack("<I", sd):
        h = (word + (h << 3 | h >> 29)) & 0xFFFFFFFF
    return h


def _view_entry(key: bytes, data: bytes, pad: bytes = b"") -> bytes:
    length = _up(16 + len(key) + len(data) + len(pad), 8)
    head = struct.pack("<HHIHHHH", 16 + len(key), len(data), 0, length, len(key), 0, 0)
    return (head + key + data + pad).ljust(length, b"\0")


VIEW_END = struct.pack("<HHIHHHH", 0, 0, 0, 16, 0, 2, 0)


def _index_root(atype: int, collation: int, entries: bytes, large: bool = False) -> bytes:
    size = 16 + len(entries)
    return struct.pack("<IIIB3xIIIB3x", atype, collation, INDEX_BLOCK, 1, 16, size, size, large) + entries


def _secure() -> tuple[bytes, bytes, bytes]:
    """($SDS stream, $SDH root, $SII root). The stream's second copy sits at 256 KiB."""
    descriptors = [
        (SEC_READ, security_descriptor(ADMINS, [(SYSTEM, 0x120089, 0), (ADMINS, 0x120089, 0)])),
        (SEC_WRITE, security_descriptor(ADMINS, [(SYSTEM, 0x12019F, 0), (ADMINS, 0x12019F, 0)])),
        (SEC_ALL, security_descriptor(ADMINS, [(EVERYONE, 0x1F01FF, 3)])),
    ]
    stream = bytearray()
    infos = []
    for sid, sd in descriptors:
        stream += bytes(_up(len(stream), 16) - len(stream))
        info = struct.pack("<IIQI", security_hash(sd), sid, len(stream), 20 + len(sd))
        infos.append((security_hash(sd), sid, info))
        stream += info + sd
    sds = bytes(stream).ljust(0x40000, b"\0") + bytes(stream)
    sdh = b"".join(_view_entry(struct.pack("<II", h, sid), info, "II".encode("utf-16-le"))
                   for h, sid, info in sorted(infos))
    sii = b"".join(_view_entry(struct.pack("<I", sid), info) for _, sid, info in infos)
    return (sds, _index_root(0, 0x12, sdh + VIEW_END), _index_root(0, 0x10, sii + VIEW_END))


def _quota(time: int) -> tuple[bytes, bytes]:
    """($O root, $Q root): the default entry and the administrators', nothing limited."""
    def limits(sid: bytes) -> bytes:
        return struct.pack("<IIQQqqQ", 2, 1, 0, time, -1, -1, 0) + sid

    o = _view_entry(ADMINS, struct.pack("<I", 256))
    q = _view_entry(struct.pack("<I", 1), limits(b"")) + _view_entry(struct.pack("<I", 256), limits(ADMINS))
    return _index_root(0, 0x11, o + VIEW_END), _index_root(0, 0x10, q + VIEW_END)


# ---------------------------------------------------------------- the folder index


def _name_value(parent: int, name: str, space: int, allocated: int, size: int, attrs: int,
                time: int) -> bytes:
    """A $FILE_NAME value: also the key of a folder index entry."""
    raw = name.encode("utf-16-le")
    return struct.pack("<QQQQQQQIIBB", _ref(parent), time, time, time, time, allocated, size, attrs, 0,
                       len(raw) // 2, space) + raw


def _entry(ref: int, key: bytes, child: int | None) -> bytes:
    """A folder index entry; an empty key is the node's end entry."""
    length = _up(16 + len(key), 8) + (0 if child is None else 8)
    flags = (0 if key else 2) | (0 if child is None else 1)
    out = bytearray(length)
    struct.pack_into("<QHHHH", out, 0, ref, length, len(key), flags, 0)
    out[16 : 16 + len(key)] = key
    if child is not None:
        struct.pack_into("<Q", out, length - 8, child)
    return bytes(out)


def _node_bytes(items: list, last: int | None) -> bytes:
    return b"".join(_entry(*i) for i in items) + _entry(0, b"", last)


def _index_block(vcn: int, items: list, last: int | None) -> bytes:
    entries = _node_bytes(items, last)
    out = bytearray(INDEX_BLOCK)
    struct.pack_into("<4sHHQQIIIB", out, 0, b"INDX", 0x28, INDEX_BLOCK // 512 + 1, 0, vcn,
                     0x40 - 24, 0x40 - 24 + len(entries), INDEX_BLOCK - 24, last is not None)
    out[0x40 : 0x40 + len(entries)] = entries
    return _fixup(out, 0x28)


def _split(items: list, last: int | None, blocks: list) -> tuple[list, int]:
    """Fills one level of index blocks. items are (ref, key, child); returns the entries that
    move up (each pointing at the block before it) and the block after the last of them."""
    room = INDEX_BLOCK - 0x40
    up: list = []
    i = 0
    while True:
        end = len(_entry(0, b"", last))
        j = i
        while j < len(items) and end + len(_entry(*items[j])) <= room:
            end += len(_entry(*items[j]))
            j += 1
        vcn = len(blocks)
        if j == len(items):
            blocks.append(_index_block(vcn, items[i:], last))
            return up, vcn
        if j == len(items) - 1:
            j -= 1  # the last block must not be empty
        blocks.append(_index_block(vcn, items[i:j], items[j][2]))
        up.append((items[j][0], items[j][1], vcn))
        i = j + 1


# ---------------------------------------------------------------- plan


def _filetime(now: datetime) -> int:
    if now.tzinfo:
        now = now.astimezone(timezone.utc).replace(tzinfo=None)
    d = now - datetime(1601, 1, 1)
    return (d.days * 86400 + d.seconds) * 10**7


def _reserved(name: str) -> bool:
    base = name.split(".")[0].rstrip(" ")
    return base.isascii() and base.upper() in RESERVED_NAMES


def _names(files) -> tuple[list[tuple[int, str, int]], list[str]]:
    """(kept as (index, name, size), skipped names). Same rules as FAT32, no two names that
    NTFS itself would take for the same one, and none that Windows keeps for itself."""
    seen = {fat32._key(n) for n in SYSTEM_NAMES}
    folded = {collation_key(n) for n in SYSTEM_NAMES}
    kept, skipped = [], []
    for i, (name, size) in enumerate(files):
        name = fat32._clean(name)
        if _reserved(name) or fat32._key(name) in seen or collation_key(name) in folded:
            skipped.append(name)
            continue
        if len(name.encode("utf-16-le")) > 255 * 2:
            raise ValueError(f"The name {name[:40]}... is too long.")
        seen.add(fat32._key(name))
        folded.add(collation_key(name))
        kept.append((i, name, size))
    return kept, skipped


def _bits(count: int, size: int) -> bytearray:
    """A bitmap of `size` bytes with the first `count` bits set."""
    out = bytearray(size)
    out[: count // 8] = b"\xff" * (count // 8)
    if count % 8:
        out[count // 8] = (1 << count % 8) - 1
    return out


def plan(drive_bytes: int, sector: int, files: list[tuple[str, int]], volume_id: int,
         now: datetime) -> Plan:
    """Where every byte goes. `files` are (name, size); `volume_id` is 64 bits; `now` is UTC."""
    if sector not in (512, 4096):
        raise ValueError(f"This drive uses {sector}-byte sectors, which this app can't set up.")
    if drive_bytes > MAX_DRIVE:
        raise ValueError(exfat.TOO_BIG)
    if drive_bytes < MIN_DRIVE:
        raise ValueError(fat32.TOO_SMALL)
    partition = drive_bytes // CLUSTER * CLUSTER - MIB
    total = partition // sector - 1  # the partition's last sector holds the boot sector's copy
    count = total // (CLUSTER // sector)
    time = _filetime(now)
    rec = max(1024, sector)
    kept, skipped = _names(files)

    # Clusters, one after another: boot, MFT bitmap, MFT, its mirror, log, tables, bitmap,
    # folder index, then the files.
    per = max(1, CLUSTER // rec)
    records = _up(FIRST_FILE + len(kept), per)
    mft_bits_size = _up((records + 7) // 8, 8)
    mft_bits_clusters = max(2, _up(mft_bits_size, CLUSTER) // CLUSTER)
    mft_clusters = _up(records * rec, CLUSTER) // CLUSTER
    mirror_size = max(CLUSTER, 4 * rec)
    log_size = (2 if partition < 1024 * MIB else 4) * MIB
    sds, sdh, sii = _secure()
    bitmap_size = _up((count + 7) // 8, 8)

    sizes = [2, mft_bits_clusters, mft_clusters, mirror_size // CLUSTER, log_size // CLUSTER, 1,
             _up(len(sds), CLUSTER) // CLUSTER, 32, _up(bitmap_size, CLUSTER) // CLUSTER]
    starts = [sum(sizes[:i]) for i in range(len(sizes) + 1)]
    (boot_at, mft_bits_at, mft_at, mirror_at, log_at, attrdef_at, sds_at, upcase_at, bitmap_at,
     index_at) = starts

    need = [_up(size, CLUSTER) // CLUSTER for _, _, size in kept]
    if index_at + sum(need) > count:
        raise ValueError(fat32.NO_FIT)

    # ---- the root folder's entries, in NTFS order
    def system(number: int) -> tuple[int, int, int]:
        """(allocated, size, file attributes) as the record's name attribute says them."""
        data = {MFT: (mft_clusters, records * rec), MIRR: (sizes[3], mirror_size),
                LOGFILE: (sizes[4], log_size), ATTRDEF: (1, 2560), BITMAP: (sizes[8], bitmap_size),
                BOOT: (2, 8192), UPCASE: (32, 131072)}.get(number, (0, 0))
        attrs = HIDDEN_SYSTEM
        if number in (ROOT, EXTEND):
            attrs |= DIRECTORY_BIT
        if number == SECURE:
            attrs |= VIEW_BIT
        return data[0] * CLUSTER, data[1], attrs

    keys = [_name_value(ROOT, name, WIN32_AND_DOS, *system(n), time) for n, name in enumerate(SYSTEM_NAMES)]
    folder = [(collation_key(name), _ref(n), keys[n]) for n, name in enumerate(SYSTEM_NAMES)]
    file_keys = []
    for k, ((_, name, size), n) in enumerate(zip(kept, need, strict=True)):
        key = _name_value(ROOT, name, WIN32, n * CLUSTER, size, ARCHIVE, time)
        file_keys.append(key)
        folder.append((collation_key(name), _ref(FIRST_FILE + k), key))
    items = [(ref, key, None) for _, ref, key in sorted(folder)]

    def std(attrs: int, security: int) -> bytearray:
        return _resident(SI, struct.pack("<QQQQI12xIIQQ", time, time, time, time, attrs, 0, security, 0, 0))

    def named(key: bytes) -> bytearray:
        return _resident(FILE_NAME, key, indexed=True)

    # ---- the root folder: all in its record if it fits, else a tree of index blocks
    blocks: list[bytes] = []

    def root_record(items: list, last: int | None) -> bytes | None:
        attrs = [std(HIDDEN_SYSTEM, SEC_ALL), named(keys[ROOT]),
                 _resident(INDEX_ROOT, _index_root(FILE_NAME, 1, _node_bytes(items, last),
                                                   last is not None), "$I30")]
        if blocks:
            bits = _bits(len(blocks), _up((len(blocks) + 7) // 8, 8))
            attrs += [_nonresident(INDEX_ALLOCATION, index_at, len(blocks), len(blocks) * INDEX_BLOCK,
                                   "$I30"),
                      _resident(BITMAP_ATTR, bits, "$I30")]
        return _record(rec, ROOT, IN_USE | IS_DIRECTORY, attrs, links=1)

    last = None
    root = root_record(items, last)
    while root is None:
        before = len(blocks)
        items, last = _split(items, last, blocks)
        root = root_record(items, last)
        if root is None and len(blocks) == before + 1:
            raise ValueError(fat32.NO_FIT)  # so many blocks that their bitmap fills the record

    used = index_at + len(blocks)
    placed, extents = [], []
    nxt = used
    for (i, name, size), n in zip(kept, need, strict=True):
        extents.append(nxt)
        placed.append(fat32.Placed(i, name, size, MIB + nxt * CLUSTER if n else 0))
        nxt += n
    taken = nxt
    if taken > count:
        raise ValueError(fat32.NO_FIT)

    # ---- the records
    def record(number: int, security: int, extra: list[bytearray], flags: int = IN_USE,
               name: str | None = None, parent: int = ROOT) -> bytes:
        if number < len(SYSTEM_NAMES):
            attrs, key = system(number)[2], keys[number]
        else:
            attrs = HIDDEN_SYSTEM | ARCHIVE | VIEW_BIT
            key = _name_value(parent, name, WIN32_AND_DOS, 0, 0, attrs, time)
        head = [std(attrs & ~DIRECTORY_BIT, security), named(key)]
        return _record(rec, number, flags, head + extra, links=1)

    def stream(lcn: int, number: int, name: str = "") -> bytearray:
        allocated, size, _ = system(number)
        return _nonresident(DATA, lcn, allocated // CLUSTER, size, name)

    empty = _resident(DATA, b"")
    mft = [bytes()] * records
    mft[MFT] = record(MFT, SEC_READ, [
        stream(mft_at, MFT),
        _nonresident(BITMAP_ATTR, mft_bits_at, mft_bits_clusters, mft_bits_size)])
    mft[MIRR] = record(MIRR, SEC_READ, [stream(mirror_at, MIRR)])
    mft[LOGFILE] = record(LOGFILE, SEC_READ, [stream(log_at, LOGFILE)])
    mft[VOLUME] = record(VOLUME, SEC_WRITE, [
        _resident(VOLUME_NAME, LABEL.encode("utf-16-le")),
        _resident(VOLUME_INFO, struct.pack("<QBBH", 0, 3, 1, 0)),
        bytearray(empty)])
    mft[ATTRDEF] = record(ATTRDEF, SEC_READ, [stream(attrdef_at, ATTRDEF)])
    mft[ROOT] = root
    mft[BITMAP] = record(BITMAP, SEC_READ, [stream(bitmap_at, BITMAP)])
    mft[BOOT] = record(BOOT, SEC_READ, [stream(boot_at, BOOT)])
    mft[BADCLUS] = record(BADCLUS, SEC_READ, [
        bytearray(empty),
        _nonresident(DATA, None, count, count * CLUSTER, "$Bad", initialized=0)])
    mft[SECURE] = record(SECURE, SEC_WRITE, [
        _nonresident(DATA, sds_at, sizes[6], len(sds), "$SDS"),
        _resident(INDEX_ROOT, sdh, "$SDH"),
        _resident(INDEX_ROOT, sii, "$SII")], flags=IN_USE | VIEW_INDEX)
    mft[UPCASE] = record(UPCASE, SEC_READ, [stream(upcase_at, UPCASE)])

    children = [(OBJID, "$ObjId"), (QUOTA, "$Quota"), (REPARSE, "$Reparse")]  # in NTFS order
    inside = [(_ref(n), _name_value(EXTEND, name, WIN32_AND_DOS, 0, 0,
                                    HIDDEN_SYSTEM | ARCHIVE | VIEW_BIT, time), None)
              for n, name in children]
    mft[EXTEND] = record(EXTEND, SEC_WRITE, [
        _resident(INDEX_ROOT, _index_root(FILE_NAME, 1, _node_bytes(inside, None)), "$I30")],
        flags=IN_USE | IS_DIRECTORY)
    quota_o, quota_q = _quota(time)
    views = {QUOTA: [_resident(INDEX_ROOT, quota_o, "$O"), _resident(INDEX_ROOT, quota_q, "$Q")],
             OBJID: [_resident(INDEX_ROOT, _index_root(0, 0x13, VIEW_END), "$O")],
             REPARSE: [_resident(INDEX_ROOT, _index_root(0, 0x13, VIEW_END), "$R")]}
    for n, name in children:
        mft[n] = record(n, SEC_WRITE, views[n], flags=IN_USE | IN_EXTEND | VIEW_INDEX, name=name,
                        parent=EXTEND)
    for n in range(12, 16):  # held back for later versions of NTFS
        mft[n] = _record(rec, n, IN_USE, [std(HIDDEN_SYSTEM, SEC_READ), bytearray(empty)])
    for k, ((_, _, size), n, lcn) in enumerate(zip(kept, need, extents, strict=True)):
        data = _nonresident(DATA, lcn, n, size) if n else bytearray(empty)
        mft[FIRST_FILE + k] = _record(rec, FIRST_FILE + k, IN_USE,
                                      [std(ARCHIVE, SEC_ALL), named(file_keys[k]), data], links=1)
    mft_bits = bytearray(mft_bits_clusters * CLUSTER)
    for n in range(records):
        if mft[n]:  # 16 to 23 are reserved: left empty and clear, as mkntfs leaves them
            mft_bits[n // 8] |= 1 << n % 8
        if not mft[n]:
            mft[n] = _record(rec, n, 0, [])
    mft_data = b"".join(mft).ljust(mft_clusters * CLUSTER, b"\0")

    # ---- the other system files
    attrdef = b"".join(
        name.encode("utf-16-le").ljust(128, b"\0") + struct.pack("<IIIIQq", atype, 0, 0, flags, low, high)
        for name, atype, flags, low, high in ATTRIBUTES)
    bitmap = _bits(taken, sizes[8] * CLUSTER)
    for n in range(count, bitmap_size * 8):  # bits past the last cluster count as used
        bitmap[n // 8] |= 1 << n % 8
    boot = bytearray(sector)
    boot[0:11] = b"\xeb\x52\x90NTFS    "
    struct.pack_into("<HB7xB2xHHI", boot, 11, sector, CLUSTER // sector, 0xF8, 63, 255, MIB // sector)
    struct.pack_into("<IQQQ", boot, 36, 0x00800080, total, mft_at, mirror_at)
    boot[64] = 1 if rec == CLUSTER else 256 - rec.bit_length() + 1  # negative: 2 to that power
    boot[68] = INDEX_BLOCK // CLUSTER
    struct.pack_into("<Q", boot, 72, volume_id)
    boot[84:88] = b"\xfa\xf4\xeb\xfd"  # not bootable: stop
    boot[510:512] = b"\x55\xaa"

    disk_id = (volume_id & 0xFFFFFFFF) ^ (volume_id >> 32) or 1
    head = bytearray(MIB)  # the first 1 MiB: old tables gone, the new one in sector 0
    struct.pack_into("<I", head, 440, disk_id)
    head[446:462] = b"\0\xfe\xff\xff\x07\xfe\xff\xff" + struct.pack("<II", MIB // sector, partition // sector)
    head[510:512] = b"\x55\xaa"

    regions = [(0, bytes(head))]
    for lcn, data in [
        (boot_at, bytes(boot).ljust(8192, b"\0")),
        (mft_bits_at, bytes(mft_bits)),
        (mft_at, mft_data),
        (mirror_at, mft_data[: 4 * rec].ljust(mirror_size, b"\0")),
        (log_at, b"\xff" * log_size),
        (attrdef_at, attrdef.ljust(CLUSTER, b"\0")),
        (sds_at, sds.ljust(sizes[6] * CLUSTER, b"\0")),
        (upcase_at, upcase_bytes()),
        (bitmap_at, bytes(bitmap)),
        (index_at, b"".join(blocks)),
    ]:
        if data:
            regions.append((MIB + lcn * CLUSTER, data))
    # The drive's last sectors, less whatever is in use there; the boot sector's copy is among them.
    end = drive_bytes // sector * sector
    tail = max(end - TAIL * sector, MIB + taken * CLUSTER)
    last_sectors = bytearray(end - tail)
    copy_at = MIB + partition - sector - tail
    last_sectors[copy_at : copy_at + sector] = boot
    regions.append((tail, bytes(last_sectors)))
    return Plan(drive_bytes, sector, MIB, partition, CLUSTER, count, rec, MIB + mft_at * CLUSTER,
                records, regions, placed, skipped, len(files))


# ---------------------------------------------------------------- write and read back


def write(dev, p: Plan, sources, stage=lambda *_: None, log=print, cancel=None,
          verify: bool = True) -> None:
    """Puts the plan on the drive, as fat32.write does: files checked first, then the tables,
    then each file, flush, read back."""
    def say(line: str) -> None:
        if line.startswith("Making a "):
            line = line.replace(" FAT32 ", " NTFS ")
        elif line.startswith("Left out ") and _reserved(name := line[9:].rsplit(": ", 1)[0]):
            line = f"Left out {name}: Windows keeps that name for itself"
        log(line)

    fat32.write(dev, p, sources, stage=stage, log=say, cancel=cancel, verify=verify)


# ---------------------------------------------------------------- reader


@dataclass(frozen=True)
class Entry:
    name: str
    size: int
    offset: int  # byte offset of the data on the drive (0 for an empty file)


def _unfix(raw: bytes, magic: bytes) -> bytearray:
    out = bytearray(raw)
    usa, count = struct.unpack_from("<HH", out, 4)
    if out[:4] != magic or (count - 1) * 512 != len(out):
        raise OSError("This isn't an NTFS drive made here.")
    for i in range(count - 1):
        end = i * 512 + 510
        if out[end : end + 2] != out[usa : usa + 2]:
            raise OSError(fat32.BAD_DRIVE)
        out[end : end + 2] = out[usa + 2 + i * 2 : usa + 4 + i * 2]
    return out


def _attributes(record: bytearray) -> dict[tuple[int, str], bytes]:
    out = {}
    at = struct.unpack_from("<H", record, 20)[0]
    while (atype := struct.unpack_from("<I", record, at)[0]) != 0xFFFFFFFF:
        length, _, chars, name_at = struct.unpack_from("<IBBH", record, at + 4)
        a = bytes(record[at : at + length])
        out[atype, a[name_at : name_at + 2 * chars].decode("utf-16-le")] = a
        at += length
    return out


def _value(attr: bytes) -> bytes:
    length, at = struct.unpack_from("<IH", attr, 16)
    return attr[at : at + length]


def _first_lcn(attr: bytes) -> int:
    """Where a non-resident attribute made here (one run) starts."""
    at = struct.unpack_from("<H", attr, 32)[0]
    n, m = attr[at] & 15, attr[at] >> 4
    return int.from_bytes(attr[at + 1 + n : at + 1 + n + m], "little", signed=True)


def read_volume(dev) -> list[Entry]:
    """The files in the top folder of a drive made here, in folder order."""
    bs = dev.block_size

    def read(offset: int, length: int) -> bytes:
        return dev.read(offset // bs, length // bs)

    start = struct.unpack_from("<I", dev.read(0, 1), 454)[0] * bs
    boot = read(start, bs)
    if boot[3:11] != b"NTFS    ":
        raise OSError("This isn't an NTFS drive made here.")
    cluster = struct.unpack_from("<H", boot, 11)[0] * boot[13]
    mft = start + struct.unpack_from("<Q", boot, 48)[0] * cluster
    rec = 1 << (256 - boot[64]) if boot[64] > 127 else boot[64] * cluster

    def record(number: int):
        return _attributes(_unfix(read(mft + number * rec, rec), b"FILE"))

    root = record(ROOT)
    allocation = root.get((INDEX_ALLOCATION, "$I30"))
    out: list[Entry] = []

    def entry(ref: int, key: bytes) -> None:
        number = ref & 0xFFFFFFFFFFFF
        if number < FIRST_FILE:
            return
        name = key[66 : 66 + 2 * key[64]].decode("utf-16-le")
        data = record(number)[DATA, ""]
        if data[8]:
            out.append(Entry(name, struct.unpack_from("<Q", data, 48)[0], start + _first_lcn(data) * cluster))
        else:
            out.append(Entry(name, len(_value(data)), 0))

    def walk(entries: bytes, depth: int) -> None:
        at = 0
        while True:
            ref, length, key_length, flags = struct.unpack_from("<QHHH", entries, at)
            if flags & 1:
                vcn = struct.unpack_from("<Q", entries, at + length - 8)[0]
                if depth > 32 or not allocation:
                    raise OSError("The folder index loops")
                block = _unfix(read(start + (_first_lcn(allocation) + vcn) * cluster, INDEX_BLOCK), b"INDX")
                first, used = struct.unpack_from("<II", block, 24)
                walk(bytes(block[24 + first : 24 + used]), depth + 1)
            if flags & 2:
                return
            entry(ref, entries[at + 16 : at + 16 + key_length])
            at += length

    walk(_value(root[INDEX_ROOT, "$I30"])[32:], 0)
    return out
