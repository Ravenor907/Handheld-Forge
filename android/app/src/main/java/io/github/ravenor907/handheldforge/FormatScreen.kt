package io.github.ravenor907.handheldforge

/** What Format drive's erase button starts. */
internal enum class FormatJob { EXFAT, FAT32_EMPTY, FAT32_FILE }

/** What Format drive's confirm screen says and shows. */
internal class FormatScreen(
    val job: FormatJob,
    val warning: String,
    val fileRow: Boolean,
    val nameField: Boolean,
    val eraseOn: Boolean,
)

/**
 * [zip] is null when no file is picked, else whether the picked file is a zip. [reading]: a picked
 * file is still being read. [driveBytes] is null while the drive's size is unknown. With exFAT a
 * picked file plays no part.
 */
internal fun formatScreen(fat32: Boolean, zip: Boolean?, reading: Boolean, driveBytes: Long?): FormatScreen =
    if (!fat32) {
        FormatScreen(
            FormatJob.EXFAT,
            "Everything on it will be erased, leaving one empty exFAT drive named USB DRIVE that works on Windows, Mac, Linux and Android.",
            fileRow = false, nameField = false, eraseOn = true,
        )
    } else {
        FormatScreen(
            if (zip == null) FormatJob.FAT32_EMPTY else FormatJob.FAT32_FILE,
            "Everything on it will be erased. It gets one FAT32 partition of just under 32 GB at most (any space beyond " +
                "that is left unformatted).",
            fileRow = true, nameField = zip == false,
            // The job only writes a drive of the size that was confirmed, so the size must be known.
            eraseOn = !reading && driveBytes != null,
        )
    }
