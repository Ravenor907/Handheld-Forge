package io.github.ravenor907.handheldforge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Format drive's confirm screen: which job runs, what it says and what it shows. */
class FormatChoiceTest {
    private val size = 32_000_000_000L

    private fun screen(fat32: Boolean, zip: Boolean? = null, reading: Boolean = false, drive: Long? = size) =
        formatScreen(fat32, zip, reading, drive)

    @Test
    fun exfatHidesTheFileRowAndIgnoresAPickedFile() {
        for (zip in listOf(null, true, false)) {
            val s = screen(fat32 = false, zip = zip)
            assertEquals(FormatJob.EXFAT, s.job)
            assertFalse(s.fileRow)
            assertFalse(s.nameField)
            assertTrue(s.eraseOn)
        }
    }

    @Test
    fun fat32ShowsTheFileRow() {
        val s = screen(fat32 = true)
        assertEquals(FormatJob.FAT32_EMPTY, s.job)
        assertTrue(s.fileRow)
        assertFalse(s.nameField)
        assertTrue(s.eraseOn)
    }

    @Test
    fun aSingleFileShowsTheNameFieldAndAZipDoesNot() {
        val single = screen(fat32 = true, zip = false)
        assertEquals(FormatJob.FAT32_FILE, single.job)
        assertTrue(single.nameField)
        val zip = screen(fat32 = true, zip = true)
        assertEquals(FormatJob.FAT32_FILE, zip.job)
        assertFalse(zip.nameField)
    }

    @Test
    fun theEraseButtonIsOffWhileAFileIsReadOrTheSizeIsUnknown() {
        assertFalse(screen(fat32 = true, reading = true).eraseOn)
        assertFalse(screen(fat32 = true, drive = null).eraseOn)
        // Plain formatting doesn't wait for either.
        assertTrue(screen(fat32 = false, reading = true).eraseOn)
        assertTrue(screen(fat32 = false, drive = null).eraseOn)
    }

    @Test
    fun theWarningNamesFat32AndThe32GbRuleOnlyForFat32() {
        for (zip in listOf(null, true, false)) {
            val w = screen(fat32 = true, zip = zip).warning
            assertTrue(w, "FAT32" in w && "32 GB" in w && "left unformatted" in w)
        }
        val ex = screen(fat32 = false).warning
        assertEquals(
            "Everything on it will be erased, leaving one empty exFAT drive named USB DRIVE that works on Windows, Mac, Linux and Android.",
            ex,
        )
        assertFalse("FAT32" in ex || "32 GB" in ex)
    }
}
