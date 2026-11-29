package io.github.ravenor907.handheldforge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Format drive's confirm screen: which job runs, what it says and what it shows. */
class FormatChoiceTest {
    private val size = 32_000_000_000L

    private fun screen(format: DriveFormat, zip: Boolean? = null, reading: Boolean = false, drive: Long? = size) =
        formatScreen(format, zip, reading, drive)

    @Test
    fun theFourFormatsAreOfferedInOrder() {
        assertEquals(listOf("exFAT", "FAT32", "NTFS", "ext4"), DriveFormat.entries.map { it.label })
        assertEquals(
            listOf("Big files, most devices", "BIOS updates, older devices", "Windows PCs", "Linux PCs"),
            DriveFormat.entries.map { it.hint },
        )
    }

    @Test
    fun everyFormatShowsTheFileRow() {
        for (f in DriveFormat.entries) {
            val s = screen(f)
            assertTrue(f.label, s.fileRow)
            assertFalse(s.nameField)
            assertTrue(s.eraseOn)
            assertEquals(if (f == DriveFormat.EXFAT) FormatJob.PLAIN_EXFAT else FormatJob.EMPTY, s.job)
        }
    }

    @Test
    fun aSingleFileShowsTheNameFieldAndAZipDoesNot() {
        for (f in DriveFormat.entries) {
            val single = screen(f, zip = false)
            assertEquals(FormatJob.FILE, single.job)
            assertTrue(single.nameField)
            val zip = screen(f, zip = true)
            assertEquals(FormatJob.FILE, zip.job)
            assertFalse(zip.nameField)
        }
    }

    @Test
    fun theEraseButtonIsOffWhileAFileIsReadForEveryFormat() {
        for (f in DriveFormat.entries) {
            for (zip in listOf(null, true, false)) assertFalse(f.label, screen(f, zip = zip, reading = true).eraseOn)
        }
    }

    @Test
    fun anUnknownSizeTurnsTheButtonOffExceptForPlainExfat() {
        for (f in DriveFormat.entries) {
            assertFalse(screen(f, zip = false, drive = null).eraseOn)
            assertEquals(f == DriveFormat.EXFAT, screen(f, drive = null).eraseOn)
        }
    }

    @Test
    fun theWarningNamesTheFormatAndThe32GbRuleOnlyForFat32() {
        for (f in DriveFormat.entries) {
            for (zip in listOf(null, true, false)) {
                val w = screen(f, zip = zip).warning
                assertTrue(w, w.startsWith("Everything on it will be erased") && f.label in w)
                assertEquals(w, f == DriveFormat.FAT32, "32 GB" in w && "left unformatted" in w)
                assertEquals(w, listOf(f), DriveFormat.entries.filter { it.label in w })
            }
        }
        assertEquals(
            "Everything on it will be erased, leaving one empty exFAT drive named USB DRIVE that works on Windows, Mac, Linux and Android.",
            screen(DriveFormat.EXFAT).warning,
        )
        assertFalse("empty" in screen(DriveFormat.EXFAT, zip = false).warning)
    }

    @Test
    fun aRefusedDriveTurnsTheEraseButtonOff() {
        for (f in DriveFormat.entries) {
            for (zip in listOf(null, true, false)) assertFalse(f.label, formatScreen(f, zip, false, size, refused = true).eraseOn)
        }
    }
}
