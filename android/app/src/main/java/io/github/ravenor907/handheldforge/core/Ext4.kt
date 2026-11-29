package io.github.ravenor907.handheldforge.core

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * "Format drive": one ext4 partition across the whole drive, with optional files in its top folder.
 * The phone has no formatter for a USB drive, so the file system is written here, from the published
 * description of the format ("ext4 Data Structures and Algorithms" in the kernel's documentation).
 * [plan] is pure (no reading or writing), [write] puts a plan on a drive and reads it back.
 * android/ci/ext4-check.sh checks the result with e2fsck, dumpe2fs and debugfs.
 *
 * The layout, and every choice in it:
 *
 *  - Drive: 64 MiB to 2 TiB (the most an MBR can describe with 512-byte sectors). Sectors of 512 or
 *    4096 bytes.
 *  - MBR in sector 0: one partition, type 0x83 (Linux), from 1 MiB to the drive's end rounded down
 *    to 4096. The disk signature is the first four bytes of the UUID. The first 1 MiB is otherwise
 *    zeroed, and so are the drive's last 33 sectors, so no old partition table survives.
 *  - Blocks of 4096 bytes, 32768 blocks per group (128 MiB), inodes of 256 bytes, one inode for
 *    every 64 KiB (2048 per group; a drive of one group has as many as its size gives, in whole
 *    table blocks). A last group too short for its own tables plus 50 blocks is left out.
 *  - No journal: a USB data drive. It still mounts as ext4.
 *  - No blocks reserved for root: the whole drive is for the person's files.
 *  - Features: filetype, extent, sparse_super, large_file, huge_file, dir_nlink, extra_isize and
 *    uninit_bg. No metadata_csum, no 64bit, no dir_index, no flex_bg.
 *  - Superblock and group descriptor copies in groups 0, 1 and the powers of 3, 5 and 7. No space
 *    is reserved for growing the file system.
 *  - Each group holds its own block bitmap, inode bitmap and inode table, after the superblock copy
 *    if it has one.
 *  - uninit_bg: a group with no inodes in use is INODE_UNINIT, so its bitmap and table are never
 *    written (Linux zeroes the table later, by itself); one with no data is BLOCK_UNINIT, except the
 *    first and last. A group with inodes in use gets its whole table written and is INODE_ZEROED.
 *    Every descriptor carries its crc16.
 *  - Inodes 1 to 10 are reserved, 2 is the top folder, 11 is lost+found, files start at 12.
 *  - The top folder has mode 0777, so anyone can copy files onto the drive on any Linux PC without
 *    a password. lost+found is 0700 and four blocks long, as mkfs makes it. Files are 0644. All
 *    belong to user and group 0.
 *  - Folders are plain lists of entries, block after block.
 *  - Data is handed out from the front of the drive: top folder, lost+found, then each file. A file
 *    lies in order and stops only for the next group's tables, then carries on, so it has one extent
 *    per group it touches. More than 4 extents need one level of index (up to 4 blocks of 340
 *    extents, about 170 GB a file; bigger is refused). The index blocks follow the file's data.
 *  - Label "USB DRIVE". The UUID and the time come in as arguments, so the same arguments give the
 *    same bytes.
 */
object Ext4 {
    const val LABEL = "USB DRIVE"
    private const val MIB = 1L shl 20
    private const val BLOCK = 4096
    private const val PER_GROUP = 32768
    private const val INODE = 256
    private const val PER_TABLE_BLOCK = BLOCK / INODE
    private const val DESC = 32
    private const val ROOT = 2
    private const val LOST = 11
    private const val FIRST_FILE = 12
    private const val LOST_BLOCKS = 4
    private const val IN_INODE = 4 // extents, or index entries, that fit in the inode
    private const val PER_LEAF = (BLOCK - 12) / 12
    private const val TAIL = 33 // sectors at the drive's end, where an old GPT keeps its copy
    private const val MIN_DRIVE = 64 * MIB
    private const val MAX_DRIVE = 1L shl 41

    private const val INODE_UNINIT = 1
    private const val BLOCK_UNINIT = 2
    private const val INODE_ZEROED = 4

    private const val FILE_MODE = 0x81A4 // a file, 0644
    private const val ROOT_MODE = 0x41FF // a folder, 0777
    private const val LOST_MODE = 0x41C0 // a folder, 0700
    private const val EXTENTS_FLAG = 0x80000

    private const val TOO_SMALL = "This drive is too small"
    private const val TOO_BIG_DRIVE = "This drive is over 2 TB, which this app can't set up."
    private const val NO_FIT = "These files don't fit on the drive."
    private const val BAD_DRIVE = "The drive didn't keep what was written. It may be failing; try another drive."
    private const val FORBIDDEN = "\"*/:<>?\\|"

    /** A stretch of a file on the drive; [length] is in bytes, in whole blocks. */
    data class Run(val offset: Long, val length: Long)

    /**
     * [source] is the index in the list given to [plan]; [offset] is where the data starts on the
     * drive (0 if empty), and [runs] is all of it in order.
     */
    data class Placed(val source: Int, val name: String, val size: Long, val offset: Long, val runs: List<Run>)

    class Region(val offset: Long, val data: ByteArray)

    class Plan(
        val driveBytes: Long,
        val sector: Int,
        val partitionOffset: Long,
        val partitionBytes: Long,
        /** Blocks in the file system; a short last group is not part of it. */
        val blockCount: Long,
        val groupCount: Int,
        val inodesPerGroup: Int,
        /** Everything but file data, in offset order, no overlaps. */
        val regions: List<Region>,
        val files: List<Placed>,
        /** Names left out because an earlier file has the same one. */
        val skipped: List<String>,
        val inputs: Int,
    )

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.u16(at: Int, v: Int) = putShort(at, v.toShort())

    // ---------------------------------------------------------------- names

    // The same rules as Fat32, so a maker's zip unpacks the same on every format.
    private fun clean(name: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < name.length) {
            val c = name.codePointAt(i)
            if (c < 32 || c in 127..159 || c in 0xD800..0xDFFF || (c < 128 && c.toChar() in FORBIDDEN)) out.append('_') else out.appendCodePoint(c)
            i += Character.charCount(c)
        }
        return out.toString().trimEnd('.', ' ').ifEmpty { "_" }
    }

    private fun key(name: String) = String(CharArray(name.length) { name[it].uppercaseChar() })

    // ---------------------------------------------------------------- geometry

    /** Whether group [g] holds a copy of the superblock and the descriptors. */
    private fun hasSuper(g: Int): Boolean = g <= 1 || intArrayOf(3, 5, 7).any { base ->
        var n = g
        while (n % base == 0) n /= base
        n == 1
    }

    private class Geometry(val blocks: Long, val groups: Int, val inodes: Int) {
        val gdtBlocks = (groups * DESC + BLOCK - 1) / BLOCK
        val tableBlocks = inodes / PER_TABLE_BLOCK

        fun first(g: Int) = g.toLong() * PER_GROUP
        fun length(g: Int) = minOf(PER_GROUP.toLong(), blocks - first(g)).toInt()
        fun blockBitmap(g: Int) = first(g) + if (hasSuper(g)) 1 + gdtBlocks else 0
        fun table(g: Int) = blockBitmap(g) + 2

        /** Blocks at the front of group [g] that never hold data. */
        fun overhead(g: Int) = (table(g) - first(g)).toInt() + tableBlocks
    }

    private fun geometry(driveBytes: Long, sector: Int): Geometry {
        require(sector == 512 || sector == 4096) { "This drive uses $sector-byte sectors, which this app can't set up." }
        require(driveBytes >= MIN_DRIVE) { TOO_SMALL }
        require(driveBytes <= MAX_DRIVE) { TOO_BIG_DRIVE }
        val blocks = (driveBytes / BLOCK * BLOCK - MIB) / BLOCK
        fun of(blocks: Long): Geometry {
            val groups = ((blocks + PER_GROUP - 1) / PER_GROUP).toInt()
            // One inode for every 16 blocks (64 KiB), in whole table blocks.
            val inodes = if (groups > 1) PER_GROUP / 16 else ((blocks / 16 + PER_TABLE_BLOCK - 1) / PER_TABLE_BLOCK).toInt() * PER_TABLE_BLOCK
            return Geometry(blocks, groups, inodes)
        }
        val all = of(blocks)
        val last = all.groups - 1
        return if (last > 0 && all.length(last) < all.overhead(last) + 50) of(all.first(last)) else all
    }

    /** Hands out data blocks from the front of the drive. */
    private class Space(val g: Geometry) {
        val used = IntArray(g.groups) // data blocks taken in each group
        var end = 0L // one past the highest block taken
        private var group = 0

        /** [n] blocks as (first block, count), each within one group. */
        fun take(n: Long): List<Pair<Long, Int>> {
            val out = ArrayList<Pair<Long, Int>>()
            var left = n
            while (left > 0) {
                require(group < g.groups) { NO_FIT }
                val free = g.length(group) - g.overhead(group) - used[group]
                if (free <= 0) {
                    group++
                    continue
                }
                val count = minOf(left, free.toLong()).toInt()
                val start = g.first(group) + g.overhead(group) + used[group]
                out.add(start to count)
                used[group] += count
                end = start + count
                left -= count
            }
            return out
        }
    }

    // ---------------------------------------------------------------- inodes and folders

    private class Tree(val iBlock: ByteArray, val leaves: List<Pair<Long, ByteArray>>)

    /** The extent tree over [runs]; index blocks, when needed, are taken from [space]. */
    private fun tree(runs: List<Pair<Long, Int>>, space: Space): Tree {
        fun node(size: Int, entries: Int, max: Int, depth: Int) = ByteArray(size).also {
            le(it).u16(0, 0xF30A).u16(2, entries).u16(4, max).u16(6, depth)
        }
        fun extents(b: ByteArray, from: Long, part: List<Pair<Long, Int>>): Long {
            var logical = from
            part.forEachIndexed { i, (start, count) ->
                val at = 12 + i * 12
                le(b).putInt(at, logical.toInt()).u16(at + 4, count).u16(at + 6, 0).putInt(at + 8, start.toInt())
                logical += count
            }
            return logical
        }
        if (runs.size <= IN_INODE) {
            val root = node(60, runs.size, IN_INODE, 0)
            extents(root, 0, runs)
            return Tree(root, emptyList())
        }
        val parts = runs.chunked(PER_LEAF)
        val root = node(60, parts.size, IN_INODE, 1)
        var logical = 0L
        val leaves = parts.mapIndexed { i, part ->
            val at = space.take(1)[0].first
            le(root).putInt(12 + i * 12, logical.toInt()).putInt(16 + i * 12, at.toInt())
            val leaf = node(BLOCK, part.size, PER_LEAF, 0)
            logical = extents(leaf, logical, part)
            at to leaf
        }
        return Tree(root, leaves)
    }

    private class Dirent(val inode: Int, val type: Int, val name: ByteArray)

    private fun dot(inode: Int, name: String) = Dirent(inode, 2, name.toByteArray())

    /** Folder blocks: entries never cross a block, and the last one in a block reaches to its end. */
    private fun folder(entries: List<Dirent>): List<ByteArray> {
        val blocks = ArrayList<ByteArray>()
        var at = BLOCK
        var last = 0
        for (e in entries) {
            val length = (8 + e.name.size + 3) / 4 * 4
            if (at + length > BLOCK) {
                if (blocks.isNotEmpty()) le(blocks.last()).u16(last + 4, BLOCK - last)
                blocks.add(ByteArray(BLOCK))
                at = 0
            }
            val block = blocks.last()
            le(block).putInt(at, e.inode).u16(at + 4, length)
            block[at + 6] = e.name.size.toByte()
            block[at + 7] = e.type.toByte()
            e.name.copyInto(block, at + 8)
            last = at
            at += length
        }
        le(blocks.last()).u16(last + 4, BLOCK - last)
        return blocks
    }

    // ---------------------------------------------------------------- plan

    private class Kept(val source: Int, val name: String, val bytes: ByteArray, val size: Long)

    /** CRC-16 with the reflected polynomial 0x8005, as group descriptors use it. */
    private fun crc16(start: Int, data: ByteArray, length: Int = data.size): Int {
        var crc = start
        for (i in 0 until length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc
    }

    /** Where every byte goes. [files] are (name, size). Refusals are IllegalArgumentException. */
    fun plan(driveBytes: Long, sector: Int, files: List<Pair<String, Long>>, uuid: UUID, now: Instant): Plan {
        val g = geometry(driveBytes, sector)
        val partitionBytes = driveBytes / BLOCK * BLOCK - MIB
        fun offset(block: Long) = MIB + block * BLOCK

        val kept = ArrayList<Kept>()
        val skipped = ArrayList<String>()
        val seen = hashSetOf(key("lost+found"))
        files.forEachIndexed { i, (raw, size) ->
            val name = clean(raw)
            if (!seen.add(key(name))) {
                skipped.add(name)
            } else {
                val bytes = name.toByteArray(Charsets.UTF_8)
                require(bytes.size <= 255) { "The name ${name.take(40)}... is too long." }
                require(size in 0..partitionBytes) { NO_FIT }
                kept.add(Kept(i, name, bytes, size))
            }
        }
        require(kept.size <= g.groups.toLong() * g.inodes - LOST) { NO_FIT }

        // ---- data blocks
        val space = Space(g)
        val rootData = folder(
            listOf(dot(ROOT, "."), dot(ROOT, ".."), dot(LOST, "lost+found")) +
                kept.mapIndexed { i, k -> Dirent(FIRST_FILE + i, 1, k.bytes) },
        )
        val rootRuns = space.take(rootData.size.toLong())
        val lostRuns = space.take(LOST_BLOCKS.toLong())
        val lostData = folder(listOf(dot(LOST, "."), dot(ROOT, ".."))) +
            List(LOST_BLOCKS - 1) { ByteArray(BLOCK).also { le(it).u16(4, BLOCK) } }
        val rootTree = tree(rootRuns, space)
        val lostTree = tree(lostRuns, space)

        val trees = ArrayList<Tree>(kept.size)
        val dataBlocks = LongArray(kept.size)
        val placed = kept.mapIndexed { i, k ->
            val n = (k.size + BLOCK - 1) / BLOCK
            val runs = space.take(n)
            require(runs.size <= IN_INODE * PER_LEAF) { "${k.name} is too big for this app to copy to an ext4 drive." }
            trees.add(tree(runs, space))
            dataBlocks[i] = n
            val on = runs.map { Run(offset(it.first), it.second.toLong() * BLOCK) }
            Placed(k.source, k.name, k.size, on.firstOrNull()?.offset ?: 0L, on)
        }

        // ---- inode tables, for the groups that have inodes in use
        val usedInodes = FIRST_FILE - 1 + kept.size
        fun inUse(group: Int) = (usedInodes - group.toLong() * g.inodes).coerceIn(0L, g.inodes.toLong()).toInt()
        val tables = (0 until g.groups).takeWhile { inUse(it) > 0 }.map { ByteArray(g.inodes * INODE) }
        val seconds = now.epochSecond
        val low = seconds.toInt()
        val epoch = (((seconds - low) shr 32) and 3).toInt() // the two bits that carry past 2038

        fun inode(number: Int, mode: Int, links: Int, size: Long, tree: Tree, blocks: Long) {
            val b = le(tables[(number - 1) / g.inodes])
            val at = (number - 1) % g.inodes * INODE
            b.u16(at, mode)
            b.putInt(at + 4, size.toInt())
            for (field in intArrayOf(8, 12, 16)) b.putInt(at + field, low) // read, changed, written
            b.u16(at + 26, links)
            b.putInt(at + 28, ((blocks + tree.leaves.size) * (BLOCK / 512)).toInt())
            b.putInt(at + 32, EXTENTS_FLAG)
            tree.iBlock.copyInto(b.array(), at + 40)
            b.putInt(at + 108, (size ushr 32).toInt())
            b.u16(at + 128, 32) // the extra fields in use past the first 128 bytes
            for (field in intArrayOf(132, 136, 140, 148)) b.putInt(at + field, epoch)
            b.putInt(at + 144, low) // made
        }
        inode(ROOT, ROOT_MODE, 3, rootData.size.toLong() * BLOCK, rootTree, rootData.size.toLong())
        inode(LOST, LOST_MODE, 2, LOST_BLOCKS.toLong() * BLOCK, lostTree, LOST_BLOCKS.toLong())
        kept.forEachIndexed { i, k -> inode(FIRST_FILE + i, FILE_MODE, 1, k.size, trees[i], dataBlocks[i]) }

        // ---- group descriptors and bitmaps
        val id = ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array()
        val gdt = ByteArray(g.gdtBlocks * BLOCK)
        val regions = ArrayList<Region>()
        var freeBlocks = 0L
        var freeInodes = 0L

        /** A bitmap block with the first [taken] bits set, and every bit from [length] on. */
        fun bitmap(taken: Int, length: Int) = ByteArray(BLOCK).also { b ->
            fun set(from: Int, to: Int) {
                for (bit in from until to) b[bit shr 3] = (b[bit shr 3].toInt() or (1 shl (bit and 7))).toByte()
            }
            set(0, taken)
            set(length, BLOCK * 8)
        }

        for (group in 0 until g.groups) {
            val inodes = inUse(group)
            val taken = g.overhead(group) + space.used[group]
            val blocksFree = g.length(group) - taken
            val inodesFree = g.inodes - inodes
            freeBlocks += blocksFree
            freeInodes += inodesFree

            var flags = if (inodes > 0) INODE_ZEROED else INODE_UNINIT
            if (space.used[group] == 0 && group > 0 && group < g.groups - 1) flags = flags or BLOCK_UNINIT
            if (flags and BLOCK_UNINIT == 0) regions.add(Region(offset(g.blockBitmap(group)), bitmap(taken, g.length(group))))
            if (inodes > 0) {
                regions.add(Region(offset(g.blockBitmap(group) + 1), bitmap(inodes, g.inodes)))
                regions.add(Region(offset(g.table(group)), tables[group]))
            }

            val desc = ByteArray(DESC)
            val d = le(desc)
            d.putInt(0, g.blockBitmap(group).toInt()).putInt(4, g.blockBitmap(group).toInt() + 1).putInt(8, g.table(group).toInt())
            d.u16(12, blocksFree).u16(14, inodesFree)
            d.u16(16, if (group == 0) 2 else 0) // folders
            d.u16(18, flags)
            d.u16(28, inodesFree) // inodes at the table's end that were never used
            val number = ByteArray(4).also { le(it).putInt(group) }
            d.u16(30, crc16(crc16(crc16(0xFFFF, id), number), desc, 30))
            desc.copyInto(gdt, group * DESC)
        }

        // ---- superblocks
        val sb = ByteArray(1024)
        val s = le(sb)
        s.putInt(0, g.groups * g.inodes).putInt(4, g.blocks.toInt())
        s.putInt(12, freeBlocks.toInt()).putInt(16, freeInodes.toInt())
        s.putInt(24, 2).putInt(28, 2) // blocks and clusters of 1024 shl 2
        s.putInt(32, PER_GROUP).putInt(36, PER_GROUP).putInt(40, g.inodes)
        s.putInt(48, low) // last written
        s.u16(54, 0xFFFF) // no check after a number of mounts
        s.u16(56, 0xEF53)
        s.u16(58, 1) // clean
        s.u16(60, 1) // on an error: carry on
        s.putInt(64, low) // last checked
        s.putInt(76, 1) // revision with sized inodes and features
        s.putInt(84, FIRST_FILE - 1)
        s.u16(88, INODE)
        s.putInt(96, 0x02 or 0x40) // filetype, extent
        s.putInt(100, 0x01 or 0x02 or 0x08 or 0x10 or 0x20 or 0x40) // sparse_super, large_file, huge_file, uninit_bg, dir_nlink, extra_isize
        id.copyInto(sb, 104)
        LABEL.toByteArray().copyInto(sb, 120)
        s.putInt(256, 0x0C) // mounted with user_xattr and acl
        s.putInt(264, low) // made
        s.u16(348, 32).u16(350, 32) // extra inode bytes
        for (field in intArrayOf(0x274, 0x276, 0x277)) sb[field] = (seconds shr 32).toByte() // their high bytes

        for (group in 0 until g.groups) {
            if (!hasSuper(group)) continue
            val block = ByteArray(BLOCK)
            val at = if (group == 0) 1024 else 0
            sb.copyInto(block, at)
            le(block).u16(at + 90, group)
            regions.add(Region(offset(g.first(group)), block))
            regions.add(Region(offset(g.first(group) + 1), gdt))
        }

        // ---- folders and index blocks
        fun blocks(runs: List<Pair<Long, Int>>, data: List<ByteArray>) {
            var next = 0
            for ((start, count) in runs) {
                for (k in 0 until count) regions.add(Region(offset(start + k), data[next++]))
            }
        }
        blocks(rootRuns, rootData)
        blocks(lostRuns, lostData)
        for (t in trees + rootTree + lostTree) t.leaves.forEach { regions.add(Region(offset(it.first), it.second)) }

        // ---- both ends of the drive
        val head = ByteArray(MIB.toInt())
        val mbr = ByteArray(512)
        Mbr.writeTable(mbr, listOf(Mbr.Part(MIB / sector, partitionBytes / sector, 0x83)))
        id.copyInto(mbr, 440, 0, 4)
        mbr.copyInto(head)
        regions.add(Region(0, head))
        // The drive's last sectors, less whatever has just been put there.
        val end = driveBytes / sector * sector
        val tail = maxOf(end - TAIL.toLong() * sector, offset(space.end))
        if (tail < end) regions.add(Region(tail, ByteArray((end - tail).toInt())))

        regions.sortBy { it.offset }
        return Plan(driveBytes, sector, MIB, partitionBytes, g.blocks, g.groups, g.inodes, regions, placed, skipped, files.size)
    }

    // ---------------------------------------------------------------- write and read back

    private fun stop(cancel: () -> Boolean) {
        if (cancel()) throw CancelledException()
    }

    /** One file's data, a [buf] at a time, read to its very end: a file that is no longer the planned size stops with a plain error. */
    private fun pieces(f: Placed, open: () -> InputStream, buf: ByteArray, cancel: () -> Boolean, piece: (Long, Int) -> Unit) {
        fun changed() = WriteException("${f.name} changed size while it was being copied. Start again.")
        open().use { src ->
            var done = 0L
            while (done < f.size) {
                stop(cancel)
                val want = minOf(buf.size.toLong(), f.size - done).toInt()
                var got = 0
                while (got < want) {
                    val n = src.read(buf, got, want - got)
                    if (n < 0) throw changed()
                    got += n
                }
                piece(done, want)
                done += want
            }
            if (src.read() >= 0) throw changed()
        }
    }

    /** Where the [length] bytes at [at] in a file lie: (drive offset, offset within them, bytes). */
    private fun spans(f: Placed, at: Long, length: Int, span: (Long, Int, Int) -> Unit) {
        var start = 0L // of the run, within the file
        var done = 0
        for (r in f.runs) {
            val from = at + done
            if (done < length && from < start + r.length) {
                val n = minOf((length - done).toLong(), start + r.length - from).toInt()
                span(r.offset + from - start, done, n)
                done += n
            }
            start += r.length
        }
    }

    /**
     * Puts the plan on the drive: zeroed areas and tables, then each file, flush, read back.
     * [sources] has one opener per file given to [plan], in that order. Every file is read to its
     * end once before the drive is touched, so a damaged zip can't cost the drive its contents.
     */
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
        val bs = dev.blockSize
        require(bs == p.sector && dev.blockCount == p.driveBytes / p.sector && sources.size == p.inputs) {
            "This plan was made for a different drive or list of files."
        }
        val total = p.regions.sumOf { it.data.size.toLong() } + p.files.sumOf { it.size }
        var done = 0L
        var phase = Stage.WRITE
        fun sent(n: Int) {
            done += n
            stage(phase, done, total)
        }
        val buf = ByteArray(ImageWriter.CHUNK)

        p.skipped.forEach { log("Left out $it: another file already has that name") }
        log("Checking the files")
        for (f in p.files) pieces(f, sources[f.source], buf, cancel) { _, _ -> }
        log("Making a ${String.format(Locale.ROOT, "%.1f", p.partitionBytes / 1e9)} GB ext4 partition on ${dev.name}")
        stage(phase, 0, total)
        /** Calls [piece] with each command-sized stretch of the zeroed areas and tables. */
        fun regions(piece: (lba: Long, data: ByteArray, at: Int, n: Int) -> Unit) {
            for (r in p.regions) {
                for (at in r.data.indices step buf.size) {
                    stop(cancel)
                    val n = minOf(buf.size, r.data.size - at)
                    piece((r.offset + at) / bs, r.data, at, n)
                    sent(n)
                }
            }
        }
        regions { lba, data, at, n -> dev.write(lba, n / bs, data, at) }
        val digests = p.files.map { f ->
            log("Copying ${f.name}")
            val md = MessageDigest.getInstance("SHA-256")
            pieces(f, sources[f.source], buf, cancel) { at, n ->
                // Whole blocks: Linux expects the rest of a file's last block to be zero.
                val padded = (n + BLOCK - 1) / BLOCK * BLOCK
                buf.fill(0, n, padded)
                md.update(buf, 0, padded) // the zeros are read back and compared too
                spans(f, at, padded) { drive, from, count -> dev.write(drive / bs, count / bs, buf, from) }
                sent(n)
            }
            md.digest()
        }
        dev.sync()
        if (!verify) {
            log("Skipped reading the drive back (Labs setting)")
            return
        }

        log("Reading back")
        phase = Stage.CHECK
        done = 0
        stage(phase, 0, total)
        // The buffer is spoiled before each read, so a read that delivers nothing can't pass.
        fun spoil(n: Int) = buf.fill(0xA5.toByte(), 0, (n + BLOCK - 1) / BLOCK * BLOCK)
        regions { lba, data, at, n ->
            spoil(n)
            dev.read(lba, n / bs, buf)
            if (ByteBuffer.wrap(buf, 0, n) != ByteBuffer.wrap(data, at, n)) throw WriteException(BAD_DRIVE)
        }
        p.files.forEachIndexed { i, f ->
            val md = MessageDigest.getInstance("SHA-256")
            for (at in 0 until f.size step buf.size.toLong()) {
                stop(cancel)
                val n = minOf(buf.size.toLong(), f.size - at).toInt()
                spoil(n)
                val padded = (n + BLOCK - 1) / BLOCK * BLOCK
                spans(f, at, padded) { drive, from, count -> dev.read(drive / bs, count / bs, buf, from) }
                md.update(buf, 0, padded)
                sent(n)
            }
            if (!md.digest().contentEquals(digests[i])) throw WriteException(BAD_DRIVE)
        }
    }

    // ---------------------------------------------------------------- reader (for tests)

    data class Entry(val name: String, val size: Long)

    /** The files in the top folder of a drive made here. */
    fun readVolume(dev: BlockDevice): List<Entry> {
        val bs = dev.blockSize
        fun read(at: Long, n: Int) = ByteArray(n).also { dev.read(at / bs, n / bs, it) }
        val start = (le(read(0, bs)).getInt(454).toLong() and 0xFFFFFFFFL) * bs
        fun block(n: Int) = read(start + n.toLong() * BLOCK, BLOCK)
        val first = block(0)
        val s = le(first)
        if ((s.getShort(1024 + 56).toInt() and 0xFFFF) != 0xEF53) throw IOException("This isn't an ext4 drive.")
        val inodes = s.getInt(1024 + 40)

        fun inode(number: Int): ByteArray {
            val group = (number - 1) / inodes
            val table = le(block(1 + group * DESC / BLOCK)).getInt(group * DESC % BLOCK + 8)
            val at = (number - 1) % inodes * INODE
            return block(table + at / BLOCK).copyOfRange(at % BLOCK, at % BLOCK + INODE)
        }

        /** The folder's blocks, in order. */
        fun blocksOf(node: ByteArray, at: Int): List<Int> {
            val b = le(node)
            val deep = b.getShort(at + 6).toInt() != 0
            return (0 until b.getShort(at + 2)).flatMap { i ->
                val e = at + 12 + i * 12
                if (deep) {
                    blocksOf(block(b.getInt(e + 4)), 0)
                } else {
                    List(b.getShort(e + 4).toInt() and 0xFFFF) { b.getInt(e + 8) + it }
                }
            }
        }

        val out = ArrayList<Entry>()
        for (n in blocksOf(inode(ROOT), 40)) {
            val dir = block(n)
            val d = le(dir)
            var at = 0
            while (at < BLOCK) {
                val number = d.getInt(at)
                val length = d.getShort(at + 4).toInt() and 0xFFFF
                if (length < 8 || at + length > BLOCK) throw IOException("The top folder is damaged.")
                if (number != 0 && dir[at + 7] == 1.toByte()) {
                    val node = le(inode(number))
                    val size = (node.getInt(4).toLong() and 0xFFFFFFFFL) or (node.getInt(108).toLong() shl 32)
                    out.add(Entry(String(dir, at + 8, dir[at + 6].toInt() and 0xFF, Charsets.UTF_8), size))
                }
                at += length
            }
        }
        return out
    }
}
