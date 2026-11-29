package io.github.ravenor907.handheldforge

import io.github.ravenor907.handheldforge.core.BlockDevice
import io.github.ravenor907.handheldforge.core.BulkOnly
import io.github.ravenor907.handheldforge.core.CancelledException
import io.github.ravenor907.handheldforge.core.DriveGate
import io.github.ravenor907.handheldforge.core.ExFatFiles
import io.github.ravenor907.handheldforge.core.ExFatVolume
import io.github.ravenor907.handheldforge.core.Ext4
import io.github.ravenor907.handheldforge.core.FakeUsbDrive
import io.github.ravenor907.handheldforge.core.Fat32
import io.github.ravenor907.handheldforge.core.FileDisk
import io.github.ravenor907.handheldforge.core.Ntfs
import io.github.ravenor907.handheldforge.core.PlainDrive
import io.github.ravenor907.handheldforge.core.ScsiDisk
import io.github.ravenor907.handheldforge.core.Stage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** The BIOS update drive job: what the service runs, with a file or a fake stick as the drive. */
class BiosJobTest {
    private val cache = Files.createTempDirectory("bios-cache").toFile().apply { deleteOnExit() }
    private val image = Files.createTempFile("bios", ".img").toFile().apply { deleteOnExit() }
    private val disk = FileDisk(image, 136_000) // about 66 MiB, just big enough
    private val gate = DriveGate()
    private var opened = 0

    private val rom = Random(1).nextBytes(300_000)
    private val note = "flash me".toByteArray()

    private fun zip(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z ->
            files.forEach { (n, d) ->
                z.putNextEntry(ZipEntry(n))
                z.write(d)
                z.closeEntry()
            }
        }
    }.toByteArray()

    private fun run(
        bytes: ByteArray,
        name: String,
        dev: BlockDevice = disk,
        size: Long = bytes.size.toLong(),
        cancel: () -> Boolean = { false },
        onOpen: () -> Unit = {},
        onClose: () -> Unit = {},
        onErase: () -> Unit = {},
        expected: Long = dev.sizeBytes,
        open: () -> InputStream = { ByteArrayInputStream(bytes) },
    ) = BiosJob.run(
        open, name, size, cache, expected,
        { use ->
            gate.enter("stick", 0)!!.use {
                opened++
                onOpen()
                use(dev)
                onClose()
            }
        },
        { _, _, _ -> }, {}, cancel, verify = true, onErase = onErase,
    )

    private fun assertDriveFree() = gate.enter("stick", 0).let {
        assertNotNull("a second tool can open the drive without replugging", it)
        it!!.close()
    }

    private fun assertCacheEmpty() = assertEquals(emptyList<String>(), cache.list()!!.toList())

    private fun assertUntouched() {
        val buf = ByteArray(512 * 128)
        for (lba in 0 until disk.blockCount step 128) {
            disk.read(lba, minOf(128L, disk.blockCount - lba).toInt(), buf)
            assertTrue("the drive was written to", buf.all { it == 0.toByte() })
        }
    }

    @Test
    fun aSingleFileLandsUnderTheConfirmedName() {
        var erased = false
        val done = run(rom, "MSI.ROM", onErase = { erased = true })
        assertEquals(listOf("MSI.ROM"), done.names)
        assertTrue(done.released)
        assertTrue(erased)
        val back = Fat32.readVolume(disk).single()
        assertEquals("MSI.ROM", back.name)
        assertArrayEquals(rom, back.data)
        assertDriveFree()
        assertCacheEmpty()
    }

    @Test
    fun aZipIsCopiedToTheCacheReadFromThereAndDeleted() {
        val bytes = zip("bios/GIGABYTE.bin" to rom, "readme.txt" to note)
        var reads = 0
        var cached = 0
        var readsAtOpen = 0
        val done = run(
            bytes, "board.zip",
            onOpen = {
                cached = cache.list()!!.size
                readsAtOpen = reads
            },
        ) {
            reads++
            ByteArrayInputStream(bytes)
        }
        assertEquals(listOf("GIGABYTE.bin", "readme.txt"), done.names)
        assertEquals("the zip is in the cache while the drive is made", 1, cached)
        assertEquals("the picked file isn't read again once it's cached", readsAtOpen, reads)
        val back = Fat32.readVolume(disk)
        assertArrayEquals(rom, back[0].data)
        assertArrayEquals(note, back[1].data)
        assertDriveFree()
        assertCacheEmpty()
    }

    @Test
    fun aFakeUsbStickGetsTheFile() {
        val stick = ScsiDisk(BulkOnly(FakeUsbDrive(blocks = 136_000, maxTransfer = 64 * 1024))).init()
        run(rom, "bios.cap", dev = stick)
        assertArrayEquals(rom, Fat32.readVolume(stick).single().data)
        assertDriveFree()
    }

    @Test
    fun aFileThatDoesntFitIsRefusedBeforeTheDriveChanges() {
        var erased = false
        val e = assertThrows(IllegalArgumentException::class.java) {
            run(rom, "huge.rom", size = 100L shl 20, onErase = { erased = true })
        }
        assertEquals("These files don't fit on the drive.", e.message)
        assertFalse(erased)
        assertUntouched()
        assertDriveFree()
    }

    @Test
    fun aDamagedZipIsRefusedAndItsCopyDeleted() {
        val bytes = zip("a.rom" to rom).copyOf(200)
        assertThrows(IllegalArgumentException::class.java) { run(bytes, "bad.zip") }
        assertUntouched()
        assertDriveFree()
        assertCacheEmpty()
    }

    @Test
    fun aFileOfUnknownSizeIsRefusedWithoutOpeningTheDrive() {
        assertThrows(IOException::class.java) { run(rom, "x.rom", size = -1) }
        assertEquals(0, opened)
    }

    @Test
    fun cancelWhileTheDriveIsWrittenEndsCleanly() {
        var erased = false
        assertThrows(CancelledException::class.java) {
            run(zip("a.rom" to rom), "a.zip", cancel = { erased }, onErase = { erased = true })
        }
        assertTrue(erased)
        assertDriveFree()
        assertCacheEmpty()
    }

    @Test
    fun cancelWhileTheZipIsCopiedNeverOpensTheDrive() {
        assertThrows(CancelledException::class.java) { run(zip("a.rom" to rom), "a.zip", cancel = { true }) }
        assertEquals(0, opened)
        assertCacheEmpty()
    }

    @Test
    fun aDriveThatWasntReleasedIsNotCalledSafeToUnplug() {
        val done = run(rom, "a.rom", onClose = { throw IllegalStateException("release failed") })
        assertEquals(listOf("a.rom"), done.names)
        assertFalse(done.released)
        assertDriveFree()
    }

    @Test
    fun theConfirmScreenLooksAtTheFileWithoutKeepingACopy() {
        val bytes = zip("x/GIGABYTE.bin" to rom, "readme.txt" to note)
        val look = BiosJob.look({ ByteArrayInputStream(bytes) }, "board.zip", bytes.size.toLong(), cache, 16_000_000_000)
        assertTrue(look.zip)
        assertEquals(listOf("GIGABYTE.bin", "readme.txt"), look.names)
        val single = BiosJob.look({ ByteArrayInputStream(rom) }, "MSI.ROM", rom.size.toLong(), cache, null)
        assertFalse(single.zip)
        assertEquals(listOf("MSI.ROM"), single.names)
        assertThrows(IllegalArgumentException::class.java) {
            BiosJob.look({ ByteArrayInputStream(rom) }, "a.rom", 100L shl 20, cache, disk.sizeBytes)
        }
        assertCacheEmpty()
    }

    @Test
    fun aDriveThatIsNotTheConfirmedSizeIsNeverWritten() {
        // -1: the confirm screen didn't know the size.
        for (confirmed in listOf(disk.sizeBytes + 512, -1L)) {
            var erased = false
            val e = assertThrows(IOException::class.java) {
                run(rom, "MSI.ROM", expected = confirmed, onErase = { erased = true })
            }
            assertEquals("This isn't the drive you confirmed. Check the drive and start again.", e.message)
            assertFalse(erased)
            assertUntouched()
            assertDriveFree()
            assertCacheEmpty()
        }
    }

    @Test
    fun aFailureAfterTheFirstWriteSaysTheDriveIsUnfinished() {
        var writes = 0
        val failing = object : BlockDevice by disk {
            override fun write(lba: Long, blocks: Int, buf: ByteArray, offset: Int) {
                if (++writes > 1) throw IOException("the drive stopped answering")
                disk.write(lba, blocks, buf, offset)
            }
        }
        var erased = false
        assertThrows(IOException::class.java) { run(rom, "a.rom", dev = failing, onErase = { erased = true }) }
        assertEquals(2, writes)
        assertTrue(erased)
        assertEquals("The drive is unfinished, so make it again before using it.", BiosJob.driveState(erased))
        assertEquals("The drive wasn't changed.", BiosJob.driveState(false))
        // Some drive errors have no full stop of their own.
        for (message in listOf("No media in the drive", "No media in the drive.")) {
            assertEquals("No media in the drive. The drive wasn't changed.", BiosJob.failure(message, false))
        }
        assertDriveFree()
    }

    @Test
    fun onlySixFileNamesAreListed() {
        val names = (1..7).map { "f$it" }
        assertEquals("f1, f2, f3, f4, f5, f6", BiosJob.shortNames(names.take(6)))
        assertEquals("f1, f2, f3, f4, f5, f6 and 1 more", BiosJob.shortNames(names))
    }

    /** Format drive with FAT32 and no file picked. */
    private fun runEmpty(dev: BlockDevice, expected: Long = dev.sizeBytes, onErase: () -> Unit = {}) = BiosJob.run(
        null, "", -1L, cache, expected,
        { use -> gate.enter("stick", 0)!!.use { use(dev) } },
        { _, _, _ -> }, {}, { false }, verify = true, onErase = onErase,
    )

    private fun BlockDevice.sector(lba: Long) = ByteArray(blockSize).also { read(lba, 1, it) }

    @Test
    fun aDriveWithNoFileIsAnEmptyFat32OfTheSameLayout() {
        var erased = false
        val done = runEmpty(disk, onErase = { erased = true })
        assertEquals(emptyList<String>(), done.names)
        assertTrue(done.released)
        assertTrue(erased)
        assertEquals(emptyList<String>(), Fat32.readVolume(disk).map { it.name })

        val other = FileDisk(Files.createTempFile("bios", ".img").toFile().apply { deleteOnExit() }, 136_000)
        run(rom, "MSI.ROM", dev = other)
        // The same partition table, apart from the random disk id.
        fun table(d: BlockDevice) = d.sector(0).also { it.fill(0, 440, 444) }
        assertArrayEquals(table(other), table(disk))
        // The same boot sector and its copy, apart from the random volume id.
        for (lba in longArrayOf(2048, 2054)) {
            fun boot(d: BlockDevice) = d.sector(lba).also { it.fill(0, 67, 71) }
            assertArrayEquals(boot(other), boot(disk))
        }
        val info = disk.sector(2049)
        assertEquals("RRaA", String(info, 0, 4, Charsets.ISO_8859_1))
        assertEquals("rrAa", String(info, 484, 4, Charsets.ISO_8859_1))
        assertDriveFree()
        assertCacheEmpty()
    }

    @Test
    fun withNoFileADriveThatIsNotTheConfirmedSizeIsNeverWritten() {
        for (confirmed in listOf(disk.sizeBytes + 512, -1L)) {
            var erased = false
            val e = assertThrows(IOException::class.java) { runEmpty(disk, expected = confirmed, onErase = { erased = true }) }
            assertEquals("This isn't the drive you confirmed. Check the drive and start again.", e.message)
            assertFalse(erased)
            assertUntouched()
            assertDriveFree()
        }
    }

    private fun runAs(
        format: DriveFormat,
        file: ByteArray?,
        name: String = "MSI.ROM",
        dev: BlockDevice = disk,
        expected: Long = dev.sizeBytes,
        verify: Boolean = true,
        onErase: () -> Unit = {},
    ) = BiosJob.run(
        file?.let { b -> { ByteArrayInputStream(b) } }, name, file?.size?.toLong() ?: -1L, cache, expected,
        { use -> gate.enter("stick", 0)!!.use { use(dev) } },
        { _, _, _ -> }, {}, { false }, verify = verify, onErase = onErase, format = format,
    )

    /** NTFS needs at least 64 MiB of drive, which [disk] has. */
    private fun bytesAt(offset: Long, n: Int): ByteArray {
        val all = ByteArray((n + 511) / 512 * 512)
        disk.read(offset / 512, all.size / 512, all)
        return all.copyOf(n)
    }

    @Test
    fun anNtfsDriveWithAndWithoutAFile() {
        for (file in listOf(null, rom)) {
            var erased = false
            val done = runAs(DriveFormat.NTFS, file, onErase = { erased = true })
            val names = if (file == null) emptyList() else listOf("MSI.ROM")
            assertEquals(names, done.names)
            assertTrue(erased && done.released)
            val back = Ntfs.readVolume(disk)
            assertEquals(names, back.map { it.name })
            if (file != null) {
                val planned = Ntfs.plan(disk.sizeBytes, 512, listOf("MSI.ROM" to file.size.toLong()), 1, Instant.now())
                assertEquals(planned.files.single().offset, back.single().offset)
                assertArrayEquals(file, bytesAt(back.single().offset, file.size))
            }
            assertDriveFree()
            assertCacheEmpty()
        }
    }

    @Test
    fun anExt4DriveWithAndWithoutAFile() {
        for (file in listOf(null, rom)) {
            var erased = false
            val done = runAs(DriveFormat.EXT4, file, onErase = { erased = true })
            val names = if (file == null) emptyList() else listOf("MSI.ROM")
            assertEquals(names, done.names)
            assertTrue(erased && done.released)
            assertEquals(names.map { Ext4.Entry(it, rom.size.toLong()) }, Ext4.readVolume(disk))
            if (file != null) {
                val planned = Ext4.plan(disk.sizeBytes, 512, listOf("MSI.ROM" to file.size.toLong()), UUID(1, 2), Instant.now())
                assertArrayEquals(file, bytesAt(planned.files.single().offset, file.size))
            }
            assertDriveFree()
            assertCacheEmpty()
        }
    }

    private fun exfatFiles(): Map<String, ByteArray> {
        val v = ExFatVolume.open(disk, PlainDrive.START)
        return v.files().associate { it.name to v.readFile(it.name, 1 shl 20)!! }
    }

    @Test
    fun anExfatDriveWithASingleFileUnderTheConfirmedName() {
        for (verify in listOf(true, false)) {
            var erased = false
            val done = runAs(DriveFormat.EXFAT, rom, verify = verify, onErase = { erased = true })
            assertEquals(listOf("MSI.ROM"), done.names)
            assertTrue(erased && done.released)
            val back = exfatFiles()
            assertEquals(setOf("MSI.ROM"), back.keys)
            assertArrayEquals(rom, back.getValue("MSI.ROM"))
            assertDriveFree()
        }
    }

    @Test
    fun anExfatDriveGetsEveryFileOfAZipOnce() {
        val bytes = zip("bios/GIGABYTE.bin" to rom, "readme.txt" to note, "x/README.TXT" to rom, "empty" to ByteArray(0))
        val done = runAs(DriveFormat.EXFAT, bytes, name = "board.zip")
        assertEquals(listOf("GIGABYTE.bin", "readme.txt", "empty"), done.names)
        val back = exfatFiles()
        assertArrayEquals(rom, back.getValue("GIGABYTE.bin"))
        assertArrayEquals(note, back.getValue("readme.txt"))
        assertEquals(0, back.getValue("empty").size)
        assertDriveFree()
        assertCacheEmpty()
    }

    @Test
    fun anExfatReadBackCatchesABadDrive() {
        // The drive loses the file's data: every read of the written sectors comes back changed.
        var checking = false
        val bad = object : BlockDevice by disk {
            override fun read(lba: Long, blocks: Int, buf: ByteArray, offset: Int) {
                disk.read(lba, blocks, buf, offset)
                if (checking && blocks > 500) buf[offset] = (buf[offset] + 1).toByte()
            }
        }
        assertThrows(IOException::class.java) {
            BiosJob.run(
                { ByteArrayInputStream(rom) }, "a.rom", rom.size.toLong(), cache, bad.sizeBytes, { use -> use(bad) },
                { stage, _, _ -> if (stage == Stage.CHECK) checking = true }, {}, { false }, verify = true,
                format = DriveFormat.EXFAT,
            )
        }
    }

    @Test
    fun filesThatDontFitOrDriveOfAnotherSizeLeaveEveryFormatUntouched() {
        for (format in DriveFormat.entries) {
            var erased = false
            val e = assertThrows(IllegalArgumentException::class.java) {
                BiosJob.run(
                    { ByteArrayInputStream(rom) }, "huge.rom", 100L shl 20, cache, disk.sizeBytes, { use -> use(disk) },
                    { _, _, _ -> }, {}, { false }, verify = true, onErase = { erased = true }, format = format,
                )
            }
            assertTrue(e.message, e.message!!.contains("don't fit"))
            val other = assertThrows(IOException::class.java) {
                runAs(format, rom, expected = disk.sizeBytes + 512, onErase = { erased = true })
            }
            assertEquals("This isn't the drive you confirmed. Check the drive and start again.", other.message)
            assertFalse(erased)
            assertUntouched()
            assertDriveFree()
            assertCacheEmpty()
        }
    }

    @Test
    fun aDamagedFileIsNoticedBeforeAnExfatDriveIsErased() {
        var erased = false
        assertThrows(IOException::class.java) {
            // Shorter than its size says: the file changed after it was picked.
            BiosJob.run(
                { ByteArrayInputStream(note) }, "a.rom", 1000, cache, disk.sizeBytes, { use -> use(disk) },
                { _, _, _ -> }, {}, { false }, verify = true, onErase = { erased = true }, format = DriveFormat.EXFAT,
            )
        }
        assertFalse(erased)
        assertUntouched()
    }

    @Test
    fun thePickedFileIsCheckedAgainstTheChosenFormat() {
        fun look(format: DriveFormat, size: Long) =
            BiosJob.look({ ByteArrayInputStream(rom) }, "a.iso", size, cache, 64_000_000_000, format)
        // 5 GB: too big a file for FAT32, fine on the others.
        assertThrows(IllegalArgumentException::class.java) { look(DriveFormat.FAT32, 5_000_000_000) }
        for (format in listOf(DriveFormat.EXFAT, DriveFormat.NTFS, DriveFormat.EXT4)) {
            assertEquals(listOf("a.iso"), look(format, 5_000_000_000).names)
            assertThrows(IllegalArgumentException::class.java) { look(format, 70_000_000_000) }
        }
    }

    @Test
    fun aNameTheFormatKeepsForItselfIsRefusedBeforeAnythingIsWritten() {
        val cases = listOf(
            Triple(DriveFormat.NTFS, "CON.txt", "Windows keeps the name CON.txt for itself."),
            Triple(DriveFormat.NTFS, "\$MFT", "Windows keeps the name \$MFT for itself."),
            Triple(DriveFormat.EXFAT, "nul", "Windows keeps the name nul for itself."),
            Triple(DriveFormat.EXFAT, "com1.bin", "Windows keeps the name com1.bin for itself."),
            Triple(DriveFormat.EXT4, "lost+found", "ext4 keeps the name lost+found for itself."),
        )
        for ((format, name, start) in cases) {
            val message = "$start Give the file another name."
            // On its own, and as one member of a zip.
            for ((bytes, picked) in listOf(rom to name, zip("ok.bin" to note, "dir/$name" to rom) to "board.zip")) {
                val atPick = assertThrows(IllegalArgumentException::class.java) {
                    BiosJob.look({ ByteArrayInputStream(bytes) }, picked, bytes.size.toLong(), cache, disk.sizeBytes, format)
                }
                assertEquals(message, atPick.message)
                var erased = false
                val atRun = assertThrows(IllegalArgumentException::class.java) {
                    BiosJob.run(
                        { ByteArrayInputStream(bytes) }, picked, bytes.size.toLong(), cache, disk.sizeBytes, { use -> use(disk) },
                        { _, _, _ -> }, {}, { false }, verify = true, onErase = { erased = true }, format = format,
                    )
                }
                assertEquals(message, atRun.message)
                assertFalse(erased)
                assertUntouched()
                assertCacheEmpty()
            }
        }
    }

    @Test
    fun namesOnlyAnotherFormatKeepsStillGoOn() {
        for ((format, name) in listOf(DriveFormat.EXT4 to "CON.txt", DriveFormat.NTFS to "lost+found", DriveFormat.EXFAT to "\$MFT")) {
            val look = BiosJob.look({ ByteArrayInputStream(rom) }, name, rom.size.toLong(), cache, disk.sizeBytes, format)
            assertEquals(listOf(name), look.names)
        }
    }

    @Test
    fun exfatTakesForOneNameWhatTheDriveTakesForOne() {
        val pairs = (0 until 0x10000).map { it.toChar() }.filter { it.uppercaseChar() != it }
        for (c in pairs) {
            val kept = ExFatFiles.plan(disk.sizeBytes, 512, listOf("a$c" to 0L, "A${c.uppercaseChar()}" to 0L))
            assertEquals("U+%04X".format(c.code), 1, kept.size)
        }
    }

    @Test
    fun aDriveAFormatCantBeMadeOnIsSaidBeforeAnyFileIsPicked() {
        val huge = 3L shl 40
        for (format in listOf(DriveFormat.EXFAT, DriveFormat.NTFS, DriveFormat.EXT4)) {
            val said = BiosJob.refusal(format, huge)
            assertTrue("${format.label}: $said", said != null && "2 TB" in said)
        }
        for (format in DriveFormat.entries) {
            assertEquals(null, BiosJob.refusal(format, 64_000_000_000))
            assertEquals(null, BiosJob.refusal(format, null))
        }
    }

    @Test
    fun theFormatJobStaysAwakeAsLongAsTheImportJob() {
        // The service can't run in a unit test, so this reads what it asks Android for.
        val source = File("src/main/java/io/github/ravenor907/handheldforge/ForgeService.kt").readText()
        fun wake(job: String) = source.substringAfter("private fun $job(").substringAfter("wake.acquire(").substringBefore(")")
        assertEquals("4 * 60 * 60 * 1000L", wake("runImport"))
        assertEquals(wake("runImport"), wake("runBios"))
    }
}
