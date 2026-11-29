package io.github.ravenor907.handheldforge

/** What Format drive can make. [label] is its name on screen, [hint] the line under it. */
internal enum class DriveFormat(val label: String, val hint: String) {
    EXFAT("exFAT", "Big files, most devices"),
    FAT32("FAT32", "BIOS updates, older devices"),
    NTFS("NTFS", "Windows PCs"),
    EXT4("ext4", "Linux PCs"),
}

/** What Format drive's erase button starts: today's exFAT format, or a job with no file or with one. */
internal enum class FormatJob { PLAIN_EXFAT, EMPTY, FILE }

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
 * file is still being read. [driveBytes] is null while the drive's size is unknown. [refused]: this
 * format can't be made on the drive.
 */
internal fun formatScreen(format: DriveFormat, zip: Boolean?, reading: Boolean, driveBytes: Long?, refused: Boolean = false): FormatScreen {
    val job = when {
        zip != null -> FormatJob.FILE
        format == DriveFormat.EXFAT -> FormatJob.PLAIN_EXFAT
        else -> FormatJob.EMPTY
    }
    val result = when (format) {
        DriveFormat.EXFAT -> "leaving one ${if (zip == null) "empty " else ""}exFAT drive named USB DRIVE that works on " +
            "Windows, Mac, Linux and Android."
        DriveFormat.FAT32 -> null
        DriveFormat.NTFS -> "leaving one NTFS drive named USB DRIVE, for Windows PCs."
        DriveFormat.EXT4 -> "leaving one ext4 drive named USB DRIVE, for Linux PCs. Windows and Mac can't read it."
    }
    return FormatScreen(
        job,
        if (result != null) {
            "Everything on it will be erased, $result"
        } else {
            "Everything on it will be erased. It gets one FAT32 partition of just under 32 GB at most (any space beyond " +
                "that is left unformatted)."
        },
        fileRow = true, nameField = zip == false,
        // Only plain exFAT can do without the size: the other jobs write only a drive of the size that was confirmed.
        eraseOn = !reading && !refused && (driveBytes != null || job == FormatJob.PLAIN_EXFAT),
    )
}
