package io.github.ravenor907.handheldforge.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.Locale
import java.util.zip.InflaterInputStream

/**
 * An empty NTFS 3.1 drive with files in its top folder. A port of handheld_forge/ntfs.py that writes
 * the same bytes: change docs/designs/briefs/ntfs-spec.md, tests/ntfs_golden.json and both apps together.
 *
 * [plan] is pure (no reading or writing), [write] puts a plan on a drive and reads it back.
 */
object Ntfs {
    private const val MIB = 1L shl 20
    private const val CLUSTER = 4096
    private const val INDEX_BLOCK = 4096
    private const val MIN_DRIVE = 64 * MIB
    private const val MAX_MFT = 256 * MIB // built in memory
    private const val MAX_DRIVE = 1L shl 41 // 2 TiB, at any sector size
    private const val TAIL = 33 // sectors at the drive's end, where an old GPT keeps its copy
    private const val LABEL = "USB DRIVE"
    private const val TOO_BIG = "This drive is over 2 TB, which this app can't set up."
    private const val TOO_SMALL = "This drive is too small"
    private const val NO_FIT = "These files don't fit on the drive."
    private const val NOT_NTFS = "This isn't an NTFS drive made here."
    private const val DAMAGED_DRIVE = "The drive didn't keep what was written. It may be failing; try another drive."

    // MFT record numbers
    private const val MFT = 0
    private const val MIRR = 1
    private const val LOGFILE = 2
    private const val VOLUME = 3
    private const val ATTRDEF = 4
    private const val ROOT = 5
    private const val BITMAP = 6
    private const val BOOT = 7
    private const val BADCLUS = 8
    private const val SECURE = 9
    private const val UPCASE = 10
    private const val EXTEND = 11
    private const val QUOTA = 24
    private const val OBJID = 25
    private const val REPARSE = 26
    private const val FIRST_FILE = 27

    // attribute types
    private const val SI = 0x10
    private const val FILE_NAME = 0x30
    private const val VOLUME_NAME = 0x60
    private const val VOLUME_INFO = 0x70
    private const val DATA = 0x80
    private const val INDEX_ROOT = 0x90
    private const val INDEX_ALLOCATION = 0xA0
    private const val BITMAP_ATTR = 0xB0

    // file attribute bits
    private const val HIDDEN_SYSTEM = 0x06
    private const val ARCHIVE = 0x20
    private const val DIRECTORY_BIT = 0x10000000
    private const val VIEW_BIT = 0x20000000

    // record flags
    private const val IN_USE = 1
    private const val IS_DIRECTORY = 2
    private const val IN_EXTEND = 4
    private const val VIEW_INDEX = 8

    // name spaces
    private const val WIN32 = 1
    private const val WIN32_AND_DOS = 3

    private val SYSTEM_NAMES = listOf(
        "\$MFT", "\$MFTMirr", "\$LogFile", "\$Volume", "\$AttrDef", ".", "\$Bitmap", "\$Boot",
        "\$BadClus", "\$Secure", "\$UpCase", "\$Extend",
    )

    /** Names Windows keeps for its devices, with or without an extension. */
    private val RESERVED_NAMES = (listOf("CON", "PRN", "AUX", "NUL") + listOf("COM", "LPT").flatMap { p -> (1..9).map { "$p$it" } }).toSet()

    internal val SYSTEM = hex("010100000000000512000000") // S-1-5-18
    internal val ADMINS = hex("01020000000000052000000020020000") // S-1-5-32-544
    private val EVERYONE = hex("010100000000000100000000") // S-1-1-0

    // security ids: system, system read-write, everyone
    private const val SEC_READ = 256
    private const val SEC_WRITE = 257
    private const val SEC_ALL = 258

    private class Row(val name: String, val type: Int, val flags: Int, val low: Long, val high: Long)

    private val ATTRIBUTES = listOf( // $AttrDef; a largest size of -1 means no limit
        Row("\$STANDARD_INFORMATION", 0x10, 0x40, 0x30, 0x48),
        Row("\$ATTRIBUTE_LIST", 0x20, 0x80, 0, -1),
        Row("\$FILE_NAME", 0x30, 0x42, 0x44, 0x242),
        Row("\$OBJECT_ID", 0x40, 0x40, 0, 0x100),
        Row("\$SECURITY_DESCRIPTOR", 0x50, 0x80, 0, -1),
        Row("\$VOLUME_NAME", 0x60, 0x40, 2, 0x100),
        Row("\$VOLUME_INFORMATION", 0x70, 0x40, 0xC, 0xC),
        Row("\$DATA", 0x80, 0, 0, -1),
        Row("\$INDEX_ROOT", 0x90, 0x40, 0, -1),
        Row("\$INDEX_ALLOCATION", 0xA0, 0x80, 0, -1),
        Row("\$BITMAP", 0xB0, 0x80, 0, -1),
        Row("\$REPARSE_POINT", 0xC0, 0x80, 0, 0x4000),
        Row("\$EA_INFORMATION", 0xD0, 0x40, 8, 8),
        Row("\$EA", 0xE0, 0, 0, 0x10000),
        Row("\$LOGGED_UTILITY_STREAM", 0x100, 0x80, 0, 0x10000),
    )

    class Plan(
        val driveBytes: Long,
        val sector: Int,
        val partitionOffset: Long,
        val partitionBytes: Long,
        val clusterBytes: Int,
        val clusterCount: Long,
        val recordBytes: Int,
        val mftOffset: Long,
        val mftRecords: Int,
        /** Everything but file data, in offset order, no overlaps. */
        val regions: List<Fat32.Region>,
        val files: List<Fat32.Placed>,
        /** Names left out because an earlier file has the same one, or Windows keeps it. */
        val skipped: List<String>,
        val inputs: Int,
    )

    // ---------------------------------------------------------------- names and order

    /** $UpCase as Windows has it (65536 upper-case code units), kept zlib-compressed. */
    private val upcaseBytes: ByteArray by lazy { unpackUpcase(Ntfs::class.java.getResourceAsStream("/ntfs_upcase.bin")) }

    internal fun unpackUpcase(packed: InputStream?): ByteArray =
        InflaterInputStream(packed ?: throw IOException("The NTFS table is missing from the app")).use { it.readBytes() }

    private val upcaseTable: CharArray by lazy {
        CharArray(0x10000).also { le(upcaseBytes).asCharBuffer().get(it) }
    }

    /** NTFS file name order: UTF-16 units upper-cased by $UpCase, a shorter name first. */
    private fun collationKey(name: String) = String(CharArray(name.length) { upcaseTable[name[it].code] })

    /**
     * FAT32's "same name without case", a whole code point at a time as the desktop does it
     * (a character whose upper case is more than one character stays as it is).
     */
    private fun foldKey(name: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < name.length) {
            val n = Character.charCount(name.codePointAt(i))
            val c = name.substring(i, i + n)
            val up = c.uppercase(Locale.ROOT)
            out.append(if (up.codePointCount(0, up.length) == 1) up else c)
            i += n
        }
        return out.toString()
    }

    private fun reserved(name: String): Boolean {
        val base = name.substringBefore('.').trimEnd(' ')
        return base.all { it.code < 128 } && base.uppercase(Locale.ROOT) in RESERVED_NAMES
    }

    private fun refusal(name: String) = "Windows keeps the name $name for itself. Give the file another name."

    /** Refuses [name] (already cleaned) when Windows keeps it for a device: exFAT takes it, Windows doesn't. */
    internal fun refuseDeviceName(name: String) = require(!reserved(name)) { refusal(name) }

    /** Refuses a name [plan] would leave out for good: a device's, or one of NTFS's own files'. */
    internal fun refuseName(raw: String) {
        val name = Fat32.clean(raw)
        refuseDeviceName(name)
        require(SYSTEM_NAMES.none { foldKey(it) == foldKey(name) || collationKey(it) == collationKey(name) }) { refusal(name) }
    }

    private class Kept(val source: Int, val name: String, val size: Long)

    /** The same cleaning as FAT32, no two names that NTFS itself would take for one, none that Windows keeps. */
    private fun names(files: List<Pair<String, Long>>): Pair<List<Kept>, List<String>> {
        val seen = SYSTEM_NAMES.mapTo(HashSet()) { foldKey(it) }
        val folded = SYSTEM_NAMES.mapTo(HashSet()) { collationKey(it) }
        val kept = ArrayList<Kept>()
        val skipped = ArrayList<String>()
        files.forEachIndexed { i, (raw, size) ->
            val name = Fat32.clean(raw)
            if (reserved(name) || foldKey(name) in seen || collationKey(name) in folded) {
                skipped.add(name)
            } else {
                require(name.length <= 255) { "The name ${name.substring(0, name.offsetByCodePoints(0, minOf(40, name.codePointCount(0, name.length))))}... is too long." }
                seen.add(foldKey(name))
                folded.add(collationKey(name))
                kept.add(Kept(i, name, size))
            }
        }
        return kept to skipped
    }

    // ---------------------------------------------------------------- small pieces

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    /** [size] bytes, little-endian, filled in by [fill]; the rest stays zero. */
    private inline fun bytes(size: Int, fill: ByteBuffer.() -> Unit) = ByteArray(size).also { le(it).fill() }

    private fun ByteBuffer.u8(v: Int) = put(v.toByte())
    private fun ByteBuffer.u16(v: Int) = putShort(v.toShort())
    private fun ByteBuffer.u32(v: Int) = putInt(v)
    private fun ByteBuffer.u64(v: Long) = putLong(v)
    private fun ByteBuffer.skip(n: Int) {
        position(position() + n)
    }

    private fun utf16(s: String) = s.toByteArray(Charsets.UTF_16LE)

    private fun join(parts: List<ByteArray>): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    private fun up(v: Int, to: Int) = (v + to - 1) / to * to
    private fun up(v: Long, to: Long) = (v + to - 1) / to * to

    /** The fewest little-endian bytes that hold [v] as a signed number. */
    private fun signed(v: Long): ByteArray {
        var n = 1
        while (n < 8 && (v < -(1L shl (8 * n - 1)) || v >= 1L shl (8 * n - 1))) n++
        return ByteArray(n) { (v shr (8 * it)).toByte() }
    }

    /** The mapping pairs of one run; a null [lcn] is a hole. */
    private fun run(lcn: Long?, clusters: Long): ByteArray {
        val length = signed(clusters)
        val offset = if (lcn == null) ByteArray(0) else signed(lcn)
        return byteArrayOf((offset.size shl 4 or length.size).toByte()) + length + offset + byteArrayOf(0)
    }

    private fun resident(type: Int, value: ByteArray, name: String = "", indexed: Boolean = false): ByteArray {
        val raw = utf16(name)
        val at = up(24 + raw.size, 8)
        val size = up(at + value.size, 8)
        return bytes(size) {
            u32(type).u32(size).u8(0).u8(name.length).u16(24).u16(0).u16(0).u32(value.size).u16(at).u8(if (indexed) 1 else 0)
        }.also {
            raw.copyInto(it, 24)
            value.copyInto(it, at)
        }
    }

    private fun nonresident(type: Int, lcn: Long?, clusters: Long, size: Long, name: String = "", initialized: Long = size): ByteArray {
        val raw = utf16(name)
        val at = up(64 + raw.size, 8)
        val runs = run(lcn, clusters)
        val length = up(at + runs.size, 8)
        return bytes(length) {
            u32(type).u32(length).u8(1).u8(name.length).u16(64).u16(0).u16(0).u64(0).u64(clusters - 1)
            u16(at).u16(0).u32(0).u64(clusters * CLUSTER).u64(size).u64(initialized)
        }.also {
            raw.copyInto(it, 64)
            runs.copyInto(it, at)
        }
    }

    /** The update sequence: the last two bytes of every 512 move into the array. */
    private fun fixup(block: ByteArray, usa: Int): ByteArray {
        block[usa] = 1
        block[usa + 1] = 0
        for (i in 0 until block.size / 512) {
            val end = i * 512 + 510
            block.copyInto(block, usa + 2 + i * 2, end, end + 2)
            block[end] = 1
            block[end + 1] = 0
        }
        return block
    }

    private fun sequence(number: Int) = if (number in 1..23) number else 1

    private fun ref(number: Int) = number.toLong() or (sequence(number).toLong() shl 48)

    /** One MFT record, or null if the attributes don't fit in it. */
    private fun mftRecord(size: Int, number: Int, flags: Int, attrs: List<ByteArray>, links: Int = 0): ByteArray? {
        val count = size / 512 + 1
        val first = up(0x30 + 2 * count, 8)
        attrs.forEachIndexed { id, a -> le(a).putShort(14, id.toShort()) }
        val body = join(attrs + byteArrayOf(-1, -1, -1, -1, 0, 0, 0, 0))
        if (first + body.size > size) return null
        val out = bytes(size) {
            put("FILE".toByteArray(Charsets.US_ASCII))
            u16(0x30).u16(count).u64(0).u16(sequence(number)).u16(links).u16(first).u16(flags)
            u32(first + body.size).u32(size).u64(0).u16(attrs.size).u16(0).u32(number)
        }
        body.copyInto(out, first)
        return fixup(out, 0x30)
    }

    // ---------------------------------------------------------------- security ($Secure)

    internal class Ace(val sid: ByteArray, val mask: Int, val flags: Int = 0)

    /** Self-relative: header, access list, owner, group. */
    internal fun securityDescriptor(owner: ByteArray, aces: List<Ace>): ByteArray {
        val entries = join(aces.map { a -> bytes(8) { u8(0).u8(a.flags).u16(8 + a.sid.size).u32(a.mask) } + a.sid })
        val acl = bytes(8) { u8(2).u8(0).u16(8 + entries.size).u16(aces.size).u16(0) } + entries
        val at = 20 + acl.size
        return bytes(20) { u8(1).u8(0).u16(0x8004).u32(at).u32(at + owner.size).u32(0).u32(20) } + acl + owner + owner
    }

    internal fun securityHash(sd: ByteArray): Int {
        val words = le(sd)
        var h = 0
        while (words.remaining() >= 4) h = words.getInt() + h.rotateLeft(3)
        return h
    }

    private fun viewEntry(key: ByteArray, data: ByteArray, pad: ByteArray = ByteArray(0)): ByteArray {
        val length = up(16 + key.size + data.size + pad.size, 8)
        val head = bytes(16) { u16(16 + key.size).u16(data.size).u32(0).u16(length).u16(key.size) }
        return (head + key + data + pad).copyOf(length)
    }

    private val VIEW_END = bytes(16) {
        skip(8)
        u16(16).u16(0).u16(2)
    }

    private fun indexRoot(type: Int, collation: Int, entries: ByteArray, large: Boolean = false): ByteArray {
        val size = 16 + entries.size
        return bytes(32) {
            u32(type).u32(collation).u32(INDEX_BLOCK).u8(1).skip(3)
            u32(16).u32(size).u32(size).u8(if (large) 1 else 0)
        } + entries
    }

    private class Secure(val sds: ByteArray, val sdh: ByteArray, val sii: ByteArray)

    /** The $SDS stream, whose second copy sits at 256 KiB, and the $SDH and $SII roots. */
    private fun secure(): Secure {
        class Info(val hash: Int, val id: Int, val bytes: ByteArray)
        val descriptors = listOf(
            SEC_READ to securityDescriptor(ADMINS, listOf(Ace(SYSTEM, 0x120089), Ace(ADMINS, 0x120089))),
            SEC_WRITE to securityDescriptor(ADMINS, listOf(Ace(SYSTEM, 0x12019F), Ace(ADMINS, 0x12019F))),
            SEC_ALL to securityDescriptor(ADMINS, listOf(Ace(EVERYONE, 0x1F01FF, 3))),
        )
        val stream = ByteArrayOutputStream()
        val infos = descriptors.map { (id, sd) ->
            stream.write(ByteArray(up(stream.size(), 16) - stream.size()))
            val hash = securityHash(sd)
            val at = stream.size().toLong()
            val info = bytes(20) { u32(hash).u32(id).u64(at).u32(20 + sd.size) }
            stream.write(info)
            stream.write(sd)
            Info(hash, id, info)
        }
        val once = stream.toByteArray()
        val sds = once.copyOf(0x40000) + once
        val byHash = infos.sortedWith(compareBy<Info> { it.hash.toUInt() }.thenBy { it.id })
        val sdh = join(byHash.map { i -> viewEntry(bytes(8) { u32(i.hash).u32(i.id) }, i.bytes, utf16("II")) })
        val sii = join(infos.map { i -> viewEntry(bytes(4) { u32(i.id) }, i.bytes) })
        return Secure(sds, indexRoot(0, 0x12, sdh + VIEW_END), indexRoot(0, 0x10, sii + VIEW_END))
    }

    /** The $O and $Q roots: the default entry and the administrators', nothing limited. */
    private fun quota(time: Long): Pair<ByteArray, ByteArray> {
        fun limits(sid: ByteArray) = bytes(48) { u32(2).u32(1).u64(0).u64(time).u64(-1).u64(-1).u64(0) } + sid
        val o = viewEntry(ADMINS, bytes(4) { u32(256) })
        val q = viewEntry(bytes(4) { u32(1) }, limits(ByteArray(0))) + viewEntry(bytes(4) { u32(256) }, limits(ADMINS))
        return indexRoot(0, 0x11, o + VIEW_END) to indexRoot(0, 0x10, q + VIEW_END)
    }

    // ---------------------------------------------------------------- the folder index

    /** A $FILE_NAME value: also the key of a folder index entry. */
    private fun nameValue(parent: Int, name: String, space: Int, allocated: Long, size: Long, attrs: Int, time: Long) =
        bytes(66) {
            u64(ref(parent)).u64(time).u64(time).u64(time).u64(time).u64(allocated).u64(size)
            u32(attrs).u32(0).u8(name.length).u8(space)
        } + utf16(name)

    /** A folder index entry and, with [child], the block holding what sorts before it. */
    private class Item(val ref: Long, val key: ByteArray, val child: Long?) {
        val length get() = up(16 + key.size, 8) + (if (child == null) 0 else 8)

        /** An empty key is the node's end entry. */
        fun bytes(): ByteArray {
            val n = length
            val out = ByteArray(n)
            val flags = (if (key.isEmpty()) 2 else 0) or (if (child == null) 0 else 1)
            le(out).u64(ref).u16(n).u16(key.size).u16(flags)
            key.copyInto(out, 16)
            if (child != null) le(out).putLong(n - 8, child)
            return out
        }
    }

    private fun end(child: Long?) = Item(0, ByteArray(0), child)

    private fun nodeBytes(items: List<Item>, last: Long?) = join((items + end(last)).map { it.bytes() })

    private fun indexBlock(vcn: Int, items: List<Item>, last: Long?): ByteArray {
        val entries = nodeBytes(items, last)
        val out = bytes(INDEX_BLOCK) {
            put("INDX".toByteArray(Charsets.US_ASCII))
            u16(0x28).u16(INDEX_BLOCK / 512 + 1).u64(0).u64(vcn.toLong())
            u32(0x40 - 24).u32(0x40 - 24 + entries.size).u32(INDEX_BLOCK - 24).u8(if (last != null) 1 else 0)
        }
        entries.copyInto(out, 0x40)
        return fixup(out, 0x28)
    }

    /**
     * Fills one level of index blocks. Returns the entries that move up (each pointing at the block
     * before it) and the block after the last of them.
     */
    private fun split(items: List<Item>, last: Long?, blocks: MutableList<ByteArray>): Pair<List<Item>, Long> {
        val room = INDEX_BLOCK - 0x40
        val up = ArrayList<Item>()
        var i = 0
        while (true) {
            var used = end(last).length
            var j = i
            while (j < items.size && used + items[j].length <= room) used += items[j++].length
            val vcn = blocks.size
            if (j == items.size) {
                blocks.add(indexBlock(vcn, items.subList(i, items.size), last))
                return up to vcn.toLong()
            }
            if (j == items.size - 1) j-- // the last block must not be empty
            blocks.add(indexBlock(vcn, items.subList(i, j), items[j].child))
            up.add(Item(items[j].ref, items[j].key, vcn.toLong()))
            i = j + 1
        }
    }

    // ---------------------------------------------------------------- plan

    /** A bitmap of [size] bytes with the first [count] bits set. */
    private fun bits(count: Long, size: Int): ByteArray {
        val out = ByteArray(size)
        val whole = (count / 8).toInt()
        out.fill(-1, 0, whole)
        if (count % 8 != 0L) out[whole] = ((1 shl (count % 8).toInt()) - 1).toByte()
        return out
    }

    private fun setBit(map: ByteArray, n: Int) {
        map[n / 8] = (map[n / 8].toInt() or (1 shl n % 8)).toByte()
    }

    /**
     * Where every byte goes. [files] are (name, size); [volumeId] is 64 random bits; the time stamps
     * are [now] in UTC. Refusals are IllegalArgumentException.
     */
    fun plan(driveBytes: Long, sector: Int, files: List<Pair<String, Long>>, volumeId: Long, now: Instant): Plan {
        require(sector == 512 || sector == 4096) { "This drive uses $sector-byte sectors, which this app can't set up." }
        require(driveBytes <= MAX_DRIVE) { TOO_BIG }
        require(driveBytes >= MIN_DRIVE) { TOO_SMALL }
        val partition = driveBytes / CLUSTER * CLUSTER - MIB
        val total = partition / sector - 1 // the partition's last sector holds the boot sector's copy
        val count = total / (CLUSTER / sector)
        val time = (now.epochSecond + 11_644_473_600L) * 10_000_000 // since 1601, whole seconds
        val rec = maxOf(1024, sector)
        val (kept, skipped) = names(files)

        // Clusters, one after another: boot, MFT bitmap, MFT, its mirror, log, tables, bitmap,
        // folder index, then the files.
        val records = up(FIRST_FILE + kept.size, maxOf(1, CLUSTER / rec))
        val mftBitsSize = up((records + 7) / 8, 8)
        val mftBitsClusters = maxOf(2, up(mftBitsSize, CLUSTER) / CLUSTER)
        require(records.toLong() * rec <= MAX_MFT) { NO_FIT }
        val mftClusters = (up(records.toLong() * rec, CLUSTER.toLong()) / CLUSTER).toInt()
        val mirrorSize = maxOf(CLUSTER, 4 * rec)
        val logSize = ((if (partition < 1024 * MIB) 2 else 4) * MIB).toInt()
        val secure = secure()
        val bitmapSize = up((count + 7) / 8, 8L)

        val sizes = intArrayOf(
            2, mftBitsClusters, mftClusters, mirrorSize / CLUSTER, logSize / CLUSTER, 1,
            up(secure.sds.size, CLUSTER) / CLUSTER, 32, (up(bitmapSize, CLUSTER.toLong()) / CLUSTER).toInt(),
        )
        val starts = sizes.runningFold(0L) { at, n -> at + n }
        val (bootAt, mftBitsAt, mftAt, mirrorAt, logAt) = starts
        val attrdefAt = starts[5]
        val sdsAt = starts[6]
        val upcaseAt = starts[7]
        val bitmapAt = starts[8]
        val indexAt = starts[9]

        // Each size is checked on its own first, so that the sum can't wrap around.
        val need = kept.map {
            require(it.size in 0..driveBytes) { NO_FIT }
            (it.size + CLUSTER - 1) / CLUSTER
        }
        var wanted = indexAt
        for (n in need) {
            wanted += n
            require(wanted <= count) { NO_FIT }
        }

        // ---- the root folder's entries, in NTFS order
        /** (clusters, size) as the record's name attribute says them. */
        fun systemData(number: Int): Pair<Long, Long> = when (number) {
            MFT -> mftClusters.toLong() to records.toLong() * rec
            MIRR -> sizes[3].toLong() to mirrorSize.toLong()
            LOGFILE -> sizes[4].toLong() to logSize.toLong()
            ATTRDEF -> 1L to 2560L
            BITMAP -> sizes[8].toLong() to bitmapSize
            BOOT -> 2L to 8192L
            UPCASE -> 32L to 131072L
            else -> 0L to 0L
        }
        fun systemAttrs(number: Int) = HIDDEN_SYSTEM or
            (if (number == ROOT || number == EXTEND) DIRECTORY_BIT else 0) or (if (number == SECURE) VIEW_BIT else 0)

        val keys = SYSTEM_NAMES.mapIndexed { n, name ->
            val (clusters, size) = systemData(n)
            nameValue(ROOT, name, WIN32_AND_DOS, clusters * CLUSTER, size, systemAttrs(n), time)
        }
        val folder = ArrayList<Pair<String, Item>>()
        SYSTEM_NAMES.forEachIndexed { n, name -> folder.add(collationKey(name) to Item(ref(n), keys[n], null)) }
        val fileKeys = kept.mapIndexed { k, f ->
            nameValue(ROOT, f.name, WIN32, need[k] * CLUSTER, f.size, ARCHIVE, time).also {
                folder.add(collationKey(f.name) to Item(ref(FIRST_FILE + k), it, null))
            }
        }
        var items: List<Item> = folder.sortedBy { it.first }.map { it.second }

        fun std(attrs: Int, security: Int) = resident(
            SI,
            bytes(72) {
                u64(time).u64(time).u64(time).u64(time).u32(attrs)
                skip(12)
                u32(0).u32(security)
            },
        )
        fun named(key: ByteArray) = resident(FILE_NAME, key, indexed = true)

        // ---- the root folder: all in its record if it fits, else a tree of index blocks
        val blocks = ArrayList<ByteArray>()
        var last: Long? = null
        fun rootRecord(): ByteArray? {
            val attrs = arrayListOf(
                std(HIDDEN_SYSTEM, SEC_ALL),
                named(keys[ROOT]),
                resident(INDEX_ROOT, indexRoot(FILE_NAME, 1, nodeBytes(items, last), last != null), "\$I30"),
            )
            if (blocks.isNotEmpty()) {
                val n = blocks.size.toLong()
                attrs.add(nonresident(INDEX_ALLOCATION, indexAt, n, n * INDEX_BLOCK, "\$I30"))
                attrs.add(resident(BITMAP_ATTR, bits(n, up((blocks.size + 7) / 8, 8)), "\$I30"))
            }
            return mftRecord(rec, ROOT, IN_USE or IS_DIRECTORY, attrs, links = 1)
        }
        var root = rootRecord()
        while (root == null) {
            val before = blocks.size
            val (moved, after) = split(items, last, blocks)
            items = moved
            last = after
            root = rootRecord()
            // so many blocks that their bitmap fills the record
            require(root != null || blocks.size != before + 1) { NO_FIT }
        }

        val used = indexAt + blocks.size
        var next = used
        val extents = ArrayList<Long>()
        val placed = kept.mapIndexed { k, f ->
            extents.add(next)
            val offset = if (need[k] > 0) MIB + next * CLUSTER else 0L
            next += need[k]
            Fat32.Placed(f.source, f.name, f.size, offset)
        }
        val taken = next
        require(taken <= count) { NO_FIT }

        // ---- the records
        fun record(
            number: Int,
            security: Int,
            extra: List<ByteArray>,
            flags: Int = IN_USE,
            name: String = "",
            parent: Int = ROOT,
        ): ByteArray {
            val system = number < SYSTEM_NAMES.size
            val attrs = if (system) systemAttrs(number) else HIDDEN_SYSTEM or ARCHIVE or VIEW_BIT
            val key = if (system) keys[number] else nameValue(parent, name, WIN32_AND_DOS, 0, 0, attrs, time)
            val head = listOf(std(attrs and DIRECTORY_BIT.inv(), security), named(key))
            return mftRecord(rec, number, flags, head + extra, links = 1)!!
        }
        fun stream(lcn: Long, number: Int): ByteArray {
            val (clusters, size) = systemData(number)
            return nonresident(DATA, lcn, clusters, size)
        }
        fun empty() = resident(DATA, ByteArray(0))

        val mft = arrayOfNulls<ByteArray>(records)
        mft[MFT] = record(
            MFT, SEC_READ,
            listOf(stream(mftAt, MFT), nonresident(BITMAP_ATTR, mftBitsAt, mftBitsClusters.toLong(), mftBitsSize.toLong())),
        )
        mft[MIRR] = record(MIRR, SEC_READ, listOf(stream(mirrorAt, MIRR)))
        mft[LOGFILE] = record(LOGFILE, SEC_READ, listOf(stream(logAt, LOGFILE)))
        mft[VOLUME] = record(
            VOLUME, SEC_WRITE,
            listOf(resident(VOLUME_NAME, utf16(LABEL)), resident(VOLUME_INFO, bytes(12) { u64(0).u8(3).u8(1) }), empty()),
        )
        mft[ATTRDEF] = record(ATTRDEF, SEC_READ, listOf(stream(attrdefAt, ATTRDEF)))
        mft[ROOT] = root
        mft[BITMAP] = record(BITMAP, SEC_READ, listOf(stream(bitmapAt, BITMAP)))
        mft[BOOT] = record(BOOT, SEC_READ, listOf(stream(bootAt, BOOT)))
        mft[BADCLUS] = record(
            BADCLUS, SEC_READ,
            listOf(empty(), nonresident(DATA, null, count, count * CLUSTER, "\$Bad", initialized = 0)),
        )
        mft[SECURE] = record(
            SECURE, SEC_WRITE,
            listOf(
                nonresident(DATA, sdsAt, sizes[6].toLong(), secure.sds.size.toLong(), "\$SDS"),
                resident(INDEX_ROOT, secure.sdh, "\$SDH"),
                resident(INDEX_ROOT, secure.sii, "\$SII"),
            ),
            flags = IN_USE or VIEW_INDEX,
        )
        mft[UPCASE] = record(UPCASE, SEC_READ, listOf(stream(upcaseAt, UPCASE)))

        val children = listOf(OBJID to "\$ObjId", QUOTA to "\$Quota", REPARSE to "\$Reparse") // in NTFS order
        val inside = children.map { (n, name) ->
            Item(ref(n), nameValue(EXTEND, name, WIN32_AND_DOS, 0, 0, HIDDEN_SYSTEM or ARCHIVE or VIEW_BIT, time), null)
        }
        mft[EXTEND] = record(
            EXTEND, SEC_WRITE,
            listOf(resident(INDEX_ROOT, indexRoot(FILE_NAME, 1, nodeBytes(inside, null)), "\$I30")),
            flags = IN_USE or IS_DIRECTORY,
        )
        val (quotaO, quotaQ) = quota(time)
        fun views(number: Int) = when (number) {
            QUOTA -> listOf(resident(INDEX_ROOT, quotaO, "\$O"), resident(INDEX_ROOT, quotaQ, "\$Q"))
            OBJID -> listOf(resident(INDEX_ROOT, indexRoot(0, 0x13, VIEW_END), "\$O"))
            else -> listOf(resident(INDEX_ROOT, indexRoot(0, 0x13, VIEW_END), "\$R"))
        }
        for ((n, name) in children) {
            mft[n] = record(n, SEC_WRITE, views(n), flags = IN_USE or IN_EXTEND or VIEW_INDEX, name = name, parent = EXTEND)
        }
        for (n in 12 until 16) { // held back for later versions of NTFS
            mft[n] = mftRecord(rec, n, IN_USE, listOf(std(HIDDEN_SYSTEM, SEC_READ), empty()))
        }
        kept.forEachIndexed { k, f ->
            val data = if (need[k] > 0) nonresident(DATA, extents[k], need[k], f.size) else empty()
            mft[FIRST_FILE + k] = mftRecord(rec, FIRST_FILE + k, IN_USE, listOf(std(ARCHIVE, SEC_ALL), named(fileKeys[k]), data), links = 1)
        }
        val mftBits = ByteArray(mftBitsClusters * CLUSTER)
        val mftData = ByteArray(mftClusters * CLUSTER)
        for (n in 0 until records) {
            // 16 to 23 are reserved: left empty and clear, as mkntfs leaves them
            if (mft[n] != null) setBit(mftBits, n)
            (mft[n] ?: mftRecord(rec, n, 0, emptyList())!!).copyInto(mftData, n * rec)
        }

        // ---- the other system files
        val attrdef = ByteArray(CLUSTER)
        ATTRIBUTES.forEachIndexed { i, a ->
            utf16(a.name).copyInto(attrdef, i * 160)
            le(attrdef).apply { position(i * 160 + 128) }.u32(a.type).u32(0).u32(0).u32(a.flags).u64(a.low).u64(a.high)
        }
        val bitmap = bits(taken, sizes[8] * CLUSTER)
        for (n in count until bitmapSize * 8) setBit(bitmap, n.toInt()) // bits past the last cluster count as used
        val boot = bytes(sector) {
            put(byteArrayOf(0xEB.toByte(), 0x52, 0x90.toByte()))
            put("NTFS    ".toByteArray(Charsets.US_ASCII))
            u16(sector).u8(CLUSTER / sector).skip(7)
            u8(0xF8).skip(2)
            u16(63).u16(255).u32((MIB / sector).toInt()).skip(4)
            u32(0x00800080).u64(total).u64(mftAt).u64(mirrorAt)
            u8(if (rec == CLUSTER) 1 else -rec.countTrailingZeroBits()) // negative: 2 to that power
            skip(3)
            u8(INDEX_BLOCK / CLUSTER).skip(3)
            u64(volumeId)
        }
        byteArrayOf(-6, -12, -21, -3).copyInto(boot, 84) // FA F4 EB FD: not bootable, stop
        boot[510] = 0x55
        boot[511] = 0xAA.toByte()

        val diskId = (volumeId.toInt() xor (volumeId ushr 32).toInt()).let { if (it == 0) 1 else it }
        val head = ByteArray(MIB.toInt()) // the first 1 MiB: old tables gone, the new one in sector 0
        le(head).putInt(440, diskId)
        byteArrayOf(0, -2, -1, -1, 7, -2, -1, -1).copyInto(head, 446)
        le(head).putInt(454, (MIB / sector).toInt()).putInt(458, (partition / sector).toInt())
        head[510] = 0x55
        head[511] = 0xAA.toByte()

        val regions = arrayListOf(Fat32.Region(0, head))
        fun add(lcn: Long, data: ByteArray) {
            if (data.isNotEmpty()) regions.add(Fat32.Region(MIB + lcn * CLUSTER, data))
        }
        add(bootAt, boot.copyOf(8192))
        add(mftBitsAt, mftBits)
        add(mftAt, mftData)
        add(mirrorAt, mftData.copyOf(4 * rec).copyOf(mirrorSize))
        add(logAt, ByteArray(logSize) { -1 })
        add(attrdefAt, attrdef)
        add(sdsAt, secure.sds.copyOf(sizes[6] * CLUSTER))
        add(upcaseAt, upcaseBytes.copyOf())
        add(bitmapAt, bitmap)
        add(indexAt, join(blocks))
        // The drive's last sectors, less whatever is in use there; the boot sector's copy is among them.
        val last33 = driveBytes / sector * sector
        val tail = maxOf(last33 - TAIL.toLong() * sector, MIB + taken * CLUSTER)
        val lastSectors = ByteArray((last33 - tail).toInt())
        boot.copyInto(lastSectors, (MIB + partition - sector - tail).toInt())
        regions.add(Fat32.Region(tail, lastSectors))
        return Plan(driveBytes, sector, MIB, partition, CLUSTER, count, rec, MIB + mftAt * CLUSTER, records, regions, placed, skipped, files.size)
    }

    // ---------------------------------------------------------------- write and read back

    /** Puts the plan on the drive as [Fat32.write] does: files checked first, then the tables, then each file, flush, read back. */
    fun write(
        dev: BlockDevice,
        p: Plan,
        sources: List<() -> InputStream>,
        stage: StageFn,
        log: LogFn,
        cancel: () -> Boolean,
        /** Read the drive back and compare (off only by the Labs setting). */
        verify: Boolean = true,
    ) {
        val say: LogFn = { line ->
            val left = line.removePrefix("Left out ").substringBeforeLast(": ")
            log(
                when {
                    line.startsWith("Making a ") -> line.replace(" FAT32 ", " NTFS ")
                    line.startsWith("Left out ") && reserved(left) -> "Left out $left: Windows keeps that name for itself"
                    else -> line
                },
            )
        }
        // The writer uses nothing of the FAT32 fields, so those are zero.
        val same = Fat32.Plan(p.driveBytes, p.sector, p.partitionOffset, p.partitionBytes, p.clusterBytes, p.clusterCount, 0, 0, 0, p.regions, p.files, p.skipped, p.inputs)
        Fat32.write(dev, same, sources, stage, say, cancel, verify)
    }

    // ---------------------------------------------------------------- reader

    /** [offset] is where the data starts on the drive (0 for an empty file). */
    class Entry(val name: String, val size: Long, val offset: Long)

    private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF
    private fun u16(b: ByteArray, at: Int) = le(b).getShort(at).toInt() and 0xFFFF

    private fun unfix(raw: ByteArray, magic: String): ByteArray {
        val out = raw.copyOf()
        val usa = u16(out, 4)
        if (String(out, 0, 4, Charsets.US_ASCII) != magic || (u16(out, 6) - 1) * 512 != out.size) throw IOException(NOT_NTFS)
        for (i in 0 until out.size / 512) {
            val end = i * 512 + 510
            if (out[end] != out[usa] || out[end + 1] != out[usa + 1]) throw IOException(DAMAGED_DRIVE)
            raw.copyInto(out, end, usa + 2 + i * 2, usa + 4 + i * 2)
        }
        return out
    }

    private fun attributes(record: ByteArray): Map<Pair<Int, String>, ByteArray> {
        val out = HashMap<Pair<Int, String>, ByteArray>()
        var at = u16(record, 20)
        while (le(record).getInt(at) != -1) {
            val a = record.copyOfRange(at, at + le(record).getInt(at + 4))
            out[le(a).getInt(0) to String(a, u16(a, 10), 2 * u8(a, 9), Charsets.UTF_16LE)] = a
            at += a.size
        }
        return out
    }

    private fun value(attr: ByteArray): ByteArray {
        val at = u16(attr, 20)
        return attr.copyOfRange(at, at + le(attr).getInt(16))
    }

    /** Where a non-resident attribute made here (one run) starts. */
    private fun firstLcn(attr: ByteArray): Long {
        val at = u16(attr, 32)
        val n = u8(attr, at) and 15
        val m = u8(attr, at) shr 4
        var out = if (m > 0 && attr[at + n + m] < 0) -1L else 0L
        for (i in m downTo 1) out = out shl 8 or u8(attr, at + n + i).toLong()
        return out
    }

    /** The files in the top folder of a drive made here, in folder order. */
    fun readVolume(dev: BlockDevice): List<Entry> {
        val bs = dev.blockSize
        fun read(offset: Long, length: Int) = ByteArray(length).also { dev.read(offset / bs, length / bs, it) }

        val start = le(read(0, bs)).getInt(454).toUInt().toLong() * bs
        val boot = read(start, bs)
        if (String(boot, 3, 8, Charsets.US_ASCII) != "NTFS    ") throw IOException(NOT_NTFS)
        val cluster = u16(boot, 11) * u8(boot, 13)
        val mft = start + le(boot).getLong(48) * cluster
        val rec = if (u8(boot, 64) > 127) 1 shl (256 - u8(boot, 64)) else u8(boot, 64) * cluster
        fun record(number: Long) = attributes(unfix(read(mft + number * rec, rec), "FILE"))

        val root = record(ROOT.toLong())
        val allocation = root[INDEX_ALLOCATION to "\$I30"]
        val out = ArrayList<Entry>()

        fun entry(ref: Long, key: ByteArray) {
            val number = ref and 0xFFFFFFFFFFFFL
            if (number < FIRST_FILE) return
            val name = String(key, 66, 2 * u8(key, 64), Charsets.UTF_16LE)
            val data = record(number).getValue(DATA to "")
            if (data[8] != 0.toByte()) {
                out.add(Entry(name, le(data).getLong(48), start + firstLcn(data) * cluster))
            } else {
                out.add(Entry(name, value(data).size.toLong(), 0))
            }
        }

        fun walk(entries: ByteArray, depth: Int) {
            var at = 0
            while (true) {
                val length = u16(entries, at + 8)
                val flags = u16(entries, at + 12)
                if (flags and 1 != 0) {
                    val vcn = le(entries).getLong(at + length - 8)
                    if (depth > 32 || allocation == null) throw IOException("The folder index loops")
                    val block = unfix(read(start + (firstLcn(allocation) + vcn) * cluster, INDEX_BLOCK), "INDX")
                    val first = le(block).getInt(24)
                    walk(block.copyOfRange(24 + first, 24 + le(block).getInt(28)), depth + 1)
                }
                if (flags and 2 != 0) return
                entry(le(entries).getLong(at), entries.copyOfRange(at + 16, at + 16 + u16(entries, at + 10)))
                at += length
            }
        }

        val top = value(root.getValue(INDEX_ROOT to "\$I30"))
        walk(top.copyOfRange(32, top.size), 0)
        return out
    }
}
