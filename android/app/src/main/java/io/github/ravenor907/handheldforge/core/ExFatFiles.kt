package io.github.ravenor907.handheldforge.core

import java.io.InputStream
import java.security.MessageDigest

/** Format drive with exFAT and files: the format of [PlainDrive], then each file through [ExFatVolume]. */
object ExFatFiles {
    /** [source] is the index in the list given to [plan]. */
    class Kept(val source: Int, val name: String, val size: Long)

    private const val NO_FIT = "These files don't fit on the drive."
    private const val BAD_DRIVE = "The drive didn't keep what was written. It may be failing; try another drive."

    /** [ExFatVolume.cleanName] until it settles, so the name asked for is the name on the drive. */
    private fun clean(name: String): String {
        var out = ExFatVolume.cleanName(name)
        while (ExFatVolume.cleanName(out) != out) out = ExFatVolume.cleanName(out)
        return out
    }

    /**
     * What goes on the drive, a repeated name once. Refusals (IllegalArgumentException) come before
     * anything is written.
     */
    fun plan(driveBytes: Long, sector: Int, files: List<Pair<String, Long>>): List<Kept> {
        require(sector == 512) { "This drive uses $sector-byte sectors, which formatting doesn't support yet." }
        val total = driveBytes / sector
        require(total > PlainDrive.START + 8192) { "This drive is too small to format." }
        val sectors = (total - PlainDrive.START) / 2048 * 2048
        require(Mbr.fits(PlainDrive.START, sectors)) { "This drive is over 2 TB, which this app can't set up." }
        val layout = ExFat.layout(PlainDrive.START, sectors)
        val seen = HashSet<String>()
        val kept = ArrayList<Kept>()
        var clusters = 0L
        var entries = 3L // the label, bitmap and upcase entries
        files.forEachIndexed { i, (raw, size) ->
            val name = clean(raw)
            Ntfs.refuseDeviceName(name)
            // The same mapping the drive's table gets, so two names it takes for one are one here too.
            if (seen.add(String(CharArray(name.length) { ExFat.upcase(name[it]) }))) {
                require(size in 0..driveBytes) { NO_FIT }
                clusters += layout.clustersFor(size)
                entries += 2 + (name.length + 14) / 15
                kept.add(Kept(i, name, size))
            }
        }
        // The top folder has one cluster already.
        clusters += layout.clustersFor(entries * 32) - 1
        require(clusters <= layout.clusterCount - layout.usedClusters) { NO_FIT }
        return kept
    }

    /**
     * Formats the drive and puts [kept] on it. [sources] has one opener per file given to [plan].
     * Every file is read to its end once before the drive is touched, so a damaged zip can't cost
     * the drive its contents.
     */
    fun write(
        dev: BlockDevice,
        kept: List<Kept>,
        sources: List<() -> InputStream>,
        stage: StageFn,
        log: LogFn,
        cancel: () -> Boolean,
        verify: Boolean,
    ) {
        val buf = ByteArray(ImageWriter.CHUNK)
        log("Checking the files")
        for (k in kept) {
            sources[k.source]().use { input ->
                var read = 0L
                while (read <= k.size) {
                    if (cancel()) throw CancelledException()
                    val n = input.read(buf)
                    if (n < 0) break
                    read += n
                }
                if (read != k.size) throw WriteException("${k.name} changed size while it was being copied. Start again.")
            }
        }

        stage(Stage.WRITE, 0, 0)
        // Formatting takes seconds; the bar measures the files.
        PlainDrive.format(dev, stage = { _, _, _ -> }, log = log, cancel = cancel)
        val total = kept.sumOf { it.size }
        var done = 0L
        val volume = ExFatVolume.open(dev, PlainDrive.START)
        val digests = kept.map { k ->
            log("Copying ${k.name}")
            val digest = sources[k.source]().use { input ->
                volume.add(k.name, k.size, input, { d, _ -> stage(Stage.WRITE, done + d, total) }, cancel)
            }
            done += k.size
            digest
        }
        if (!verify) {
            log("Skipped reading the drive back (Labs setting)")
            return
        }

        log("Reading back")
        done = 0
        stage(Stage.CHECK, 0, total)
        // Opened again, so the names and places are what the drive says now.
        val back = ExFatVolume.open(dev, PlainDrive.START)
        kept.forEachIndexed { i, k ->
            val file = back.find(k.name)?.takeIf { it.size == k.size } ?: throw WriteException(BAD_DRIVE)
            back.verify(file, digests[i], { d, _ -> stage(Stage.CHECK, done + d, total) }, cancel)
            done += k.size
        }
    }
}
