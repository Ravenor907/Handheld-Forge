package io.github.ravenor907.handheldforge.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * The list of systems, fetched from the repo on GitHub so a changed address or a new system needs no
 * app update. A fetched list is checked entry by entry against the built-in one before it is used;
 * the rules are in docs/designs/briefs/catalog-refresh-spec.md and the desktop app follows them too.
 */
class CatalogRefresh(
    /** Where the saved copies live. */
    private val dir: File,
    private val appVersion: Long,
    private val builtInMain: String,
    private val builtInLabs: String?,
    /** The key files shipped inside the app, as "keys/<name>.pub". */
    private val keys: Set<String>,
    private val userAgent: String,
    private val baseUrl: String = BASE_URL,
    private val now: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Int = 10_000,
    private val log: LogFn = {},
) {
    data class Lists(val main: List<Distro>, val labs: List<Distro>, val bootMenu: List<String>)

    private val shippedMain = Catalog.parse(builtInMain)
    private val shippedLabs = builtInLabs?.let { runCatching { Catalog.parse(it) }.getOrNull() }.orEmpty()

    /** What every fetched entry is held against, and which ids belong to which file. */
    private val known = (shippedLabs + shippedMain).associateBy { it.id }

    /** The saved copies where they are still good, else the built-in lists. Never touches the network. */
    fun load(): Lists {
        // A saved copy that is refused goes, so it can't cost its time budget at every start.
        fun usable(name: String, builtIn: List<Distro>) = saved(name)?.let { copy ->
            check(copy.text, builtIn).also { if (it == null) File(dir, name).delete() }
        }
        val main = usable(MAIN, shippedMain)
        val labs = usable(LABS, shippedLabs)
        return Lists(
            main?.first ?: shippedMain,
            labs?.first ?: shippedLabs,
            main?.second ?: Catalog.bootMenu(builtInMain),
        )
    }

    /** Fetches only when the last successful fetch is more than a day old. Blocking. */
    fun refreshIfDue(): Boolean {
        val last = saved(MAIN)?.fetchedAt
        // A time in the future means the clock was set back: don't wait for it to catch up.
        return (last == null || now() - last !in 0..DAY_MS) && fetch()
    }

    /** Fetches, checks and saves. True when the main list was good and is saved. Blocking. */
    fun fetch(): Boolean = fetchOne(MAIN, shippedMain).also { if (it) fetchOne(LABS, shippedLabs) }

    private fun fetchOne(name: String, builtIn: List<Distro>): Boolean = try {
        val text = download("$baseUrl/$name")
        if (check(text, builtIn) == null) throw IOException("not a usable list")
        save(name, text)
        true
    } catch (e: Exception) {
        log("Couldn't refresh $name: ${e.message}")
        false
    }

    /**
     * At most [timeoutMs] for the whole of it. The request has its own thread: a server that drips
     * bytes keeps every single read short, and closing a connection can itself wait for the server.
     */
    private fun download(url: String): String {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        val task = FutureTask { read(c, deadline) }
        thread(isDaemon = true) { task.run() }
        return try {
            task.get(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            thread(isDaemon = true) { c.disconnect() }
            throw IOException("timed out")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("interrupted")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    private fun read(c: HttpURLConnection, deadline: Long): String {
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false // nothing but the two files above is fetched
            c.setRequestProperty("User-Agent", userAgent)
            if (c.responseCode != 200) throw HttpStatus(c.responseCode)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            c.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > CAP) throw IOException("larger than $CAP bytes")
                    if (System.nanoTime() > deadline) throw IOException("timed out")
                }
            }
            return out.toString("UTF-8")
        } finally {
            c.disconnect()
        }
    }

    /** The first line is "<app version> <time fetched>", then the list as fetched. */
    private class Saved(val fetchedAt: Long, val text: String)

    private fun saved(name: String): Saved? = runCatching {
        val all = File(dir, name).readText()
        val (version, time) = all.substringBefore('\n').split(' ')
        if (version.toLong() != appVersion) null else Saved(time.toLong(), all.substringAfter('\n'))
    }.getOrNull()

    private fun save(name: String, text: String) {
        dir.mkdirs()
        val tmp = File.createTempFile(name, ".tmp", dir)
        try {
            tmp.writeText("$appVersion ${now()}\n$text")
            if (!tmp.renameTo(File(dir, name))) throw IOException("couldn't save")
        } finally {
            tmp.delete()
        }
    }

    /**
     * The usable entries and the boot menu lines (null if the file has none), or null for a file to
     * throw away. A dropped entry with a built-in id is replaced by the built-in one. All the file's
     * patterns share [MATCH_MS]; a file that uses it up is thrown away.
     */
    private fun check(text: String, builtIn: List<Distro>): Pair<List<Distro>, List<String>?>? = runCatching {
        val root = Json.parse(text) as Map<*, *>
        require(root["schema"] == 1L)
        val seen = HashSet<String>()
        val deadline = System.nanoTime() + MATCH_MS * 1_000_000
        var usable = false
        val list = (root["distros"] as List<*>).mapNotNull { raw ->
            val id = (raw as? Map<*, *>)?.get("id") as? String
            if (id == null || !seen.add(id)) return@mapNotNull null
            // An id stays in its own file, so a Labs system can't show as a regular one.
            if (id in known && builtIn.none { it.id == id }) return@mapNotNull null
            // Whole milliseconds: a match that ran out of time can come back a little before the deadline.
            fun left() = (deadline - System.nanoTime()) / 1_000_000
            require(left() > 0) { "out of time" }
            val entry = runCatching { entry(raw, left()) }.getOrNull()
            require(left() > 0) { "out of time" }
            if (entry?.enabled == true) usable = true
            entry ?: builtIn.firstOrNull { it.id == id }
        }
        if (!usable) null else list to (root["boot_menu"] as? List<*>)?.let { strings(it) }
    }.getOrNull()

    private fun strings(list: List<*>): List<String>? = list.filterIsInstance<String>().takeIf { it.size == list.size }

    /** The ids of the built-in systems written byte for byte; [Distro] has no use for it on a phone. */
    private val writtenRaw: Set<Any?> by lazy {
        listOfNotNull(builtInLabs, builtInMain).flatMap { text ->
            runCatching { (Json.parse(text) as Map<*, *>)["distros"] as List<*> }.getOrDefault(emptyList<Any>())
        }.filterIsInstance<Map<*, *>>().filter { it["write"] == "raw" }.map { it["id"] }.toSet()
    }

    /** One fetched entry, or null (or an exception) when it must be dropped. */
    private fun entry(raw: Map<*, *>, matchMs: Long): Distro? {
        // First, what could hang the loader or wrap round in it.
        val tooLong = (raw["images"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().any { img ->
            (img["latest_pattern"] as? String).orEmpty().length > MAX_PATTERN ||
                ADDRESSES.any { (img[it] as? String).orEmpty().length > MAX_ADDRESS }
        }
        if (tooLong) return null
        val size = raw["min_drive_gb"]
        if ("min_drive_gb" in raw && (size !is Long || size !in 1L..MAX_DRIVE_GB)) return null
        // The built-in loader's own checks, on a list holding just this entry.
        val d = Catalog.parse("""{"schema":1,"distros":[${encode(raw)}]}""", matchMs).single()
        val steps = raw["install_steps"] as? List<*>
        if (steps != null && strings(steps) == null) return null
        val key = d.publicKey
        if (key != null && (!KEY.matches(key) || key !in keys)) return null
        if (d.images.any { !FILE_NAME.matches(it.isoUrl.substringAfterLast('/')) }) return null
        val old = known[d.id] ?: return d
        if (d.format != old.format) return null
        // A compressed disk image is always written byte for byte, whatever "write" says.
        if (d.format == "iso" && (raw["write"] == "raw") != (d.id in writtenRaw)) return null
        if (!old.warning.isNullOrEmpty() && d.warning.isNullOrEmpty()) return null
        if (d.minDriveGb < old.minDriveGb) return null
        if (old.images.firstOrNull()?.requireSignature == true) {
            if (d.publicKey != old.publicKey) return null
            if (d.images.withIndex().any { (i, img) -> !img.requireSignature && old.images.getOrNull(i)?.requireSignature != false }) return null
        }
        if (d.images.zip(old.images).any { (new, was) -> new.checksumUrl == null && was.checksumUrl != null }) return null
        val hosts = old.addresses().map(::host).toSet()
        if (d.addresses().any { host(it) !in hosts }) return null
        return d
    }

    /** Every address an entry can send the app to. */
    private fun Distro.addresses(): List<String> =
        images.flatMap { listOfNotNull(it.isoUrl, it.checksumUrl, it.signatureUrl, it.latestPage) }

    private fun host(url: String): String = URI(url).host!!.lowercase()

    /** Writes back what [Json] read. */
    private fun encode(v: Any?): String = when (v) {
        is String -> buildString {
            append('"')
            for (c in v) {
                if (c == '"' || c == '\\') append('\\').append(c)
                else if (c < ' ') append("\\u%04x".format(c.code))
                else append(c)
            }
            append('"')
        }
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { encode(it.key) + ":" + encode(it.value) }
        is List<*> -> v.joinToString(",", "[", "]") { encode(it) }
        else -> v.toString()
    }

    companion object {
        const val BASE_URL = "https://raw.githubusercontent.com/Ravenor907/Handheld-Forge/main/handheld_forge"
        private const val MAIN = "distros.json"
        private const val LABS = "labs.json"
        private const val CAP = 256 * 1024
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val MAX_PATTERN = 200
        private const val MAX_ADDRESS = 2000
        private const val MAX_DRIVE_GB = 4096L
        private val ADDRESSES = listOf("iso_url", "checksum_url", "signature_url", "latest_page")
        private val FILE_NAME = Regex("[A-Za-z0-9_+-][A-Za-z0-9._+-]{0,199}")
        private val KEY = Regex("keys/[A-Za-z0-9_-]+\\.pub")
    }
}
