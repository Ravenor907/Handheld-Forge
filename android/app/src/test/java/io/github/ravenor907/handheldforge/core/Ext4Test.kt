package io.github.ravenor907.handheldforge.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

class Ext4Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val mib = 1L shl 20
    private val tib2 = 1L shl 41
    private val gb = 1_000_000_000L
    private val uuid = UUID.fromString("01234567-89ab-cdef-0123-456789abcdef")
    private val now = Instant.parse("2026-11-29T10:00:00Z")

    private fun plan(drive: Long, files: List<Pair<String, Long>> = emptyList(), sector: Int = 512) =
        Ext4.plan(drive, sector, files, uuid, now)

    // ---------------------------------------------------------------- reading a plan back

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun u16(b: ByteArray, o: Int) = le(b).getShort(o).toInt() and 0xFFFF
    private fun u32(b: ByteArray, o: Int) = le(b).getInt(o).toLong() and 0xFFFFFFFFL

    private fun region(p: Ext4.Plan, offset: Long, length: Int): ByteArray {
        val r = p.regions.first { it.offset <= offset && offset + length <= it.offset + it.data.size }
        val at = (offset - r.offset).toInt()
        return r.data.copyOfRange(at, at + length)
    }

    private fun block(p: Ext4.Plan, n: Long) = region(p, p.partitionOffset + n * 4096, 4096)
    private fun superblock(p: Ext4.Plan) = region(p, p.partitionOffset + 1024, 1024)

    private class Group(val d: ByteArray, val blockBitmap: Long, val inodeBitmap: Long, val table: Long, val flags: Int)

    private fun groups(p: Ext4.Plan): List<Group> = (0 until p.groupCount).map { g ->
        val d = region(p, p.partitionOffset + 4096 + g * 32L, 32)
        Group(d, u32(d, 0), u32(d, 4), u32(d, 8), u16(d, 18))
    }

    /** CRC-16 (polynomial 0x8005, reflected), bit by bit, written apart from the app's. */
    private fun crc16(start: Int, data: ByteArray): Int {
        var crc = start
        for (byte in data) {
            for (bit in 0 until 8) {
                val mix = (crc xor (byte.toInt() shr bit)) and 1
                crc = crc ushr 1
                if (mix != 0) crc = crc xor 0xA001
            }
        }
        return crc
    }

    private fun backup(g: Int) = g <= 1 || listOf(3, 5, 7).any { base ->
        var n = base.toLong()
        while (n < g) n *= base
        n == g.toLong()
    }

    private fun inode(p: Ext4.Plan, number: Int): ByteArray {
        val g = groups(p)[(number - 1) / p.inodesPerGroup]
        return region(p, p.partitionOffset + g.table * 4096 + (number - 1) % p.inodesPerGroup * 256L, 256)
    }

    /** The (first block, count) pairs of an inode's extent tree, and its depth. */
    private fun extents(p: Ext4.Plan, ino: ByteArray): Pair<Int, List<Pair<Long, Long>>> {
        fun leaf(node: ByteArray, at: Int): List<Pair<Long, Long>> {
            assertEquals(0xF30A, u16(node, at))
            assertEquals(0, u16(node, at + 6))
            return (0 until u16(node, at + 2)).map { i ->
                val e = at + 12 + i * 12
                assertTrue(u16(node, e + 4) in 1..32768)
                u32(node, e + 8) to u16(node, e + 4).toLong()
            }
        }
        val depth = u16(ino, 46)
        if (depth == 0) return 0 to leaf(ino, 40)
        assertEquals(1, depth)
        assertTrue(u16(ino, 42) in 1..4)
        return 1 to (0 until u16(ino, 42)).flatMap { leaf(block(p, u32(ino, 40 + 12 + it * 12 + 4)), 0) }
    }

    private fun check(p: Ext4.Plan) {
        for ((a, b) in p.regions.zipWithNext()) assertTrue("regions overlap at ${b.offset}", a.offset + a.data.size <= b.offset)
        assertTrue(p.regions.all { it.offset >= 0 && it.offset + it.data.size <= p.driveBytes && it.data.size % p.sector == 0 })
        assertTrue(p.partitionOffset + p.partitionBytes <= p.driveBytes)

        val mbr = region(p, 0, 512)
        assertEquals(0x83, mbr[450].toInt() and 0xFF)
        assertEquals(mib / p.sector, u32(mbr, 454))
        assertEquals(p.partitionBytes / p.sector, u32(mbr, 458))
        assertEquals(listOf(0x55, 0xAA), listOf(mbr[510].toInt() and 0xFF, mbr[511].toInt() and 0xFF))

        val sb = superblock(p)
        assertEquals(0xEF53, u16(sb, 56))
        assertEquals(p.blockCount, u32(sb, 4))
        assertTrue(p.blockCount * 4096 <= p.partitionBytes)
        assertEquals(listOf(2L, 32768L), listOf(u32(sb, 24), u32(sb, 32)))
        assertEquals(256, u16(sb, 88))
        // compat, incompat (filetype, extents), ro_compat (sparse_super, large_file, huge_file, uninit_bg, dir_nlink, extra_isize)
        assertEquals(listOf(0L, 0x42L, 0x7BL), listOf(u32(sb, 92), u32(sb, 96), u32(sb, 100)))
        assertEquals("USB DRIVE", String(sb, 120, 16, Charsets.US_ASCII).trimEnd('\u0000'))
        assertEquals(0x0123456789abcdefL, ByteBuffer.wrap(sb, 104, 8).long)

        val groups = groups(p)
        val raw = ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array()
        val gdtBlocks = (p.groupCount * 32 + 4095) / 4096
        val metadata = ArrayList<LongRange>()
        var freeBlocks = 0L
        var freeInodes = 0L
        groups.forEachIndexed { g, group ->
            val number = ByteArray(4).also { le(it).putInt(g) }
            assertEquals("checksum of group $g", crc16(crc16(crc16(0xFFFF, raw), number), group.d.copyOf(30)), u16(group.d, 30))
            val first = g * 32768L
            if (backup(g)) {
                metadata.add(first until first + 1 + gdtBlocks)
                val copy = if (g == 0) sb else block(p, first)
                assertEquals(0xEF53, u16(copy, 56))
                assertEquals(g, u16(copy, 90))
            }
            metadata.add(group.blockBitmap..group.blockBitmap)
            metadata.add(group.inodeBitmap..group.inodeBitmap)
            metadata.add(group.table until group.table + p.inodesPerGroup / 16)
            assertTrue(group.table + p.inodesPerGroup / 16 <= minOf(first + 32768, p.blockCount))
            if (group.flags and 2 == 0) block(p, group.blockBitmap)
            if (group.flags and 1 == 0) {
                block(p, group.inodeBitmap)
                region(p, p.partitionOffset + group.table * 4096, p.inodesPerGroup * 256)
            } else {
                assertEquals(p.inodesPerGroup, u16(group.d, 28))
            }
            freeBlocks += u16(group.d, 12)
            freeInodes += u16(group.d, 14)
        }
        assertEquals(freeBlocks, u32(sb, 12))
        assertEquals(freeInodes, u32(sb, 16))
        assertEquals(p.groupCount.toLong() * p.inodesPerGroup - 11 - p.files.size, freeInodes)

        val taken = ArrayList<LongRange>()
        p.files.forEachIndexed { index, f ->
            assertEquals((f.size + 4095) / 4096 * 4096, f.runs.sumOf { it.length })
            assertEquals(f.runs.firstOrNull()?.offset ?: 0L, f.offset)
            val ino = inode(p, 12 + index)
            assertEquals(0x81A4, u16(ino, 0))
            assertEquals(f.size, u32(ino, 4) or (u32(ino, 108) shl 32))
            assertEquals(now.epochSecond, u32(ino, 16))
            val (depth, list) = extents(p, ino)
            assertEquals(if (f.runs.size > 4) 1 else 0, depth)
            assertEquals(f.runs.map { (it.offset - p.partitionOffset) / 4096 to it.length / 4096 }, list)
            for (r in f.runs) {
                assertTrue(r.offset >= p.partitionOffset && r.offset + r.length <= p.partitionOffset + p.blockCount * 4096)
                assertEquals(0, (r.offset - p.partitionOffset) % 4096)
                val start = (r.offset - p.partitionOffset) / 4096
                val range = start until start + r.length / 4096
                taken.add(range)
                for (reg in p.regions) assertTrue("data under a region", reg.offset >= r.offset + r.length || reg.offset + reg.data.size <= r.offset)
                val g = (start / 32768).toInt()
                assertEquals(0, groups[g].flags and 2)
                val bits = block(p, groups[g].blockBitmap)
                assertTrue(range.all { bits[(it % 32768 / 8).toInt()].toInt() and (1 shl (it % 8).toInt()) != 0 })
            }
        }
        val all = (metadata + taken).sortedBy { it.first }
        for ((a, b) in all.zipWithNext()) assertTrue("blocks $a and $b overlap", a.last < b.first)

        val root = inode(p, 2)
        assertEquals(0x41FF, u16(root, 0)) // a folder anyone can write to
        assertEquals(3, u16(root, 26))
        assertEquals(0x41C0, u16(inode(p, 11), 0))
        assertEquals(4 * 4096L, u32(inode(p, 11), 4))
    }

    private fun names(n: Int) = (0 until n).map { "file number $it with a longer name.bin" to (it * 37L) }

    private fun fileSets(drive: Long): List<List<Pair<String, Long>>> = buildList {
        add(emptyList())
        add(listOf("firmware.bin" to 3 * mib + 5))
        add(names(300))
        if (drive > 700 * mib) add(listOf("big.iso" to 600_000_000L, "after.txt" to 10L))
    }

    @Test
    fun plansForManySizes() {
        for (drive in listOf(64 * mib, gb, 64 * gb, tib2)) {
            for (files in fileSets(drive)) {
                val p = plan(drive, files)
                assertEquals(files.map { it.first }, p.files.map { it.name })
                assertEquals(drive / 4096 * 4096 - mib, p.partitionBytes)
                check(p)
                assertTrue("metadata on $drive", p.regions.sumOf { it.data.size.toLong() } < 64 * mib)
            }
        }
    }

    @Test
    fun bigFileUsesAnIndexBlock() {
        val p = plan(gb, listOf("big.iso" to 600_000_000L))
        assertTrue(p.files[0].runs.size > 4)
        assertEquals(1, extents(p, inode(p, 12)).first)
        // A file larger than a leaf of 340 extents needs two leaves.
        val huge = plan(tib2, listOf("huge.img" to 60L * gb))
        assertTrue(huge.files[0].runs.size > 340)
        check(huge)
    }

    @Test
    fun rootFolderGrows() {
        val p = plan(gb, names(300))
        assertTrue(u32(inode(p, 2), 4) > 4096)
    }

    @Test
    fun fourKilobyteSectors() {
        for (files in fileSets(gb)) {
            val p = plan(gb, files, 4096)
            assertEquals(4096, p.sector)
            check(p)
        }
    }

    @Test
    fun aShortLastGroupIsLeftOut() {
        // One whole group and a little: too little to hold its own tables.
        val p = plan(mib + 128 * mib + 40 * 4096)
        assertEquals(1, p.groupCount)
        assertEquals(32768, p.blockCount)
        check(p)
        val q = plan(mib + 128 * mib + 4000 * 4096)
        assertEquals(2, q.groupCount)
        check(q)
    }

    @Test
    fun theSameArgumentsGiveTheSameBytes() {
        fun bytes() = plan(gb, names(20)).regions.map { it.offset to it.data.toList() }
        assertEquals(bytes(), bytes())
    }

    @Test
    fun timesPast2038() {
        // Inodes carry two extra bits past a signed 32-bit time; the superblock has plain high bytes.
        for ((date, bits) in listOf("2026-11-29T10:00:00Z" to 0, "2040-05-01T12:00:00Z" to 1)) {
            val time = Instant.parse(date).epochSecond
            val p = Ext4.plan(gb, 512, listOf("a" to 1L), uuid, Instant.parse(date))
            val sb = superblock(p)
            for ((low, high) in listOf(48 to 0x274, 264 to 0x276, 64 to 0x277)) {
                assertEquals(date, time, u32(sb, low) or ((sb[high].toLong() and 0xFF) shl 32))
            }
            val ino = inode(p, 12)
            assertEquals(time and 0xFFFFFFFFL, u32(ino, 16))
            assertEquals(bits.toLong(), u32(ino, 136))
        }
    }

    @Test
    fun namesAreCleanedAndDuplicatesSkipped() {
        val p = plan(gb, listOf("a:b?.rom" to 1L, "A_B_.ROM" to 1L, "lost+found" to 1L, "dots. . " to 1L, ".." to 1L, "ü 😀" to 0L))
        assertEquals(listOf("a_b_.rom", "dots", "_", "ü 😀"), p.files.map { it.name })
        assertEquals(listOf(0, 3, 4, 5), p.files.map { it.source })
        assertEquals(listOf("A_B_.ROM", "lost+found"), p.skipped)
        assertEquals(6, p.inputs)
        check(p)
    }

    @Test
    fun refusals() {
        fun refused(text: String, drive: Long, files: List<Pair<String, Long>> = emptyList(), sector: Int = 512) {
            val e = assertThrows(IllegalArgumentException::class.java) { plan(drive, files, sector) }
            assertTrue("${e.message} should say $text", e.message!!.contains(text))
        }
        refused("This drive is too small", 64 * mib - 512)
        refused("This drive is over 2 TB, which this app can't set up.", tib2 + 512)
        refused("This drive is over 2 TB", tib2 + 4096, sector = 4096)
        refused("sectors", gb, sector = 2048)
        refused("don't fit", 64 * mib, listOf("a" to 64 * mib))
        refused("don't fit", 64 * mib, listOf("a" to Long.MAX_VALUE))
        refused("don't fit", 64 * mib, listOf("a" to 40 * mib, "b" to 40 * mib))
        refused("don't fit", 64 * mib, (0 until 1100).map { "f$it" to 0L })
        refused("too long", gb, listOf("é".repeat(128) to 1L))
        refused("too big", tib2, listOf("a" to 500 * gb))
        plan(gb, listOf("é".repeat(127) + "a" to 1L))
        plan(64 * mib)
        plan(tib2)
    }

    // ---------------------------------------------------------------- writing

    /** The same bytes every time it's opened, without holding them anywhere. */
    private fun stream(size: Long, seed: Int): InputStream = object : InputStream() {
        private var at = 0L
        private fun byteAt(i: Long) = ((i * 31 + (i ushr 12) * 7 + seed) and 0xFF).toInt()
        override fun read(): Int = if (at >= size) -1 else byteAt(at++)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= size) return -1
            val n = minOf(len.toLong(), size - at).toInt()
            for (k in 0 until n) b[off + k] = byteAt(at + k).toByte()
            at += n
            return n
        }
    }

    private fun sha(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        input.use { while (true) md.update(buf, 0, it.read(buf).also { n -> if (n < 0) return@use }) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun openers(files: List<Pair<String, Long>>) = files.mapIndexed { i, f -> { stream(f.second, i) } }

    private fun write(dev: BlockDevice, p: Ext4.Plan, sources: List<() -> InputStream>, verify: Boolean = true, cancel: () -> Boolean = { false }) =
        Ext4.write(dev, p, sources, { _, _, _ -> }, {}, cancel, verify)

    private fun disk(bytes: Long, sector: Int = 512) = disk(tmp.newFile(), bytes, sector)
    private fun disk(file: File, bytes: Long, sector: Int) = FileDisk(file, bytes / sector, sector)

    /** A file's bytes as they lie on the drive. */
    private fun onDisk(dev: BlockDevice, f: Ext4.Placed): String {
        val md = MessageDigest.getInstance("SHA-256")
        var left = f.size
        for (r in f.runs) {
            for (at in 0 until r.length step mib) {
                val n = minOf(mib, r.length - at).toInt()
                val buf = ByteArray(n)
                dev.read((r.offset + at) / dev.blockSize, n / dev.blockSize, buf)
                md.update(buf, 0, minOf(n.toLong(), left).toInt())
                left -= minOf(n.toLong(), left)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun writeThenReadVolume() {
        for ((drive, sector) in listOf(64 * mib to 512, gb to 512, gb to 4096, 64 * gb to 512)) {
            for (files in listOf(emptyList(), listOf("one.bin" to 5000L), names(300))) {
                disk(drive, sector).use { dev ->
                    val p = plan(drive, files, sector)
                    write(dev, p, openers(files))
                    assertEquals(files, Ext4.readVolume(dev).map { it.name to it.size })
                    p.files.forEach { assertEquals(it.name, sha(stream(it.size, it.source)), onDisk(dev, it)) }
                }
            }
        }
    }

    @Test
    fun aFileAcrossSeveralGroups() {
        val files = listOf("long.bin" to 600 * mib + 123, "next.bin" to 9000L)
        disk(gb).use { dev ->
            val p = plan(gb, files)
            assertTrue(p.files[0].runs.size > 4)
            write(dev, p, openers(files))
            assertEquals(files, Ext4.readVolume(dev).map { it.name to it.size })
            p.files.forEach { assertEquals(it.name, sha(stream(it.size, it.source)), onDisk(dev, it)) }
        }
    }

    @Test
    fun oldTablesAtBothEndsAreCleared() {
        for (sector in listOf(512, 4096)) {
            disk(64 * mib, sector).use { dev ->
                val junk = ByteArray(33 * sector) { -86 }
                dev.write(1, 8, junk)
                dev.write(dev.blockCount - 33, 33, junk)
                write(dev, plan(64 * mib, sector = sector), emptyList())
                val back = ByteArray(33 * sector)
                dev.read(dev.blockCount - 33, 33, back)
                assertTrue(back.all { it == 0.toByte() })
                dev.read(1, 8, back)
                assertTrue(back.copyOf(8 * sector).all { it == 0.toByte() })
            }
        }
    }

    @Test
    fun aRefusedWriteLeavesTheDriveAlone() {
        disk(64 * mib).use { dev ->
            dev.write(0, 1, ByteArray(512) { 0x5A })
            fun untouched() {
                val back = ByteArray(512)
                dev.read(0, 1, back)
                assertTrue(back.all { it == 0x5A.toByte() })
            }
            val files = listOf("a" to 100L)
            val p = plan(64 * mib, files)
            assertThrows(IllegalArgumentException::class.java) { write(dev, plan(gb, files), openers(files)) }
            assertThrows(IllegalArgumentException::class.java) { write(dev, p, emptyList()) }
            assertThrows(CancelledException::class.java) { write(dev, p, openers(files), cancel = { true }) }
            for (size in listOf(99L, 101L)) {
                val e = assertThrows(WriteException::class.java) { write(dev, p, listOf({ stream(size, 0) })) }
                assertTrue(e.message!!.contains("changed size"))
            }
            untouched()
        }
    }

    @Test
    fun readBackCatchesABadDrive() {
        val files = listOf("a.bin" to 5000L)
        val p = plan(64 * mib, files)
        for (bad in listOf(mib / 512, p.files[0].offset / 512)) {
            disk(64 * mib).use { real ->
                // keeps nothing of the write that starts at `bad`
                val forgets = object : BlockDevice by real {
                    override fun write(lba: Long, blocks: Int, buf: ByteArray, offset: Int) =
                        if (lba == bad) real.write(lba, blocks, ByteArray(blocks * 512), 0) else real.write(lba, blocks, buf, offset)
                }
                val e = assertThrows(WriteException::class.java) { write(forgets, p, openers(files)) }
                assertTrue(e.message!!.contains("didn't keep"))
                write(forgets, p, openers(files), verify = false)
            }
        }
    }

    @Test
    fun readBackCatchesNonZeroPadding() {
        val files = listOf("a.bin" to 5000L)
        val p = plan(64 * mib, files)
        disk(64 * mib).use { real ->
            // keeps the file's bytes, but not the zeros after them in its last block
            val dirty = object : BlockDevice by real {
                override fun write(lba: Long, blocks: Int, buf: ByteArray, offset: Int) {
                    val data = buf.copyOfRange(offset, offset + blocks * 512)
                    if (lba == p.files[0].offset / 512) data[data.size - 1] = 1
                    real.write(lba, blocks, data, 0)
                }
            }
            val e = assertThrows(WriteException::class.java) { write(dirty, p, openers(files)) }
            assertTrue(e.message!!.contains("didn't keep"))
        }
    }

    @Test
    fun groupChecksumIsTheOneDumpe2fsPrints() {
        // The plan of the image "one-1g". The value is from: dumpe2fs <partition of one-1g.img> | grep '^Group 0:'
        // (it adds "EXPECTED 0x...." when the stored checksum is wrong, and printed no such thing).
        val p = plan(gb, listOf("firmware.bin" to 3 * mib + 77))
        assertEquals(0x7177, u16(groups(p)[0].d, 30))
    }

    // ---------------------------------------------------------------- images for android/ci/ext4-check.sh

    /**
     * With -Pext4.out=<folder> (off by default): drive images, each with a list of its files and
     * their SHA-256, for e2fsck, dumpe2fs and debugfs to check. <name>.sector holds the sector size
     * when it isn't 512.
     */
    @Test
    fun imagesForTheRealTools() {
        val out = System.getProperty("ext4.out")
        assumeTrue(out != null)
        val dir = File(out!!).apply { mkdirs() }
        fun image(name: String, drive: Long, files: List<Pair<String, Long>>, junk: Boolean = false, sector: Int = 512) {
            val file = File(dir, "$name.img").apply { delete() }
            File(dir, "$name.sector").apply { delete() }.also { if (sector != 512) it.writeText("$sector\n") }
            disk(file, drive, sector).use { dev ->
                // Old data everywhere, to show nothing counts on a drive being empty.
                if (junk) {
                    val old = ByteArray(mib.toInt()) { (it * 13 + 1).toByte() }
                    for (lba in 0 until dev.blockCount step 2048) dev.write(lba, minOf(2048, dev.blockCount - lba).toInt(), old)
                }
                val p = plan(drive, files, sector)
                write(dev, p, openers(files))
                File(dir, "$name.files").writeText(p.files.joinToString("") { "${sha(stream(it.size, it.source))}  ${it.name}\n" })
            }
        }
        val many = (0 until 300).map { "file $it ü.bin" to (if (it % 50 == 0) 0L else it * 211L) }
        image("empty-64m", 64 * mib, emptyList())
        image("one-1g", gb, listOf("firmware.bin" to 3 * mib + 77))
        image("many-1g", gb, many)
        image("big-4g", 4 * gb, listOf("big.iso" to 700_000_000L))
        image("junk-300m", 300 * mib, many, junk = true)
        // A leading space is allowed in a name.
        image("space-64m", 64 * mib, listOf(" leading space.bin" to 5000L, "  two.bin" to 7L))
        image("sector4k-1g", gb, listOf("firmware.bin" to 3 * mib + 77), sector = 4096)
        // Enough files that inodes are in use past group 0 (2048 to a group).
        image("empties-4g", 4 * gb, (0 until 3000).map { "empty $it" to 0L })
        image("empty-2t", tib2, emptyList()) // sparse: only the metadata takes room
    }
}
