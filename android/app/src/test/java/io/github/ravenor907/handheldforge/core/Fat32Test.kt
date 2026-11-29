package io.github.ravenor907.handheldforge.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

private const val MIB = 1L shl 20
private const val EOC = 0x0FFFFFFF
private val NOW = LocalDateTime.of(2026, 11, 29, 5, 2, 31)

private fun plan(drive: Long, sector: Int = 512, files: List<Pair<String, Long>> = emptyList()) =
    Fat32.plan(drive, sector, files, 0x11223344, 0x55667788, NOW)

private fun region(p: Fat32.Plan, offset: Long, length: Int): ByteArray {
    val r = p.regions.first { it.offset <= offset && offset + length <= it.offset + it.data.size }
    val at = (offset - r.offset).toInt()
    return r.data.copyOfRange(at, at + length)
}

private fun rootEntries(p: Fat32.Plan) =
    region(p, p.rootOffset, p.rootBytes).toList().chunked(32) { it.toByteArray() }.filter { it[0] != 0.toByte() }

private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
private fun u8(b: ByteArray, o: Int) = b[o].toInt() and 0xFF
private fun u16(b: ByteArray, o: Int) = le(b).getShort(o).toInt() and 0xFFFF
private fun u32(b: ByteArray, o: Int) = le(b).getInt(o)
private fun ascii(b: ByteArray, from: Int, to: Int) = String(b, from, to - from, Charsets.ISO_8859_1)

class Fat32Test {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun geometry() {
        // drive bytes, sector, partition end, cluster bytes, clusters, FAT sectors
        val cases = listOf(
            listOf(65 * MIB, 512, 68157440, 512, 129022, 1009),
            listOf(256 * MIB, 512, 268435456, 512, 514174, 4017),
            listOf(8_000_000_000, 512, 7999586304, 4096, 1948957, 15227),
            listOf(16_000_000_000, 512, 15999172608, 8192, 1950988, 15243),
            listOf(32_000_000_000, 512, 31999393792, 16384, 1952069, 15251),
            listOf(64_000_000_000, 512, 31999393792, 16384, 1952069, 15251),
            listOf(1_000_000_000_000, 512, 31999393792, 16384, 1952069, 15251),
            listOf(32_000_000_000, 4096, 31999393792, 16384, 1952062, 1907),
        ).map { row -> row.map { it.toLong() } }
        for (row in cases) {
            val (drive, sector, end, cluster, clusters) = row
            val p = plan(drive, sector.toInt())
            assertEquals(MIB, p.partitionOffset)
            assertEquals("end of $drive", end, p.partitionOffset + p.partitionBytes)
            assertEquals("geometry of $drive", listOf(cluster, clusters, row[5]), listOf(p.clusterBytes.toLong(), p.clusterCount, p.fatSectors.toLong()))
        }
    }

    @Test
    fun clusterSizeBoundaries() {
        for ((size, cluster) in listOf(260L to 512, 261L to 4096, 8192L to 4096, 8193L to 8192, 16384L to 8192, 16385L to 16384)) {
            assertEquals("$size MiB", cluster, plan((size + 1) * MIB).clusterBytes)
        }
    }

    @Test
    fun mbrBootSectorAndFsInfo() {
        for (sector in listOf(512, 4096)) {
            val p = plan(300 * MIB, sector, listOf("MSI.ROM" to 1000L))
            val mbr = region(p, 0, MIB.toInt())
            val start = (MIB / sector).toInt()
            val count = (299 * MIB / sector).toInt()
            assertEquals(0x55667788, u32(mbr, 440))
            assertArrayEquals(byteArrayOf(0, -2, -1, -1, 0x0C, -2, -1, -1), mbr.copyOfRange(446, 454))
            assertEquals(listOf(start, count), listOf(u32(mbr, 454), u32(mbr, 458)))
            assertEquals(listOf(0x55, 0xAA), listOf(u8(mbr, 510), u8(mbr, 511)))
            for (r in listOf(440 until 444, 446 until 462, 510 until 512)) mbr.fill(0, r.first, r.last + 1)
            assertTrue(mbr.all { it == 0.toByte() })
            val boot = region(p, MIB, sector)
            assertEquals("ëX\u0090MSDOS5.0", ascii(boot, 0, 11))
            assertEquals(
                listOf(sector, p.clusterBytes / sector, 32, 2, 0, 0, 0xF8, 0, 63, 255),
                listOf(u16(boot, 11), u8(boot, 13), u16(boot, 14), u8(boot, 16), u16(boot, 17), u16(boot, 19), u8(boot, 21), u16(boot, 22), u16(boot, 24), u16(boot, 26)),
            )
            assertEquals(listOf(start, count, p.fatSectors, 0, 2), listOf(u32(boot, 28), u32(boot, 32), u32(boot, 36), u32(boot, 40), u32(boot, 44)))
            assertEquals(listOf(1, 6), listOf(u16(boot, 48), u16(boot, 50)))
            assertEquals("\u0000".repeat(12) + "\u0080\u0000)D3\"\u0011BIOS       FAT32   ", ascii(boot, 52, 90))
            assertEquals(listOf(0x55, 0xAA), listOf(u8(boot, 510), u8(boot, 511)))
            assertArrayEquals(boot, region(p, MIB + 6L * sector, sector))
            val info = region(p, MIB + sector, sector)
            assertEquals(listOf("RRaA", "rrAa"), listOf(ascii(info, 0, 4), ascii(info, 484, 488)))
            assertEquals("\u0000\u0000Uª", ascii(info, 508, 512))
            val used = 1 + (1000 + p.clusterBytes - 1) / p.clusterBytes
            assertEquals(listOf((p.clusterCount - used).toInt(), 2 + used), listOf(u32(info, 488), u32(info, 492)))
            assertArrayEquals(info, region(p, MIB + 7L * sector, sector))
        }
    }

    @Test
    fun fatChainsAndZeroedEnds() {
        val p = plan(65 * MIB, files = listOf("A.BIN" to 1500L, "B.BIN" to 0L, "C.BIN" to 512L))
        val len = p.fatSectors * 512
        val fat = region(p, MIB + 32 * 512, len)
        assertArrayEquals(fat, region(p, MIB + 32 * 512 + len, len))
        assertEquals(listOf(0x0FFFFFF8, EOC, EOC, 4, 5, EOC, EOC, 0), (0 until 8).map { u32(fat, it * 4) })
        assertTrue((32 until len).all { fat[it] == 0.toByte() })
        assertArrayEquals(ByteArray(33 * 512), region(p, 65 * MIB - 33 * 512, 33 * 512))
        for ((a, b) in p.regions.zipWithNext()) assertTrue(a.offset + a.data.size <= b.offset)
    }

    @Test
    fun fullVolumeHasNoNextFreeAndFilesWinOverTheZeroedEnd() {
        val size = (plan(65 * MIB).clusterCount - 1) * 512
        val p = plan(65 * MIB, files = listOf("A.BIN" to size))
        val info = region(p, MIB + 512, 512)
        assertEquals(listOf(0, -1), listOf(u32(info, 488), u32(info, 492)))
        val from = p.files[0].offset
        for (r in p.regions) assertTrue(!(r.offset < from + size && r.offset + r.data.size > from))
    }

    @Test
    fun refusals() {
        fun refused(text: String, drive: Long, sector: Int = 512, files: List<Pair<String, Long>> = emptyList()) {
            val e = assertThrows(IllegalArgumentException::class.java) { plan(drive, sector, files) }
            assertTrue("${e.message} should say $text", e.message!!.contains(text))
        }
        refused("too small", 64 * MIB)
        refused("too small", 128 * MIB, 4096)
        refused("sectors", 300 * MIB, 2048)
        refused("4 GB", 32_000_000_000, files = listOf("A.BIN" to (1L shl 32)))
        refused("don't fit", 65 * MIB, files = listOf("A.BIN" to 64 * MIB))
        val room = plan(65 * MIB).clusterCount - 1
        refused("don't fit", 65 * MIB, files = listOf("A.BIN" to room * 512, "B.BIN" to 1L))
        refused("too long", 65 * MIB, files = listOf("a".repeat(256) to 1L))
        plan(32_000_000_000, files = listOf("A.BIN" to (1L shl 32) - 1))
    }

    @Test
    fun golden() {
        // Unit tests run in android/app; the golden file is shared with the desktop's tests.
        val cases = (Json.parse(File("../../tests/fat32_golden.json").readText()) as Map<*, *>)["cases"] as List<*>
        assertEquals(3, cases.size)
        for (c in cases.map { it as Map<*, *> }) {
            fun num(key: String) = c[key] as Long
            val files = (c["files"] as List<*>).map { f -> (f as List<*>).let { it[0] as String to it[1] as Long } }
            val p = Fat32.plan(num("drive_bytes"), num("sector").toInt(), files, num("volume_id").toInt(), num("disk_id").toInt(), LocalDateTime.parse(c["now"] as String))
            val h = MessageDigest.getInstance("SHA-256")
            p.regions.forEach { h.update(it.data) }
            assertEquals(c["name"] as String, c["regions_sha256"], h.digest().joinToString("") { "%02x".format(it) })
        }
    }

    /** Each file's short name and how many long-name entries come before it. */
    private fun shorts(vararg names: String): Pair<Fat32.Plan, List<Pair<String, Int>>> {
        val p = plan(65 * MIB, files = names.map { it to 1L })
        val out = ArrayList<Pair<String, Int>>()
        var long = 0
        for (e in rootEntries(p).drop(1)) {
            if (e[11] == 0x0F.toByte()) long++ else {
                out.add(ascii(e, 0, 11) to long)
                long = 0
            }
        }
        return p to out
    }

    @Test
    fun labelFirstAndPlainName() {
        val (p, s) = shorts("MSI.ROM")
        val label = rootEntries(p)[0]
        assertEquals("BIOS       " to 0x08, ascii(label, 0, 11) to u8(label, 11))
        assertEquals(listOf("MSI     ROM" to 0), s)
        val e = rootEntries(p)[1]
        val time = (5 shl 11) or (2 shl 5) or 15
        val date = (46 shl 9) or (11 shl 5) or 29
        assertEquals(listOf(0x20, 0, 0), listOf(u8(e, 11), u8(e, 12), u8(e, 13)))
        assertEquals(listOf(time, date, date, 0, time, date, 3), (14..26 step 2).map { u16(e, it) })
        assertEquals(1, u32(e, 28))
    }

    @Test
    fun lowerCaseExtensionNeedsALongName() {
        assertEquals(listOf("GIGABY~1BIN" to 1), shorts("GIGABYTE.bin").second)
    }

    @Test
    fun longNameEntries() {
        val name = "a".repeat(36) + ".rom"
        val (p, s) = shorts(name)
        assertEquals(listOf("AAAAAA~1ROM" to 4), s)
        val entries = rootEntries(p).drop(1)
        assertEquals(listOf(0x44, 3, 2, 1), entries.take(4).map { u8(it, 0) })
        var total = 0
        for (i in 0 until 11) total = (((total and 1) shl 7) + (total shr 1) + u8(entries[4], i)) and 0xFF
        assertEquals(setOf(total), entries.take(4).map { u8(it, 13) }.toSet())
        val units = entries.take(4).reversed().joinToString("") { e ->
            String(e.copyOfRange(1, 11) + e.copyOfRange(14, 26) + e.copyOfRange(28, 32), Charsets.UTF_16LE)
        }
        assertEquals(name + "\u0000" + "\uFFFF".repeat(11), units)
    }

    @Test
    fun sameFirstSixCharactersAndTakenAliases() {
        val s = shorts("firmware one.bin", "firmware two.bin", "FIRMWA~3.BIN", "firmware 3.bin").second
        assertEquals(listOf("FIRMWA~1BIN", "FIRMWA~2BIN", "FIRMWA~3BIN", "FIRMWA~4BIN"), s.map { it.first })
    }

    @Test
    fun aShortAliasNeverMatchesAnotherFilesName() {
        assertEquals(listOf("ABCDEF~2ROM", "ABCDEF~3ROM"), shorts("abcdef~1.rom", "abcdefgh.rom").second.map { it.first })
    }

    @Test
    fun tenAliasesShortenTheBase() {
        val s = shorts(*Array(10) { "firmware $it.bin" }).second
        assertEquals("FIRMW~10BIN", s.last().first)
    }

    @Test
    fun forbiddenCharacters() {
        val (p, s) = shorts("a\"*/:<>?\\|\u0001z.rom", "...", "x\uD800y😀. .")
        assertEquals(listOf("a__________z.rom", "_", "x_y😀"), p.files.map { it.name })
        assertEquals("A_____~1ROM", s[0].first)
    }

    @Test
    fun duplicateIsSkipped() {
        val p = plan(65 * MIB, files = listOf("MSI.ROM" to 1L, "msi.rom" to 2L, "B.BIN" to 3L))
        assertEquals(listOf(0 to "MSI.ROM", 2 to "B.BIN"), p.files.map { it.source to it.name })
        assertEquals(listOf("msi.rom"), p.skipped)
    }

    @Test
    fun rootDirectoryGrows() {
        val p = plan(65 * MIB, files = (0 until 40).map { "F$it.BIN" to 1L })
        assertEquals(3 * 512, p.rootBytes)
        assertEquals(p.rootOffset + p.rootBytes, p.files[0].offset)
    }

    private fun disk(sector: Int = 512, mib: Long = 300) = FileDisk(tmp.newFile(), mib * MIB / sector, sector)

    private fun make(
        dev: BlockDevice,
        file: File,
        name: String? = null,
        log: LogFn = {},
        stage: StageFn = { _, _, _ -> },
        cancel: () -> Boolean = { false },
    ): Fat32.Plan {
        val s = Fat32.sourcesFor(file, name)
        val p = plan(dev.sizeBytes, dev.blockSize, s.files)
        Fat32.write(dev, p, s.openers, stage, log, cancel)
        return p
    }

    private fun bios(size: Int = (3 * MIB + 77).toInt()) = tmp.newFile().apply { writeBytes(Random(size).nextBytes(size)) }

    private fun zip(vararg members: Pair<String, ByteArray>, stored: Boolean = false): File = tmp.newFile().apply {
        ZipOutputStream(outputStream()).use { z ->
            for ((name, body) in members) {
                val e = ZipEntry(name)
                if (stored) {
                    e.method = ZipEntry.STORED
                    e.size = body.size.toLong()
                    e.crc = CRC32().apply { update(body) }.value
                }
                z.putNextEntry(e)
                z.write(body)
                z.closeEntry()
            }
        }
    }

    private fun BlockDevice.sectors(lba: Long, n: Int) = ByteArray(n * blockSize).also { read(lba, n, it) }

    /** A drive with old data in sector 0, to show a refused job didn't touch it. */
    private fun marked() = disk(mib = 65).also { it.write(0, 1, ByteArray(512) { 0x5A }) }

    private fun untouched(dev: BlockDevice) {
        assertArrayEquals(ByteArray(512) { 0x5A }, dev.sectors(0, 1))
        assertArrayEquals(ByteArray(64 * 512), dev.sectors(1, 64))
        assertArrayEquals(ByteArray(64 * 512), dev.sectors(2048, 64))
    }

    private fun contents(dev: BlockDevice) = Fat32.readVolume(dev).map { it.name to it.data.toList() }

    @Test
    fun singleFile() {
        for (sector in listOf(512, 4096)) {
            disk(sector).use { dev ->
                val src = bios()
                // old data where the drive must be cleared
                val old = ByteArray((MIB - sector).toInt()) { -86 }
                dev.write(1, old.size / sector, old)
                dev.write(dev.blockCount - 33, 33, old)
                val last = HashMap<Stage, Pair<Long, Long>>()
                make(dev, src, "GIGABYTE.bin", stage = { s, d, t -> last[s] = d to t })
                assertEquals(listOf("GIGABYTE.bin" to src.readBytes().toList()), contents(dev))
                assertArrayEquals(ByteArray(old.size), dev.sectors(1, old.size / sector))
                assertArrayEquals(ByteArray(33 * sector), dev.sectors(dev.blockCount - 33, 33))
                assertEquals(setOf(Stage.WRITE, Stage.CHECK), last.keys)
                for ((done, total) in last.values) assertEquals(total, done)
            }
        }
    }

    @Test
    fun singleFileOverUsb() {
        val usb = FakeUsbDrive(blocks = 65 * 2048, maxTransfer = 64 * 1024)
        val dev = ScsiDisk(BulkOnly(usb)).init()
        val src = bios()
        make(dev, src)
        val got = Fat32.readVolume(dev).single()
        assertEquals(src.name, got.name)
        assertArrayEquals(src.readBytes(), got.data)
    }

    @Test
    fun zipIsFlattened() {
        // known by content, not by name
        val data = listOf(
            "folder/GIGABYTE.bin" to Random(1).nextBytes((2 * MIB).toInt()),
            "folder/deep/Read me first.txt" to "hi".repeat(999).toByteArray(),
            "empty.txt" to ByteArray(0),
            "other/gigabyte.BIN" to "second".toByteArray(),
            "BIOS" to "label clash".toByteArray(),
        )
        disk().use { dev ->
            val logs = ArrayList<String>()
            make(dev, zip(*(listOf("folder/" to ByteArray(0)) + data).toTypedArray()), log = { logs.add(it) })
            val want = data.filter { it.first != "other/gigabyte.BIN" }.map { it.first.substringAfterLast('/') to it.second.toList() }
            assertEquals(want, contents(dev))
            assertTrue(logs.any { "gigabyte.BIN" in it })
        }
    }

    @Test
    fun manyFilesAndNames() {
        val files = (0 until 40).map { "firmware part $it ü 😀.bin" to ByteArray(it * 100) { _ -> it.toByte() } }
        disk(mib = 65).use { dev ->
            make(dev, zip(*files.toTypedArray()))
            assertEquals(files.map { it.first to it.second.toList() }, contents(dev))
        }
    }

    @Test
    fun namesThatFillTheirLongEntriesExactlyAndNamesThatTryToLeave() {
        val names = listOf("a".repeat(9) + ".rom", "b".repeat(22) + ".rom", "c".repeat(35) + ".rom")
        val tricks = listOf("../up.rom", "/abs.rom", "a\\..\\back.rom", "x/..")
        disk(mib = 65).use { dev ->
            make(dev, zip(*(names + tricks).map { it to it.toByteArray() }.toTypedArray()))
            val want = names.map { it to it } + listOf("up.rom", "abs.rom", "back.rom", "_").zip(tricks)
            assertEquals(want.map { it.first to it.second.toByteArray().toList() }, contents(dev))
        }
    }

    @Test
    fun tooBigIsRefusedBeforeTheDriveChanges() {
        for (file in listOf(bios((65 * MIB).toInt()), zip("a.rom" to ByteArray((65 * MIB).toInt())))) {
            marked().use { dev ->
                val e = assertThrows(IllegalArgumentException::class.java) { make(dev, file) }
                assertTrue(e.message!!.contains("don't fit"))
                untouched(dev)
            }
        }
    }

    @Test
    fun zipsThatCantBeUsedAreRefused() {
        fun refused(text: String, file: File) {
            val e = assertThrows(IllegalArgumentException::class.java) { Fat32.sourcesFor(file) }
            assertTrue("${e.message} should say $text", e.message!!.contains(text))
        }
        assertEquals(listOf("y" to 0L), Fat32.sourcesFor(zip("folder/x/" to ByteArray(0), "y" to ByteArray(0))).files)
        refused("no files", zip("folder/" to ByteArray(0)))
        // The flags and the method as the zip's directory states them (its entry starts "PK 1 2").
        fun patched(at: Int, value: Int) = zip("a.rom" to ByteArray(100)).apply {
            val raw = readBytes()
            val dir = (0 until raw.size - 3).first { raw[it] == 0x50.toByte() && raw[it + 1] == 0x4B.toByte() && raw[it + 2] == 1.toByte() && raw[it + 3] == 2.toByte() }
            raw[dir + at] = value.toByte()
            writeBytes(raw)
        }
        refused("password", patched(8, 9))
        refused("kind of zip", patched(10, 12))
        refused("damaged", tmp.newFile().apply { writeBytes(byteArrayOf(0x50, 0x4B, 3, 4, 0, 0, 0, 0)) })
    }

    @Test
    fun aDamagedZipIsFoundBeforeTheDriveChanges() {
        val body = "abc".repeat(1000).toByteArray()
        for (stored in listOf(false, true)) {
            val file = zip("a.rom" to body, stored = stored)
            val raw = file.readBytes()
            raw[35] = (raw[35].toInt() xor 0xFF).toByte() // the first byte of the member's data
            file.writeBytes(raw)
            marked().use { dev ->
                val e = assertThrows(WriteException::class.java) { make(dev, file) }
                assertTrue(e.message, e.message!!.contains("damaged"))
                untouched(dev)
            }
        }
    }

    @Test
    fun aFileThatChangedSizeStopsBeforeTheDriveChanges() {
        for (change in listOf(-1, 1)) {
            marked().use { dev ->
                val src = bios(1000)
                val s = Fat32.sourcesFor(src)
                val p = plan(dev.sizeBytes, files = s.files)
                src.writeBytes(ByteArray(1000 + change))
                val e = assertThrows(WriteException::class.java) { Fat32.write(dev, p, s.openers, { _, _, _ -> }, {}, { false }) }
                assertTrue(e.message!!.contains("changed size"))
                untouched(dev)
            }
        }
    }

    @Test
    fun aUnicodePathFieldDoesNotRenameAZipMember() {
        // Info-ZIP field 0x7075: version 1, the CRC of the plain name, another name. The desktop ignores it.
        val other = "other.rom".toByteArray()
        val crc = CRC32().apply { update("plain.rom".toByteArray()) }.value.toInt()
        val extra = ByteBuffer.allocate(9 + other.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x7075).putShort((5 + other.size).toShort()).put(1).putInt(crc).put(other).array()
        val file = tmp.newFile()
        // Not UTF-8: with that mark set, the field would be skipped anyway.
        ZipOutputStream(file.outputStream(), Charsets.ISO_8859_1).use { z ->
            z.putNextEntry(ZipEntry("plain.rom").apply { this.extra = extra })
            z.closeEntry()
        }
        assertEquals(listOf("plain.rom" to 0L), Fat32.sourcesFor(file).files)
    }

    @Test
    fun aZipMemberLongerThanItsHeaderSaysIsDamaged() {
        val file = zip("a.rom" to "abc".repeat(1000).toByteArray())
        val raw = file.readBytes()
        val dir = (0 until raw.size - 3).first { ascii(raw, it, it + 4) == "PK\u0001\u0002" }
        le(raw).putInt(dir + 24, 1000) // the unpacked size in the zip's directory
        file.writeBytes(raw)
        marked().use { dev ->
            fun image() = MessageDigest.getInstance("SHA-256").digest(dev.sectors(0, dev.blockCount.toInt())).toList()
            val before = image()
            val e = assertThrows(WriteException::class.java) { make(dev, file) }
            assertEquals("This zip file is damaged. Download it again.", e.message)
            assertEquals(before, image())
        }
    }

    @Test
    fun theLoggedSizeHasADotInEveryLanguage() {
        val was = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val logs = ArrayList<String>()
            disk(mib = 65).use { make(it, bios(1000), log = { line -> logs.add(line) }) }
            assertTrue(logs.toString(), logs.any { it.startsWith("Making a 0.1 GB FAT32 partition") })
        } finally {
            Locale.setDefault(was)
        }
    }

    @Test
    fun cancelAndAPlanForAnotherDrive() {
        marked().use { dev ->
            assertThrows(CancelledException::class.java) { make(dev, bios(), cancel = { true }) }
            val e = assertThrows(IllegalArgumentException::class.java) {
                Fat32.write(dev, plan(300 * MIB), emptyList(), { _, _, _ -> }, {}, { false })
            }
            assertTrue(e.message!!.contains("different drive"))
            untouched(dev)
        }
    }

    @Test
    fun readBackCatchesABadDrive() {
        val s = Fat32.sourcesFor(bios(5000))
        val p = plan(65 * MIB, files = s.files)
        fun run(dev: BlockDevice, verify: Boolean) = Fat32.write(dev, p, s.openers, { _, _, _ -> }, {}, { false }, verify)
        for (bad in listOf(MIB / 512, p.files[0].offset / 512)) {
            disk(mib = 65).use { real ->
                // keeps nothing of the write that starts at `bad`
                val forgets = object : BlockDevice by real {
                    override fun write(lba: Long, blocks: Int, buf: ByteArray, offset: Int) =
                        if (lba == bad) real.write(lba, blocks, ByteArray(blocks * 512), 0) else real.write(lba, blocks, buf, offset)
                }
                val e = assertThrows(WriteException::class.java) { run(forgets, true) }
                assertTrue(e.message!!.contains("didn't keep"))
                run(forgets, false)
            }
        }
        disk(mib = 65).use { real ->
            // answers reads of the file without delivering anything
            val silent = object : BlockDevice by real {
                override fun read(lba: Long, blocks: Int, buf: ByteArray, offset: Int) {
                    if (lba != p.files[0].offset / 512) real.read(lba, blocks, buf, offset)
                }
            }
            assertThrows(WriteException::class.java) { run(silent, true) }
        }
    }
}
