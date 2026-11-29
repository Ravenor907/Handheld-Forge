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
import java.security.MessageDigest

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
}
