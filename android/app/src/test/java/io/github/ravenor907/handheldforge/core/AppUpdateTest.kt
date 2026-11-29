package io.github.ravenor907.handheldforge.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread

class AppUpdateTest {
    @get:Rule val tmp = TemporaryFolder()

    private val apk = ByteArray(200_000) { (it % 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).toHex()
    private val files = HashMap<String, ByteArray>()
    private val server = MiniHttp(files, mutableListOf())

    @After fun close() = server.close()

    private val base get() = "http://127.0.0.1:${server.port}"
    private fun dl() = Downloader(tmp.root, { "" })

    private fun release(tag: String, vararg names: String, draft: Boolean = false, pre: Boolean = false): String {
        val assets = names.joinToString(",") { """{"name":"$it","browser_download_url":"$base/$it"}""" }
        return """{"tag_name":"$tag","draft":$draft,"prerelease":$pre,"assets":[$assets]}"""
    }

    private fun full(v: String) = release("android-v$v", "HandheldForge-$v.apk", "HandheldForge-$v.apk.sha256")

    private fun serve(vararg releases: String) {
        files["/releases"] = releases.joinToString(",", "[", "]").toByteArray()
    }

    private fun check(current: String) = AppUpdate.check(dl(), "$base/releases", current)

    @Test fun picksTheNewestUsablePhoneRelease() {
        serve(
            release("android-v9.0", "a-9.apk", "a-9.apk.sha256", draft = true),
            release("android-v8.0", "a-8.apk", "a-8.apk.sha256", pre = true),
            release("v7.0", "desktop.apk", "desktop.apk.sha256"),
            release("android-v6.0", "notes.txt"),
            full("1.1"),
            full("0.10.0"),
        )
        val r = check("1.0")!!
        assertEquals("1.1", r.version)
        assertEquals("$base/HandheldForge-1.1.apk", r.apkUrl)
        assertEquals("$base/HandheldForge-1.1.apk.sha256", r.sha256Url)
    }

    @Test fun nothingNewerIsNoUpdate() {
        serve(full("0.10.0"))
        assertNull(check("1.0"))
        assertNull(check("0.10.0"))
        assertEquals("0.10.0", check("0.9")!!.version)
        serve()
        assertNull(check("1.0"))
    }

    @Test fun versionsCompareAsWholeNumbers() {
        assertTrue(AppUpdate.compareVersions("0.10.0", "1.0") < 0)
        assertEquals(0, AppUpdate.compareVersions("1.0", "1.0"))
        assertTrue(AppUpdate.compareVersions("1.0", "1.01") < 0)
        assertTrue(AppUpdate.compareVersions("1.9", "1.10") < 0)
        assertTrue(AppUpdate.compareVersions("1.10", "1.9") > 0)
        assertEquals(0, AppUpdate.compareVersions("1.0", "1.0.0"))
    }

    @Test fun aReleaseWithoutAHashFileIsNoUpdate() {
        serve(release("android-v2.0", "HandheldForge-2.0.apk"))
        assertNull(check("1.0"))
    }

    @Test fun aGoodDownloadIsKept() {
        serve(full("1.1"))
        files["/HandheldForge-1.1.apk"] = apk
        files["/HandheldForge-1.1.apk.sha256"] = "$sha  HandheldForge-1.1.apk\n".toByteArray()
        val into = tmp.newFile("u.apk")
        var seen = 0L
        AppUpdate.download(dl(), check("1.0")!!, into, { done, _ -> seen = done }, { false })
        assertTrue(into.readBytes().contentEquals(apk))
        assertEquals(apk.size.toLong(), seen)
    }

    private fun refused(into: File, cancel: () -> Boolean = { false }): Exception {
        try {
            AppUpdate.download(dl(), check("1.0")!!, into, { _, _ -> }, cancel)
        } catch (e: Exception) {
            assertTrue("the file must be gone", !into.exists())
            return e
        }
        fail("accepted")
        throw AssertionError()
    }

    @Test fun aHashMismatchIsRefusedAndDeleted() {
        serve(full("1.1"))
        files["/HandheldForge-1.1.apk"] = apk
        files["/HandheldForge-1.1.apk.sha256"] = "${"0".repeat(64)}  HandheldForge-1.1.apk\n".toByteArray()
        assertTrue(refused(tmp.newFile("u.apk")) is UpdateException)
    }

    @Test fun aMissingHashFileIsRefused() {
        serve(full("1.1"))
        files["/HandheldForge-1.1.apk"] = apk
        assertTrue(refused(tmp.newFile("u.apk")) is UpdateException)
    }

    @Test fun aCancelledDownloadLeavesNothing() {
        serve(full("1.1"))
        files["/HandheldForge-1.1.apk"] = apk
        files["/HandheldForge-1.1.apk.sha256"] = "$sha  HandheldForge-1.1.apk\n".toByteArray()
        assertTrue(refused(tmp.newFile("u.apk")) { true } is CancelledException)
    }

    private fun plainFailure(url: String) {
        try {
            AppUpdate.check(dl(), url, "1.0")
            fail("no error")
        } catch (e: UpdateException) {
            assertEquals("Couldn't check for updates. Check your connection and try again.", e.message)
        }
    }

    @Test fun aNetworkErrorGivesAPlainMessage() {
        plainFailure("$base/missing")
        files["/junk"] = "<html>rate limited".toByteArray()
        plainFailure("$base/junk")
        files["/object"] = """{"message":"API rate limit exceeded"}""".toByteArray()
        plainFailure("$base/object")
        val gone = base
        server.close()
        plainFailure("$gone/releases")
    }

    @Test fun aDeeplyNestedAnswerGivesAPlainMessage() {
        files["/deep"] = "[".repeat(100_000).toByteArray()
        plainFailure("$base/deep")
    }

    @Test fun asksForGitHubsLargestPage() = assertTrue(AppUpdate.RELEASES.endsWith("?per_page=100"))

    @Test fun aNewerReleaseWithoutAHashFileDoesNotHideAnOlderOne() {
        serve(release("android-v2.0", "HandheldForge-2.0.apk", "other.apk.sha256"), full("1.1"))
        assertEquals("1.1", check("1.0")!!.version)
        assertNull(check("1.1"))
    }

    private fun tooBig(release: AppRelease, limit: Long): Long {
        val into = tmp.newFile("u.apk")
        var seen = 0L
        try {
            AppUpdate.download(dl(), release, into, { done, _ -> seen = done }, { false }, limit)
            fail("accepted")
        } catch (e: UpdateException) {
            assertEquals("The update is too big to be right, so it was stopped.", e.message)
        }
        assertTrue("the file must be gone", !into.exists())
        return seen
    }

    @Test fun aStatedSizeOverTheLimitIsRefused() {
        serve(full("1.1"))
        files["/HandheldForge-1.1.apk"] = apk
        files["/HandheldForge-1.1.apk.sha256"] = "$sha  HandheldForge-1.1.apk\n".toByteArray()
        tooBig(check("1.0")!!, apk.size - 1L)
    }

    @Test fun aDownloadThatPassesTheLimitIsStopped() {
        files["/sum"] = "$sha  big.apk\n".toByteArray()
        // MiniHttp always states the size, so this server sends 64 MB without saying how much.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { socket ->
            thread(isDaemon = true) {
                runCatching {
                    socket.accept().use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
                        repeat(64) { out.write(ByteArray(1 shl 20)) }
                    }
                }
            }
            val big = AppRelease("1.1", "big.apk", "http://127.0.0.1:${socket.localPort}/big.apk", "$base/sum")
            val seen = tooBig(big, 1L shl 20)
            assertTrue("went on to $seen", seen <= 1L shl 20)
        }
    }

    @Test fun theStartUpCleanUpLeavesTheUpdateFolderAlone() {
        val cache = tmp.newFolder("cache")
        File(cache, "update").mkdirs()
        File(cache, "ventoy").mkdirs()
        File(cache, "list.json").createNewFile()
        assertEquals(listOf("list.json", "ventoy"), AppUpdate.cacheLeftovers(cache).map { it.name }.sorted())
    }
}
