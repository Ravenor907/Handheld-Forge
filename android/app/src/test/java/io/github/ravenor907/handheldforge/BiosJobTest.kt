package io.github.ravenor907.handheldforge

import io.github.ravenor907.handheldforge.core.BlockDevice
import io.github.ravenor907.handheldforge.core.BulkOnly
import io.github.ravenor907.handheldforge.core.CancelledException
import io.github.ravenor907.handheldforge.core.DriveGate
import io.github.ravenor907.handheldforge.core.FakeUsbDrive
import io.github.ravenor907.handheldforge.core.Fat32
import io.github.ravenor907.handheldforge.core.FileDisk
import io.github.ravenor907.handheldforge.core.ScsiDisk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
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
}
