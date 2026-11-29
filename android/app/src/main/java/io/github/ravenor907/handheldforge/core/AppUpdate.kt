package io.github.ravenor907.handheldforge.core

import java.io.File

/** A newer phone release: where its APK and the APK's checksum file are. */
data class AppRelease(val version: String, val apkName: String, val apkUrl: String, val sha256Url: String)

/** The message is shown to the person as it is. */
class UpdateException(message: String) : Exception(message)

/** The Update button: is there a newer release on GitHub, and download it, checked against its hash. */
object AppUpdate {
    const val RELEASES = "https://api.github.com/repos/Ravenor907/Handheld-Forge/releases?per_page=10"
    private const val TAG = "android-v"
    private val VERSION = Regex("""\d{1,9}(\.\d{1,9})*""")

    /** Versions as lists of whole numbers; missing places count as 0. */
    fun compareVersions(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    private class Candidate(val version: String, val assets: Map<String, String>)

    /**
     * The newest published phone release with an APK in GitHub's list, or null when there's none or
     * it has no checksum file.
     */
    fun pick(json: String): AppRelease? {
        val releases = Json.parse(json) as? List<*> ?: throw IllegalArgumentException("not a list of releases")
        val newest = releases.mapNotNull { candidate(it as? Map<*, *>) }
            .maxWithOrNull { a, b -> compareVersions(a.version, b.version) } ?: return null
        val apk = newest.assets.keys.first { it.endsWith(".apk") }
        val sha = newest.assets["$apk.sha256"] ?: return null
        return AppRelease(newest.version, apk, newest.assets.getValue(apk), sha)
    }

    private fun candidate(r: Map<*, *>?): Candidate? {
        if (r == null || r["draft"] == true || r["prerelease"] == true) return null
        val tag = r["tag_name"] as? String ?: return null
        if (!tag.startsWith(TAG)) return null
        val version = tag.removePrefix(TAG)
        if (!VERSION.matches(version)) return null
        val assets = (r["assets"] as? List<*>).orEmpty().mapNotNull {
            val a = it as? Map<*, *> ?: return@mapNotNull null
            val name = a["name"] as? String ?: return@mapNotNull null
            val url = a["browser_download_url"] as? String ?: return@mapNotNull null
            name to url
        }.toMap()
        return if (assets.keys.any { it.endsWith(".apk") }) Candidate(version, assets) else null
    }

    /** The release newer than [current], or null. Blocking. */
    fun check(dl: Downloader, url: String, current: String): AppRelease? {
        val found = try {
            pick(dl.fetchText(url, 4 shl 20))
        } catch (e: Exception) {
            throw UpdateException("Couldn't check for updates. Check your connection and try again.")
        }
        return found?.takeIf { compareVersions(it.version, current) > 0 }
    }

    /**
     * Downloads [release] into [into] and checks it against its checksum file. Blocking. Whatever
     * goes wrong, [into] is deleted: only a checked file is ever left.
     */
    fun download(dl: Downloader, release: AppRelease, into: File, progress: (Long, Long) -> Unit, cancel: () -> Boolean) {
        var good = false
        try {
            val expected = Verify.parseChecksum(dl.fetchText(release.sha256Url), release.apkName)
            dl.download(release.apkUrl, into, { _, done, total -> progress(done, total) }, cancel)
            if (Verify.hashAndVerify(into, null, null, cancel).first != expected) {
                throw UpdateException("The download was damaged, so it was deleted. Try again.")
            }
            good = true
        } catch (e: UpdateException) {
            throw e
        } catch (e: CancelledException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException("Couldn't download the update. Check your connection and try again.")
        } finally {
            if (!good) into.delete()
        }
    }
}
