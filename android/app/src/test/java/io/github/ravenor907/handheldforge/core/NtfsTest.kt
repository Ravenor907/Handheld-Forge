package io.github.ravenor907.handheldforge.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

private const val MIB = 1L shl 20
private const val GB = 1_000_000_000L
private const val VOLUME_ID = 0x1122334455667788L
private val NOW = Instant.parse("2026-11-29T09:55:12Z")

/** $UpCase as mkntfs writes it (Windows' table). */
private const val UPCASE_SHA256 = "41c26bc7a12bdaeb26025c93118697c7e3ef81ee048b00fe5cce2a472e0e0742"

/** NTFS drives: layout, names, folder index, writing and reading back (ntfs-spec.md). */
class NtfsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun plan(drive: Long, sector: Int = 512, files: List<Pair<String, Long>> = emptyList()) =
        Ntfs.plan(drive, sector, files, VOLUME_ID, NOW)

    private fun smallFiles(n: Int = 300): List<Pair<String, Long>> {
        val stems = listOf("file", "File", "_data", "Zeta", "ärger", "[x]", "a b", "über", "~tmp")
        return (0 until n).map { "%s %03d.bin".format(stems[it % stems.size], it) to it % 7 * 1000L }
    }

    private fun body(name: String, size: Long) = Random(name.hashCode()).nextBytes(size.toInt())

    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun u8(b: ByteArray, o: Int) = b[o].toInt() and 0xFF
    private fun u16(b: ByteArray, o: Int) = le(b).getShort(o).toInt() and 0xFFFF
    private fun u32(b: ByteArray, o: Int) = le(b).getInt(o)
    private fun u64(b: ByteArray, o: Int) = le(b).getLong(o)

    private fun region(p: Ntfs.Plan, offset: Long, length: Int): ByteArray {
        val r = p.regions.first { it.offset <= offset && offset + length <= it.offset + it.data.size }
        val at = (offset - r.offset).toInt()
        return r.data.copyOfRange(at, at + length)
    }

    /** MFT record [n] as stored, and with the fixup undone. */
    private fun record(p: Ntfs.Plan, n: Int): Pair<ByteArray, ByteArray> {
        val raw = region(p, p.mftOffset + n.toLong() * p.recordBytes, p.recordBytes)
        val out = raw.copyOf()
        val usa = u16(raw, 4)
        for (i in 0 until u16(raw, 6) - 1) raw.copyInto(out, i * 512 + 510, usa + 2 + i * 2, usa + 4 + i * 2)
        return raw to out
    }

    private fun attribute(record: ByteArray, type: Int, name: String = ""): ByteArray {
        var at = u16(record, 20)
        while (u32(record, at) != -1) {
            val a = record.copyOfRange(at, at + u32(record, at + 4))
            if (u32(a, 0) == type && String(a, u16(a, 10), u8(a, 9) * 2, Charsets.UTF_16LE) == name) return a
            at += a.size
        }
        throw AssertionError("no attribute $type $name")
    }

    /** The clusters' bytes of a non-resident attribute made here (one run). */
    private fun content(p: Ntfs.Plan, attr: ByteArray, length: Int): ByteArray {
        val at = u16(attr, 32)
        val n = u8(attr, at) and 15
        var lcn = 0L
        for (i in (u8(attr, at) shr 4) - 1 downTo 0) lcn = lcn shl 8 or u8(attr, at + 1 + n + i).toLong()
        return region(p, p.partitionOffset + lcn * 4096, length)
    }

    /** What every plan must hold, whatever its size. */
    private fun checkLayout(p: Ntfs.Plan) {
        for ((a, b) in p.regions.zipWithNext()) assertTrue(a.offset + a.data.size <= b.offset)
        for (r in p.regions) assertEquals(listOf(0L, 0L), listOf(r.offset % p.sector, r.data.size.toLong() % p.sector))
        assertTrue(p.regions.last().let { it.offset + it.data.size <= p.driveBytes })
        val end = p.partitionOffset + p.clusterCount * p.clusterBytes
        val used = ArrayList<Pair<Long, Long>>()
        for (f in p.files) {
            if (f.size == 0L) {
                assertEquals(0L, f.offset)
                continue
            }
            assertEquals(0L, (f.offset - p.partitionOffset) % p.clusterBytes)
            assertTrue(f.offset >= p.partitionOffset && f.offset + f.size <= end)
            val stop = f.offset + (f.size + p.clusterBytes - 1) / p.clusterBytes * p.clusterBytes
            used.add(f.offset to stop)
            for (r in p.regions) assertTrue(f.name, !(r.offset < stop && r.offset + r.data.size > f.offset))
        }
        used.sortBy { it.first }
        for ((a, b) in used.zipWithNext()) assertTrue(a.second <= b.first)
    }

    // ---------------------------------------------------------------- the plan

    @Test
    fun golden() {
        // Unit tests run in android/app; the golden file is shared with the desktop's tests.
        // A volume id can use all 64 bits, more than the JSON reader's Long holds, so they are read apart.
        val text = File("../../tests/ntfs_golden.json").readText()
        val id = Regex("\"volume_id\"\\s*:\\s*(\\d+)")
        val ids = id.findAll(text).map { java.lang.Long.parseUnsignedLong(it.groupValues[1]) }.toList()
        val cases = (Json.parse(id.replace(text, "\"volume_id\": 0")) as Map<*, *>)["cases"] as List<*>
        assertEquals(4, cases.size)
        assertEquals(4, ids.size)
        cases.map { it as Map<*, *> }.forEachIndexed { i, c ->
            val name = c["name"] as String
            val files = (c["files"] as List<*>).map { f -> (f as List<*>).let { it[0] as String to it[1] as Long } }
            val now = LocalDateTime.parse(c["now"] as String).toInstant(ZoneOffset.UTC)
            val p = Ntfs.plan(c["drive_bytes"] as Long, (c["sector"] as Long).toInt(), files, ids[i], now)
            assertEquals(name, c["placed"], p.files.map { listOf(it.name, it.size, it.offset) })
            assertEquals(name, c["skipped"], p.skipped)
            val h = MessageDigest.getInstance("SHA-256")
            p.regions.forEach { h.update(it.data) }
            assertEquals(name, c["regions_sha256"], h.digest().joinToString("") { "%02x".format(it) })
        }
    }

    @Test
    fun plans() {
        for (drive in listOf(64 * MIB, GB, 64 * GB, 2L shl 40)) {
            for (files in listOf(emptyList(), listOf("one.bin" to 5000L), smallFiles())) {
                val p = plan(drive, files = files)
                assertEquals(MIB, p.partitionOffset)
                assertEquals(drive / 4096 * 4096, p.partitionOffset + p.partitionBytes)
                assertEquals(listOf(4096, 1024), listOf(p.clusterBytes, p.recordBytes))
                assertEquals(p.partitionBytes / 4096 - 1, p.clusterCount)
                assertEquals(files.size, p.files.size)
                checkLayout(p)
                val total = p.regions.sumOf { it.data.size.toLong() }
                assertTrue(total - p.clusterCount / 8 < 8 * MIB)
                if (drive <= 2_000 * GB) assertTrue(total < 64 * MIB) // at 2 TiB the cluster bitmap alone is 64 MiB
            }
        }
    }

    @Test
    fun mbrAndBootSectors() {
        for (sector in listOf(512, 4096)) {
            val p = plan(300 * MIB + 3 * sector, sector)
            val start = (MIB / sector).toInt()
            val count = (p.partitionBytes / sector).toInt()
            val mbr = region(p, 0, MIB.toInt())
            assertEquals(0x55667788 xor 0x11223344, u32(mbr, 440))
            assertArrayEquals(byteArrayOf(0, -2, -1, -1, 7, -2, -1, -1), mbr.copyOfRange(446, 454))
            assertEquals(listOf(start, count), listOf(u32(mbr, 454), u32(mbr, 458)))
            assertEquals(listOf(0x55, 0xAA), listOf(u8(mbr, 510), u8(mbr, 511)))
            for (r in listOf(440 until 444, 446 until 462, 510 until 512)) mbr.fill(0, r.first, r.last + 1)
            assertTrue(mbr.all { it == 0.toByte() })
            val boot = region(p, MIB, sector)
            assertEquals("ëR\u0090NTFS    ", String(boot, 0, 11, Charsets.ISO_8859_1))
            assertEquals(listOf(sector, 4096 / sector, 0xF8, 63, 255, start), listOf(u16(boot, 11), u8(boot, 13), u8(boot, 21), u16(boot, 24), u16(boot, 26), u32(boot, 28)))
            assertEquals(listOf(count - 1L, 4L, VOLUME_ID), listOf(u64(boot, 40), u64(boot, 48), u64(boot, 72)))
            assertEquals(listOf(if (sector == 512) 0xF6 else 1, 1), listOf(u8(boot, 64), u8(boot, 68)))
            assertEquals(listOf(0x55, 0xAA), listOf(u8(boot, 510), u8(boot, 511)))
            assertArrayEquals(boot, region(p, MIB + p.partitionBytes - sector, sector))
        }
    }

    @Test
    fun aPlanFor4096ByteSectors() {
        val p = plan(32 * GB, 4096, smallFiles(40))
        assertEquals(listOf(4096, 4096), listOf(p.recordBytes, p.clusterBytes))
        checkLayout(p)
    }

    @Test
    fun theMirrorMatchesTheFirstFourRecords() {
        for (sector in listOf(512, 4096)) {
            val p = plan(100 * MIB, sector, listOf("a" to 1L))
            val size = 4 * p.recordBytes
            val mirror = u64(region(p, MIB, sector), 56)
            assertArrayEquals(region(p, p.mftOffset, size), region(p, MIB + mirror * 4096, size))
        }
    }

    @Test
    fun securityHash() {
        val sd = Ntfs.securityDescriptor(Ntfs.ADMINS, listOf(Ntfs.Ace(Ntfs.SYSTEM, 0x120089), Ntfs.Ace(Ntfs.ADMINS, 0x120089)))
        assertEquals(0xF80312F0.toInt(), Ntfs.securityHash(sd)) // what mkntfs stores for the same one
    }

    @Test
    fun mftBitmapLeaves16To23ClearAndEmpty() {
        for (sector in listOf(512, 4096)) {
            val p = plan(64 * MIB, sector, listOf("a" to 1L))
            val bits = content(p, attribute(record(p, 0).second, 0xB0), 4096)
            val used = (0 until p.mftRecords).filter { u8(bits, it / 8) shr (it % 8) and 1 == 1 }
            assertEquals((0 until 16) + (24 until 28), used)
            for (n in 16 until 24) {
                val (raw, fixed) = record(p, n)
                assertEquals("FILE", String(raw, 0, 4, Charsets.US_ASCII))
                assertEquals(listOf(1, 0), listOf(u8(raw, 510), u8(raw, 511)))
                assertEquals(listOf(0, n), listOf(u16(fixed, 22), u32(fixed, 44))) // not in use
                assertEquals(-1, u32(fixed, u16(fixed, 20))) // no attributes
            }
        }
    }

    @Test
    fun badClusBadStreamAsMkntfs() {
        val p = plan(64 * MIB)
        val a = attribute(record(p, 8).second, 0x80, "\$Bad")
        val size = p.clusterCount * 4096
        assertEquals(listOf(80, 0, 72, 0), listOf(a.size, u16(a, 12), u16(a, 32), u16(a, 34)))
        assertEquals(listOf(0L, p.clusterCount - 1, size, size, 0L), listOf(16, 24, 40, 48, 56).map { u64(a, it) })
    }

    @Test
    fun upcaseIsTheWindowsTableAndTheDesktopsFile() {
        val p = plan(64 * MIB)
        assertEquals(UPCASE_SHA256, sha(content(p, attribute(record(p, 10).second, 0x80), 131072)))
        assertArrayEquals(
            File("../../handheld_forge/ntfs_upcase.bin").readBytes(),
            File("src/main/resources/ntfs_upcase.bin").readBytes(),
        )
    }

    @Test
    fun twoTibIsTheLimitAtAnySectorSize() {
        val limit = 1L shl 41
        for (sector in listOf(512, 4096)) {
            refused("This drive is over 2 TB, which this app can't set up.", limit + sector, sector)
            checkLayout(plan(limit - sector, sector))
            checkLayout(plan(limit, sector))
        }
    }

    private fun refused(text: String, drive: Long, sector: Int = 512, files: List<Pair<String, Long>> = emptyList()) {
        val e = assertThrows(IllegalArgumentException::class.java) { plan(drive, sector, files) }
        assertTrue("${e.message} should say $text", e.message!!.contains(text))
    }

    @Test
    fun refusals() {
        refused("This drive is too small", 64 * MIB - 512)
        refused("This drive is too small", 32 * MIB, 4096)
        refused("This drive uses 2048-byte sectors, which this app can't set up.", 300 * MIB, 2048)
        refused("These files don't fit on the drive.", 64 * MIB, files = listOf("A.BIN" to 64 * MIB))
        refused("These files don't fit on the drive.", 64 * MIB, files = listOf("A.BIN" to Long.MAX_VALUE, "B.BIN" to Long.MAX_VALUE))
        refused("The name ${"a".repeat(40)}... is too long.", 64 * MIB, files = listOf("a".repeat(256) to 1L))
        plan(1L shl 41)
        plan(64 * MIB, files = listOf("a".repeat(255) to 1L))
        plan(8 * GB, files = listOf("A.BIN" to 5 * GB))
    }

    @Test
    fun theLastClusterCanBeFilled() {
        var low = 0L
        var high = 64 * MIB / 4096
        while (low < high) { // the largest one file that fits
            val mid = (low + high + 1) / 2
            try {
                plan(64 * MIB, files = listOf("A.BIN" to mid * 4096))
                low = mid
            } catch (e: IllegalArgumentException) {
                high = mid - 1
            }
        }
        val p = plan(64 * MIB, files = listOf("A.BIN" to low * 4096))
        assertEquals(MIB + p.clusterCount * 4096, p.files[0].offset + low * 4096)
        checkLayout(p)
    }

    // ---------------------------------------------------------------- names

    @Test
    fun duplicatesAndForbiddenCharactersAsOnFat32() {
        val p = plan(64 * MIB, files = listOf("MSI.ROM" to 1L, "msi.rom" to 2L, "a:b?.rom" to 3L, "..." to 4L))
        assertEquals(listOf(0 to "MSI.ROM", 2 to "a_b_.rom", 3 to "_"), p.files.map { it.source to it.name })
        assertEquals(listOf("msi.rom"), p.skipped)
    }

    @Test
    fun aSystemFilesNameIsLeftOut() {
        val p = plan(64 * MIB, files = listOf("\$mft" to 1L, "\$Extend" to 1L, "ok" to 1L))
        assertEquals(listOf("ok"), p.files.map { it.name })
        assertEquals(listOf("\$mft", "\$Extend"), p.skipped)
    }

    @Test
    fun windowsReservedNamesAreLeftOut() {
        val bad = listOf("CON", "prn", "Aux.rom", "nul.tar.gz", "COM1", "com9.bin", "LPT1.txt", "lpt9", "CON .txt")
        val good = listOf("CONSOLE", "COM0", "COM10", "LPT", "a.con", "xNUL", " CON")
        val p = plan(64 * MIB, files = (bad + good).map { it to 1L })
        assertEquals(good, p.files.map { it.name })
        assertEquals(bad, p.skipped)
    }

    @Test
    fun theLogSaysNtfsAndWhyANameWasLeftOut() {
        val lines = ArrayList<String>()
        disk().use { dev ->
            val p = plan(64 * MIB, files = listOf("CON" to 0L, "a" to 0L, "A" to 0L))
            Ntfs.write(dev, p, List(3) { { ByteArray(0).inputStream() } }, { _, _, _ -> }, { lines.add(it) }, { false })
        }
        assertTrue(lines.toString(), "Left out CON: Windows keeps that name for itself" in lines)
        assertTrue(lines.toString(), "Left out A: another file already has that name" in lines)
        assertTrue(lines.toString(), lines.any { it.startsWith("Making a 0.1 GB NTFS partition") })
    }

    // ---------------------------------------------------------------- written drives

    private fun disk(sector: Int = 512, size: Long = 64 * MIB) = FileDisk(tmp.newFile(), size / sector, sector)

    private fun BlockDevice.sectors(lba: Long, n: Int) = ByteArray(n * blockSize).also { read(lba, n, it) }

    private fun zip(files: List<Pair<String, Long>>): File = tmp.newFile().apply {
        ZipOutputStream(outputStream()).use { z ->
            for ((name, size) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(body(name, size))
                z.closeEntry()
            }
        }
    }

    private fun make(
        dev: BlockDevice,
        file: File,
        stage: StageFn = { _, _, _ -> },
        cancel: () -> Boolean = { false },
    ): Ntfs.Plan {
        val s = Fat32.sourcesFor(file)
        val p = plan(dev.sizeBytes, dev.blockSize, s.files)
        Ntfs.write(dev, p, s.openers, stage, {}, cancel)
        return p
    }

    /** Writes a drive with [files] and checks that the app's reader lists exactly them, with their bytes. */
    private fun check(sector: Int, size: Long, files: List<Pair<String, Long>>): Ntfs.Plan = disk(sector, size).use { dev ->
        dev.write(0, (MIB / sector).toInt(), ByteArray(MIB.toInt()) { -86 })
        dev.write(dev.blockCount - 33, 33, ByteArray(33 * sector) { -86 })
        val last = HashMap<Stage, Pair<Long, Long>>()
        val p = if (files.isEmpty()) {
            plan(size, sector).also { Ntfs.write(dev, it, emptyList(), { _, _, _ -> }, {}, { false }) }
        } else {
            make(dev, zip(files), stage = { s, d, t -> last[s] = d to t })
        }
        if (files.isNotEmpty()) {
            assertEquals(setOf(Stage.WRITE, Stage.CHECK), last.keys)
            for ((done, total) in last.values) assertEquals(total, done)
        }
        assertArrayEquals(ByteArray((MIB - sector).toInt()), dev.sectors(1, (MIB / sector).toInt() - 1))
        val listed = Ntfs.readVolume(dev)
        assertEquals(files.size, listed.size)
        assertEquals(files.toMap(), listed.associate { it.name to it.size })
        for (e in listed) {
            if (e.size == 0L) continue
            val got = dev.sectors(e.offset / sector, ((e.size + sector - 1) / sector).toInt()).copyOf(e.size.toInt())
            assertArrayEquals(e.name, body(e.name, e.size), got)
        }
        // Folder order: by UTF-16 unit, upper-cased. These test names have no case outside Latin-1.
        val names = listed.map { it.name }
        assertEquals(names.sortedBy { n -> String(CharArray(n.length) { n[it].uppercaseChar() }) }, names)
        p
    }

    @Test
    fun noFile() {
        check(512, 64 * MIB, emptyList())
        check(512, GB / 512 * 512, emptyList())
    }

    @Test
    fun oneFile() {
        for (sector in listOf(512, 4096)) check(sector, 64 * MIB, listOf("GIGABYTE.bin" to 3 * MIB + 77))
    }

    @Test
    fun threeHundredFilesUseIndexBlocks() {
        for ((sector, size) in listOf(512 to 64 * MIB, 4096 to 100 * MIB, 512 to GB / 4096 * 4096)) {
            val p = check(sector, size, smallFiles())
            assertTrue(p.regions.any { it.data.size >= 4 && String(it.data, 0, 4, Charsets.US_ASCII) == "INDX" })
        }
    }

    @Test
    fun deepIndexWithLongNames() {
        // six names to a block, so the index needs several levels
        check(512, 64 * MIB, (0 until 300).map { "%04d".format(it) + "n".repeat(240) to 0L })
    }

    @Test
    fun everyCountAroundTheFirstSplit() {
        for (n in 1 until 40) check(512, 64 * MIB, (0 until n).map { "f%02d".format(it) to 1L })
    }

    /** A drive with old data in sector 0, to show a refused or stopped job didn't touch it. */
    private fun marked() = disk().also { it.write(0, 1, ByteArray(512) { 0x5A }) }

    private fun untouched(dev: BlockDevice) {
        assertArrayEquals(ByteArray(512) { 0x5A }, dev.sectors(0, 1))
        assertArrayEquals(ByteArray(64 * 512), dev.sectors(1, 64))
        assertArrayEquals(ByteArray(64 * 512), dev.sectors(2048, 64))
    }

    @Test
    fun aNegativeFileSizeAndAnMftOver256MibAreRefused() {
        refused("These files don't fit on the drive.", GB, files = listOf("a" to -1L))
        // 262144 records of 1 KiB are 256 MiB: one more file than fits in them.
        val many = List(262_144 - 24 + 1) { "f%06d".format(it) to 0L }
        refused("These files don't fit on the drive.", 4 * GB, files = many)
    }

    @Test
    fun aMissingUpcaseTableSaysSo() {
        val e = assertThrows(IOException::class.java) { Ntfs.unpackUpcase(null) }
        assertEquals("The NTFS table is missing from the app", e.message)
    }

    @Test
    fun tooBigCancelAndAPlanForAnotherDriveLeaveTheDriveAlone() {
        marked().use { dev ->
            val big = tmp.newFile().apply { writeBytes(ByteArray((64 * MIB).toInt())) }
            val full = assertThrows(IllegalArgumentException::class.java) { make(dev, big) }
            assertTrue(full.message!!.contains("don't fit"))
            assertThrows(CancelledException::class.java) { make(dev, zip(listOf("a" to 1L)), cancel = { true }) }
            val other = assertThrows(IllegalArgumentException::class.java) {
                Ntfs.write(dev, plan(300 * MIB), emptyList(), { _, _, _ -> }, {}, { false })
            }
            assertTrue(other.message!!.contains("different drive"))
            untouched(dev)
        }
    }

    @Test
    fun readBackCatchesABadDrive() {
        val s = Fat32.sourcesFor(tmp.newFile().apply { writeBytes(body("a.bin", 5000)) })
        val p = plan(64 * MIB, files = s.files)
        for (bad in listOf(MIB / 512, p.files[0].offset / 512)) {
            disk().use { real ->
                // keeps nothing of the write that starts at `bad`
                val forgets = object : BlockDevice by real {
                    override fun write(lba: Long, blocks: Int, buf: ByteArray, offset: Int) =
                        if (lba == bad) real.write(lba, blocks, ByteArray(blocks * 512), 0) else real.write(lba, blocks, buf, offset)
                }
                fun run(verify: Boolean) = Ntfs.write(forgets, p, s.openers, { _, _, _ -> }, {}, { false }, verify)
                val e = assertThrows(WriteException::class.java) { run(true) }
                assertTrue(e.message!!.contains("didn't keep"))
                run(false)
            }
        }
    }

    @Test
    fun readVolumeRefusesAnotherKindOfDrive() {
        disk().use { dev ->
            val e = assertThrows(java.io.IOException::class.java) { Ntfs.readVolume(dev) }
            assertEquals("This isn't an NTFS drive made here.", e.message)
        }
    }
}
