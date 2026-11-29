package io.github.ravenor907.handheldforge.core

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry

/**
 * The BIOS update drive: one FAT32 partition under 32 GB, the rest of the drive left alone, with
 * the BIOS files already on it. A port of handheld_forge/fat32.py that writes the same bytes:
 * change docs/designs/briefs/fat32-spec.md, tests/fat32_golden.json and both apps together.
 *
 * [plan] is pure (no reading or writing), [write] puts a plan on a drive and reads it back.
 */
object Fat32 {
    private const val MIB = 1L shl 20
    private const val MAX_END = 30517 * MIB // under 32 GB, counted either way
    private const val MIN_PARTITION = 64 * MIB
    private const val MIN_CLUSTERS = 65525 // fewer than this and it would be read as FAT16
    private const val RESERVED = 32 // sectors
    private const val TAIL = 33 // sectors at the drive's end, where an old GPT keeps its copy
    private const val EOC = 0x0FFFFFFF
    private const val LABEL = "BIOS       "
    private const val TOO_SMALL = "This drive is too small"
    private const val NO_FIT = "These files don't fit on the drive."
    private const val BAD_DRIVE = "The drive didn't keep what was written. It may be failing; try another drive."
    private const val DAMAGED = "This zip file is damaged. Download it again."
    private const val FORBIDDEN = "\"*/:<>?\\|"
    private const val SHORT_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!#$%&'()-@^_`{}~"
    private val LFN_AT = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)

    /** [source] is the index in the list given to [plan]; [offset] is where the data starts on the drive (0 if empty). */
    data class Placed(val source: Int, val name: String, val size: Long, val offset: Long)

    class Region(val offset: Long, val data: ByteArray)

    class Plan(
        val driveBytes: Long,
        val sector: Int,
        val partitionOffset: Long,
        val partitionBytes: Long,
        val clusterBytes: Int,
        val clusterCount: Long,
        val fatSectors: Int,
        val rootOffset: Long,
        val rootBytes: Int,
        /** Everything but file data, in offset order, no overlaps. */
        val regions: List<Region>,
        val files: List<Placed>,
        /** Names left out because an earlier file has the same one. */
        val skipped: List<String>,
        val inputs: Int,
    )

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)
    private fun ByteArray.put(at: Int, vararg bytes: Int) = bytes.forEachIndexed { i, v -> this[at + i] = v.toByte() }

    // ---------------------------------------------------------------- names

    internal fun clean(name: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < name.length) {
            val c = name.codePointAt(i)
            // A paired surrogate arrives here as one code point; only a lone one is still in that range.
            if (c < 32 || c in 127..159 || c in 0xD800..0xDFFF || (c < 128 && c.toChar() in FORBIDDEN)) out.append('_') else out.appendCodePoint(c)
            i += Character.charCount(c)
        }
        // Windows drops trailing dots and spaces; "." and ".." are taken.
        return out.toString().trimEnd('.', ' ').ifEmpty { "_" }
    }

    /** For comparing without case, one character at a time. */
    private fun key(name: String) = String(CharArray(name.length) { name[it].uppercaseChar() })

    /** The 11-character entry name if [name] is already a valid upper-case 8.3 name. */
    private fun plain(name: String): String? {
        val base = name.substringBefore('.')
        val ext = name.substringAfter('.', "")
        if (base.length !in 1..8 || ext.length > 3 || ('.' in name && ext.isEmpty())) return null
        if ((base + ext).any { it !in SHORT_CHARS }) return null
        return base.padEnd(8) + ext.padEnd(3)
    }

    private fun alias(name: String, used: Set<String>): String {
        // ASCII only is upper-cased, so Python and Kotlin agree.
        fun strip(part: String) = part.filter { it in SHORT_CHARS || it in 'a'..'z' }.map { if (it in 'a'..'z') it - 32 else it }.joinToString("")
        val trimmed = name.trimStart('.', ' ')
        val dotted = '.' in trimmed
        val base = strip(if (dotted) trimmed.substringBeforeLast('.') else trimmed).ifEmpty { "_" }
        val ext = strip(if (dotted) trimmed.substringAfterLast('.') else "").take(3)
        var n = 1
        while (true) {
            val tail = "~${n++}"
            val short = (base.take(minOf(6, 8 - tail.length)) + tail).padEnd(8) + ext.padEnd(3)
            if (short !in used) return short
        }
    }

    private fun longEntries(name: String, short: String): ByteArray {
        var sum = 0
        for (c in short) sum = (((sum and 1) shl 7) + (sum shr 1) + c.code) and 0xFF
        var units = name
        if (units.length % 13 != 0) units = (units + "\u0000").padEnd((units.length / 13 + 1) * 13, '\uFFFF')
        val count = units.length / 13
        val out = ByteArray(count * 32)
        val b = le(out)
        for (i in count downTo 1) {
            val at = (count - i) * 32
            out.put(at, i or (if (i == count) 0x40 else 0))
            out.put(at + 11, 0x0F)
            out.put(at + 13, sum)
            LFN_AT.forEachIndexed { k, o -> b.putShort(at + o, units[(i - 1) * 13 + k].code.toShort()) }
        }
        return out
    }

    // ---------------------------------------------------------------- plan

    private class Geometry(val partition: Long, val cluster: Int, val fatSectors: Int, val clusters: Long)

    private fun geometry(driveBytes: Long, sector: Int): Geometry {
        require(sector == 512 || sector == 4096) { "This drive uses $sector-byte sectors, which this app can't set up." }
        val partition = minOf(driveBytes, MAX_END) / MIB * MIB - MIB
        require(partition >= MIN_PARTITION) { TOO_SMALL }
        val bySize = when {
            partition <= 260 * MIB -> 512
            partition <= 8192 * MIB -> 4096
            partition <= 16384 * MIB -> 8192
            else -> 16384
        }
        val cluster = maxOf(bySize, sector)
        val total = partition / sector
        fun clusters(f: Long) = (total - RESERVED - 2 * f) / (cluster / sector)
        var low = 1L // the smallest FAT that has an entry for every cluster
        var high = total / 4
        while (low < high) {
            val mid = (low + high) / 2
            if (mid * sector / 4 >= clusters(mid) + 2) high = mid else low = mid + 1
        }
        require(clusters(low) >= MIN_CLUSTERS) { TOO_SMALL }
        return Geometry(partition, cluster, low.toInt(), clusters(low))
    }

    /** Where every byte goes. [files] are (name, size); [now] is local time. Refusals are IllegalArgumentException. */
    fun plan(driveBytes: Long, sector: Int, files: List<Pair<String, Long>>, volumeId: Int, diskId: Int, now: LocalDateTime): Plan {
        val g = geometry(driveBytes, sector)

        class Kept(val source: Int, val name: String, val size: Long) {
            var long = ByteArray(0)
            var short = ""
        }
        val kept = ArrayList<Kept>()
        val skipped = ArrayList<String>()
        val seen = HashSet<String>()
        files.forEachIndexed { i, (raw, size) ->
            val name = clean(raw)
            if (key(name) in seen) {
                skipped.add(name)
            } else {
                require(name.length <= 255) { "The name ${name.take(40)}... is too long." }
                require(size < 1L shl 32) { "$name is 4 GB or more, which FAT32 can't hold." }
                seen.add(key(name))
                kept.add(Kept(i, name, size))
            }
        }
        require(kept.size < 65536) { NO_FIT } // also keeps the work below short

        // Names that read as 8.3 are taken first, so no made-up short name can land on one of them.
        val used = kept.mapNotNullTo(HashSet()) { plain(key(it.name)) }
        for (k in kept) {
            val short = plain(k.name)
            k.short = short ?: alias(k.name, used).also {
                used.add(it)
                k.long = longEntries(k.name, it)
            }
        }
        val entries = 1 + kept.sumOf { it.long.size / 32 + 1 }
        require(entries <= 65536) { NO_FIT }
        val rootClusters = (entries * 32 + g.cluster - 1) / g.cluster
        fun clustersFor(size: Long) = ((size + g.cluster - 1) / g.cluster).toInt()
        val taken = rootClusters + kept.sumOf { clustersFor(it.size).toLong() }
        require(taken <= g.clusters) { NO_FIT }

        val fat = ByteArray(g.fatSectors * sector)
        val table = le(fat)
        table.putInt(0, 0x0FFFFFF8).putInt(4, EOC) // the root directory's chain starts at entry 2
        fun chain(first: Int, n: Int) {
            for (c in first until first + n) table.putInt(c * 4, if (c == first + n - 1) EOC else c + 1)
        }
        chain(2, rootClusters)
        val dataStart = MIB + (RESERVED + 2L * g.fatSectors) * sector

        val date = ((now.year.coerceIn(1980, 2107) - 1980) shl 9) or (now.monthValue shl 5) or now.dayOfMonth
        val time = (now.hour shl 11) or (now.minute shl 5) or (now.second / 2)
        val root = ByteArray(rootClusters * g.cluster)
        val dir = le(root)
        ascii(LABEL).copyInto(root)
        root[11] = 0x08
        var at = 32
        var next = 2 + rootClusters
        val placed = kept.map { k ->
            val n = clustersFor(k.size)
            val first = if (n > 0) next else 0
            if (n > 0) {
                chain(first, n)
                next += n
            }
            k.long.copyInto(root, at)
            at += k.long.size
            ascii(k.short).copyInto(root, at)
            root[at + 11] = 0x20
            // created time and date, accessed date, first cluster high, written time and date, first cluster low
            intArrayOf(time, date, date, first ushr 16, time, date, first and 0xFFFF).forEachIndexed { i, v ->
                dir.putShort(at + 14 + 2 * i, v.toShort())
            }
            dir.putInt(at + 28, k.size.toInt())
            at += 32
            Placed(k.source, k.name, k.size, if (n > 0) dataStart + (first - 2L) * g.cluster else 0)
        }

        val start = (MIB / sector).toInt()
        val sectors = (g.partition / sector).toInt()
        val head = ByteArray(MIB.toInt()) // the first 1 MiB: old tables gone, the new one in sector 0
        le(head).putInt(440, diskId).putInt(454, start).putInt(458, sectors)
        head.put(446, 0, 0xFE, 0xFF, 0xFF, 0x0C, 0xFE, 0xFF, 0xFF)
        head.put(510, 0x55, 0xAA)

        val boot = ByteArray(sector)
        val b = le(boot)
        boot.put(0, 0xEB, 0x58, 0x90)
        ascii("MSDOS5.0").copyInto(boot, 3)
        b.putShort(11, sector.toShort())
        boot.put(13, g.cluster / sector)
        b.putShort(14, RESERVED.toShort())
        boot.put(16, 2)
        boot.put(21, 0xF8)
        b.putShort(24, 63).putShort(26, 255).putInt(28, start).putInt(32, sectors)
        b.putInt(36, g.fatSectors).putInt(44, 2).putShort(48, 1).putShort(50, 6)
        boot.put(64, 0x80, 0, 0x29)
        b.putInt(67, volumeId)
        ascii(LABEL + "FAT32   ").copyInto(boot, 71)
        boot.put(510, 0x55, 0xAA)
        val info = ByteArray(sector)
        ascii("RRaA").copyInto(info)
        ascii("rrAa").copyInto(info, 484)
        val free = g.clusters - taken
        le(info).putInt(488, free.toInt()).putInt(492, if (free > 0) (2 + taken).toInt() else -1)
        info.put(508, 0, 0, 0x55, 0xAA)
        val reserved = ByteArray(RESERVED * sector)
        for (s in intArrayOf(0, 6)) {
            boot.copyInto(reserved, s * sector)
            info.copyInto(reserved, (s + 1) * sector)
        }

        val regions = arrayListOf(
            Region(0, head),
            Region(MIB, reserved),
            Region(MIB + RESERVED.toLong() * sector, fat),
            Region(MIB + (RESERVED.toLong() + g.fatSectors) * sector, fat),
            Region(dataStart, root),
        )
        // The drive's last sectors, less whatever a file is about to cover anyway.
        val end = driveBytes / sector * sector
        val filesEnd = placed.maxOfOrNull { if (it.size > 0) (it.offset + it.size + sector - 1) / sector * sector else 0L } ?: 0L
        val tail = maxOf(end - TAIL.toLong() * sector, filesEnd)
        if (tail < end) regions.add(Region(tail, ByteArray((end - tail).toInt())))
        return Plan(driveBytes, sector, MIB, g.partition, g.cluster, g.clusters, g.fatSectors, dataStart, root.size, regions, placed, skipped, files.size)
    }

    // ---------------------------------------------------------------- the files to copy

    /** [files] is the (name, size) list for [plan]; [openers] has one per file, for [write]. */
    class Sources(val files: List<Pair<String, Long>>, val openers: List<() -> InputStream>)

    /** A zip (known by its content) gives every file inside it, folders flattened; anything else is copied as [name]. */
    fun sourcesFor(file: File, name: String? = null): Sources {
        val magic = ByteArray(4)
        val got = file.inputStream().use { it.read(magic) }
        if (got != 4 || !magic.contentEquals(byteArrayOf(0x50, 0x4B, 3, 4))) {
            return Sources(listOf((name ?: file.name) to file.length()), listOf { file.inputStream() })
        }
        val found = try {
            openZip(file).use { z -> z.members() }
        } catch (e: IOException) {
            throw IllegalArgumentException(DAMAGED, e)
        }
        require(found.isNotEmpty()) { "The zip has no files in it." }
        require(found.none { it.generalPurposeBit.usesEncryption() }) { "The zip is password protected. Unpack it and pick the BIOS file." }
        require(found.all { it.method == ZipEntry.STORED || it.method == ZipEntry.DEFLATED }) {
            "This kind of zip can't be opened here. Unpack it and pick the BIOS file."
        }
        return Sources(
            found.map { it.name.replace('\\', '/').substringAfterLast('/') to it.size },
            found.indices.map { i -> { openMember(file, i) } },
        )
    }

    private fun openZip(file: File): ZipFile {
        // Names without the UTF-8 mark are in the old DOS character set, as on the desktop.
        val charset = if (Charset.isSupported("IBM437")) Charset.forName("IBM437") else Charsets.UTF_8
        // The Info-ZIP Unicode Path field is ignored, as on the desktop, so both give a member the same name.
        return ZipFile.builder().setFile(file).setCharset(charset).setUseUnicodeExtraFields(false).get()
    }

    private fun ZipFile.members(): List<ZipArchiveEntry> = entries.toList().filter { !it.name.endsWith("/") && !it.name.endsWith("\\") }

    /** One zip member; the zip stays open until the stream is closed. Neither Java zip reader checks the CRC here, so this does. */
    private fun openMember(file: File, index: Int): InputStream {
        var zip: ZipFile? = null
        try {
            val z = openZip(file).also { zip = it }
            val entry = z.members()[index]
            val crc = CRC32()
            var count = 0L
            return object : FilterInputStream(z.getInputStream(entry)) {
                override fun read(): Int {
                    val one = ByteArray(1)
                    return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = try {
                        `in`.read(b, off, len)
                    } catch (e: IOException) {
                        throw WriteException(DAMAGED)
                    }
                    if (n >= 0) {
                        crc.update(b, off, n)
                        count += n
                        // Longer than the zip says: the desktop calls this damaged too.
                        if (count > entry.size) throw WriteException(DAMAGED)
                    } else if (count == entry.size && crc.value != entry.crc) {
                        throw WriteException(DAMAGED)
                    }
                    return n
                }

                override fun close() = z.use { super.close() }
            }
        } catch (e: Exception) { // the zip changed under us or its directory points nowhere
            zip?.close()
            throw WriteException(DAMAGED)
        }
    }

    // ---------------------------------------------------------------- write and read back

    private fun stop(cancel: () -> Boolean) {
        if (cancel()) throw CancelledException()
    }

    /** One file's data, a [buf] at a time, read to its very end: a file that is no longer the planned size stops with a plain error. */
    private fun pieces(f: Placed, open: () -> InputStream, buf: ByteArray, cancel: () -> Boolean, piece: (Long, Int) -> Unit) {
        fun changed() = WriteException("${f.name} changed size while it was being copied. Start again.")
        open().use { src ->
            var done = 0L
            while (done < f.size) {
                stop(cancel)
                val want = minOf(buf.size.toLong(), f.size - done).toInt()
                var got = 0
                while (got < want) {
                    val n = src.read(buf, got, want - got)
                    if (n < 0) throw changed()
                    got += n
                }
                piece(done, want)
                done += want
            }
            if (src.read() >= 0) throw changed()
        }
    }

    /**
     * Puts the plan on the drive: zeroed areas and tables, then each file, flush, read back.
     * [sources] has one opener per file given to [plan], in that order. Every file is read to its
     * end once before the drive is touched, so a damaged zip can't cost the drive its contents.
     */
    fun write(
        dev: BlockDevice,
        p: Plan,
        sources: List<() -> InputStream>,
        stage: StageFn,
        log: LogFn,
        cancel: () -> Boolean,
        /** Read the drive back and compare (off only by the Labs setting). */
        verify: Boolean = true,
    ) {
        val bs = dev.blockSize
        require(bs == p.sector && dev.blockCount == p.driveBytes / p.sector && sources.size == p.inputs) {
            "This plan was made for a different drive or list of files."
        }
        val total = p.regions.sumOf { it.data.size.toLong() } + p.files.sumOf { it.size }
        var done = 0L
        var phase = Stage.WRITE
        fun sent(n: Int) {
            done += n
            stage(phase, done, total)
        }
        val buf = ByteArray(ImageWriter.CHUNK)

        p.skipped.forEach { log("Left out $it: another file already has that name") }
        log("Checking the files")
        for (f in p.files) pieces(f, sources[f.source], buf, cancel) { _, _ -> }
        log("Making a ${String.format(Locale.ROOT, "%.1f", p.partitionBytes / 1e9)} GB FAT32 partition on ${dev.name}")
        stage(phase, 0, total)
        /** Calls [piece] with each command-sized stretch of the zeroed areas and tables. */
        fun regions(piece: (lba: Long, data: ByteArray, at: Int, n: Int) -> Unit) {
            for (r in p.regions) {
                for (at in r.data.indices step buf.size) {
                    stop(cancel)
                    val n = minOf(buf.size, r.data.size - at)
                    piece((r.offset + at) / bs, r.data, at, n)
                    sent(n)
                }
            }
        }
        regions { lba, data, at, n -> dev.write(lba, n / bs, data, at) }
        val digests = p.files.map { f ->
            log("Copying ${f.name}")
            val md = MessageDigest.getInstance("SHA-256")
            pieces(f, sources[f.source], buf, cancel) { at, n ->
                md.update(buf, 0, n)
                val padded = (n + bs - 1) / bs * bs
                buf.fill(0, n, padded)
                dev.write((f.offset + at) / bs, padded / bs, buf)
                sent(n)
            }
            md.digest()
        }
        dev.sync()
        if (!verify) {
            log("Skipped reading the drive back (Labs setting)")
            return
        }

        log("Reading back")
        phase = Stage.CHECK
        done = 0
        stage(phase, 0, total)
        // The buffer is spoiled before each read, so a read that delivers nothing can't pass.
        fun back(lba: Long, n: Int) {
            buf.fill(0xA5.toByte(), 0, (n + bs - 1) / bs * bs)
            dev.read(lba, (n + bs - 1) / bs, buf)
        }
        regions { lba, data, at, n ->
            back(lba, n)
            if (ByteBuffer.wrap(buf, 0, n) != ByteBuffer.wrap(data, at, n)) throw WriteException(BAD_DRIVE)
        }
        p.files.forEachIndexed { i, f ->
            val md = MessageDigest.getInstance("SHA-256")
            for (at in 0 until f.size step buf.size.toLong()) {
                stop(cancel)
                val n = minOf(buf.size.toLong(), f.size - at).toInt()
                back((f.offset + at) / bs, n)
                md.update(buf, 0, n)
                sent(n)
            }
            if (!md.digest().contentEquals(digests[i])) throw WriteException(BAD_DRIVE)
        }
    }

    // ---------------------------------------------------------------- reader (for tests)

    class Entry(val name: String, val data: ByteArray)

    /** The files in the top folder of a drive made here. */
    fun readVolume(dev: BlockDevice): List<Entry> {
        val bs = dev.blockSize
        fun read(lba: Long, n: Int) = ByteArray(n * bs).also { dev.read(lba, n, it) }
        val start = le(read(0, 1)).getInt(454).toLong()
        val boot = le(read(start, 1))
        val spc = boot.get(13).toInt() and 0xFF
        val reserved = boot.getShort(14).toInt()
        val fatSectors = boot.getInt(36)
        val fat = le(read(start + reserved, fatSectors))
        val dataStart = start + reserved + boot.get(16) * fatSectors

        fun chain(first: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var c = first
            while (c >= 2 && c < 0x0FFFFFF8) {
                out.write(read(dataStart + (c - 2L) * spc, spc))
                c = fat.getInt(c * 4) and EOC
                if (out.size() > fat.capacity() / 4L * spc * bs) throw IOException("FAT chain loops")
            }
            return out.toByteArray()
        }

        val folder = chain(boot.getInt(44))
        val dir = le(folder)
        val out = ArrayList<Entry>()
        var long = ""
        for (o in folder.indices step 32) {
            if (folder[o] == 0.toByte()) break
            val attr = folder[o + 11].toInt()
            if (attr == 0x0F) {
                long = String(CharArray(13) { dir.getShort(o + LFN_AT[it]).toInt().toChar() }) + long
                continue
            }
            if (attr and 0x08 == 0) {
                val ext = String(folder, o + 8, 3, Charsets.US_ASCII).trimEnd()
                val short = String(folder, o, 8, Charsets.US_ASCII).trimEnd() + if (ext.isEmpty()) "" else ".$ext"
                val first = ((dir.getShort(o + 20).toInt() and 0xFFFF) shl 16) or (dir.getShort(o + 26).toInt() and 0xFFFF)
                out.add(Entry(if (long.isEmpty()) short else long.substringBefore('\u0000'), chain(first).copyOf(dir.getInt(o + 28))))
            }
            long = ""
        }
        return out
    }
}
