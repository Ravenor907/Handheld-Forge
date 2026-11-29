package io.github.ravenor907.handheldforge.core

import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

const val MATCH_MS = 2_000L

/**
 * Runs [match] with [pattern] on [text] for at most [limitMs]; a fetched list brings its own patterns.
 * A time-out, running out of stack, a bad pattern or no new thread is a failure, which callers take
 * as no match.
 * The match has its own thread because Android's matcher copies the text before it starts, so the
 * caller can only stop waiting there. Where the matcher reads through [Timed], the thread ends too.
 */
fun <T> timedMatch(pattern: String, text: String, limitMs: Long = MATCH_MS, match: (Regex, CharSequence) -> T): Result<T> {
    val task = FutureTask { match(Regex(pattern), Timed(text, System.nanoTime() + limitMs * 1_000_000)) }
    return runCatching {
        Thread(task).apply { isDaemon = true }.start()
        task.get(limitMs, TimeUnit.MILLISECONDS)
    }.onFailure { if (it is InterruptedException) Thread.currentThread().interrupt() }
}

/** A text that stops being readable at [deadline]. */
private class Timed(private val text: String, private val deadline: Long) : CharSequence {
    private var reads = 0
    override val length: Int get() = text.length

    override fun get(index: Int): Char {
        if (++reads % 1024 == 0 && System.nanoTime() - deadline > 0) throw IllegalStateException("timed out")
        return text[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.substring(startIndex, endIndex)
    override fun toString(): String = text
}

/** The shared catalog (handheld_forge/distros.json), the same file the desktop app reads. */
data class ImageSource(
    val label: String,
    val isoUrl: String,
    /** Null when the publisher offers no checksum (SteamOS); bzip2 CRCs and read-back still apply. */
    val checksumUrl: String?,
    val signatureUrl: String?,
    val requireSignature: Boolean,
    /** Publishers with no "latest" link (CachyOS names each build by date): a page to read and a
     * pattern whose first group is the build, newest sorting last. It must match isoUrl too, so the
     * newest build found on the page can replace the known one in the URLs. */
    val latestPage: String? = null,
    val latestPattern: String? = null,
) {
    val filename: String get() = isoUrl.trimEnd('/').substringAfterLast('/')

    private var found: String? = null

    /** Set by [Catalog.parse]. An image made any other way works it out on first use, under the time
     * limit; a failure isn't remembered. */
    val build: String? get() = found ?: match(MATCH_MS)

    /** The build named in [isoUrl], remembered. Null [limitMs]: in-process, with no limit. */
    internal fun match(limitMs: Long?): String? {
        val pattern = latestPattern ?: return null
        val first = { re: Regex, url: CharSequence -> re.find(url)?.groupValues?.get(1) }
        found = if (limitMs == null) first(Regex(pattern), isoUrl) else timedMatch(pattern, isoUrl, limitMs, first).getOrNull()
        return found
    }

    /** The same source pointed at another build. */
    fun at(newBuild: String): ImageSource =
        copy(isoUrl = isoUrl.replace(build!!, newBuild), checksumUrl = checksumUrl?.replace(build!!, newBuild))
}

data class Distro(
    val id: String,
    val name: String,
    val edition: String,
    val enabled: Boolean,
    val minDriveGb: Int,
    /** Path of the public key inside the catalog, e.g. "keys/bazzite-cosign.pub". */
    val publicKey: String?,
    val images: List<ImageSource>,
    /**
     * "iso" (written as-is), "raw-bz2" or "raw-gz" (a compressed disk image, decompressed
     * while writing).
     */
    val format: String = "iso",
    /** What to do after booting the drive, shown on the "Ready to boot" screen. */
    val installSteps: List<String> = emptyList(),
    /** Shown before erasing, e.g. a known problem on some handhelds. */
    val warning: String? = null,
    /** Only listed once experimental options are unlocked (tap the version number). */
    val hidden: Boolean = false,
) {
    val minDriveBytes: Long get() = (minDriveGb * 1_000_000_000L * 0.93).toLong()
}

class CatalogException(msg: String) : Exception(msg)

object Catalog {
    val FORMATS = setOf("iso", "raw-bz2", "raw-gz")

    @Suppress("UNCHECKED_CAST")
    private fun root(text: String): Map<String, Any?> {
        val root = Json.parse(text) as? Map<String, Any?> ?: throw CatalogException("catalog is not an object")
        if ((root["schema"] as? Long) != 1L) throw CatalogException("unsupported catalog schema")
        return root
    }

    /** How to open the boot menu on common handhelds; the same for every system. */
    @Suppress("UNCHECKED_CAST")
    fun bootMenu(text: String): List<String> = root(text)["boot_menu"] as? List<String> ?: emptyList()

    /**
     * [matchMs] is for a fetched list: the time all its patterns share. Null, for the built-in
     * lists, matches them in-process with no limit, so a busy phone can't lose a system.
     */
    @Suppress("UNCHECKED_CAST")
    fun parse(text: String, matchMs: Long? = null): List<Distro> {
        val deadline = matchMs?.let { System.nanoTime() + it * 1_000_000 }
        // Rounded up, so a match that times out always leaves the deadline behind.
        fun left(): Long? = deadline?.let {
            val ns = it - System.nanoTime()
            if (ns <= 0) throw CatalogException("out of time")
            (ns + 999_999) / 1_000_000
        }
        val root = root(text)
        val seen = HashSet<String>()
        return (root["distros"] as List<Map<String, Any?>>).map { raw ->
            val id = raw["id"] as String
            if (!seen.add(id)) throw CatalogException("duplicate distro id $id")
            val images = (raw["images"] as? List<Map<String, Any?>> ?: emptyList()).map { img ->
                ImageSource(
                    label = img["label"] as String,
                    isoUrl = img["iso_url"] as String,
                    checksumUrl = img["checksum_url"] as String?,
                    signatureUrl = img["signature_url"] as String?,
                    requireSignature = img["require_signature"] == true,
                    latestPage = img["latest_page"] as String?,
                    latestPattern = img["latest_pattern"] as String?,
                )
            }
            for (img in images) {
                if ((img.latestPage == null) != (img.latestPattern == null)) throw CatalogException("$id: latest_page and latest_pattern go together")
                if (img.latestPattern != null && img.match(left()) == null) throw CatalogException("$id: latest_pattern doesn't match its own iso_url")
                for (url in listOfNotNull(img.isoUrl, img.checksumUrl, img.signatureUrl, img.latestPage)) {
                    if (!url.startsWith("https://")) throw CatalogException("$id: only https URLs allowed ($url)")
                }
                if (img.requireSignature && img.signatureUrl == null) {
                    throw CatalogException("$id: signature required but no signature_url")
                }
            }
            val enabled = raw["enabled"] == true
            val format = raw["format"] as? String ?: "iso"
            if (format !in FORMATS) throw CatalogException("$id: unknown format $format")
            if (enabled && images.isEmpty()) throw CatalogException("$id: enabled but has no images")
            Distro(
                id = id,
                name = raw["name"] as String,
                edition = raw["edition"] as? String ?: "",
                enabled = enabled,
                minDriveGb = ((raw["min_drive_gb"] as? Long) ?: 16L).toInt(),
                publicKey = raw["public_key"] as String?,
                images = images,
                format = format,
                installSteps = raw["install_steps"] as? List<String> ?: emptyList(),
                warning = raw["warning"] as String?,
                hidden = raw["hidden"] == true,
            )
        }
    }
}
