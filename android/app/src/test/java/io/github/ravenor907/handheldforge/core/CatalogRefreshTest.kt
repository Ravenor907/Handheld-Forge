package io.github.ravenor907.handheldforge.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

class CatalogRefreshTest {
    private val builtIn = repoFile("handheld_forge/distros.json").readText()
    private val builtInLabs = repoFile("handheld_forge/labs.json").readText()
    private val shipped = Catalog.parse(builtIn)
    private val dir = Files.createTempDirectory("catalog").toFile()
    private val files = HashMap<String, ByteArray>()
    private val hits = ArrayList<String>()
    private val server = MiniHttp(files, hits)
    private val logs = ArrayList<String>()
    private var clock = 1_000_000_000L
    private val day = 24 * 60 * 60 * 1000L

    @After
    fun tearDown() {
        server.close()
        dir.deleteRecursively()
    }

    private fun refresh(version: Long = 1000, port: Int = server.port, timeoutMs: Int = 10_000) = CatalogRefresh(
        dir, version, builtIn, builtInLabs, setOf("keys/bazzite-cosign.pub", "keys/other.pub"),
        userAgent = "test", baseUrl = "http://127.0.0.1:$port", now = { clock }, timeoutMs = timeoutMs, log = { logs.add(it) },
    )

    private fun serve(main: String, labs: String = builtInLabs) {
        files["/distros.json"] = main.toByteArray()
        files["/labs.json"] = labs.toByteArray()
    }

    private fun String.edit(old: String, new: String): String {
        assertTrue("$old not in the list", old in this)
        return replaceFirst(old, new)
    }

    private fun entry(id: String, url: String, extra: String = "") =
        """{"id":"$id","name":"$id","enabled":true,$extra"images":[{"label":"a","iso_url":"$url","checksum_url":null}]}"""

    private fun adding(entry: String, to: String = builtIn) = to.edit("\"distros\": [", "\"distros\": [$entry,")

    /** A changed name on every shipped entry, so a fallback to the built-in one shows. */
    private val renamed = builtIn
        .edit("\"Bazzite\",", "\"Bazzite new\",")
        .edit("\"SteamOS\",", "\"SteamOS new\",")
        .edit("\"CachyOS\",", "\"CachyOS new\",")

    /** Fetches [main], and expects only [id] to be the built-in entry again. */
    private fun assertFallsBack(id: String, main: String) {
        serve(main)
        assertTrue(refresh().fetch())
        val got = refresh().load().main
        for (d in shipped) {
            val now = got.single { it.id == d.id }
            if (d.id == id) assertEquals(d, now) else assertEquals(d.name + " new", now.name)
        }
    }

    private fun assertNothingSaved(r: CatalogRefresh = refresh()) {
        assertFalse(r.fetch())
        assertEquals(shipped, r.load().main)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
        assertEquals(1, logs.size)
        logs.clear()
    }

    @Test
    fun goodListReplacesTheBuiltInOne() {
        assertEquals(shipped, refresh().load().main)
        val moved = "https://download.bazzite.gg/new/bazzite.iso"
        var main = builtIn.edit("https://download.bazzite.gg/bazzite-deck-stable-live-amd64.iso\"", "$moved\"")
        main = adding(entry("newos", "https://anywhere.example/newos.iso"), main)
        main = main.edit("\"boot_menu\": [", "\"boot_menu\": [\"New line\",")
        serve(main, adding(entry("newlab", "https://lab.example/lab.iso"), builtInLabs))
        assertTrue(refresh().fetch())
        val got = refresh().load()
        assertEquals(moved, got.main.single { it.id == "bazzite-deck" }.images[0].isoUrl)
        assertEquals("https://anywhere.example/newos.iso", got.main.single { it.id == "newos" }.images[0].isoUrl)
        assertEquals(listOf("newlab", "batocera", "systemrescue"), got.labs.map { it.id })
        assertEquals("New line", got.bootMenu.first())
        assertEquals(listOf("/distros.json", "/labs.json"), hits)
        assertTrue(logs.isEmpty())
    }

    @Test
    fun badFilesAndFailedFetchesSaveNothing() {
        assertNothingSaved() // HTTP 404
        for (bad in listOf(
            "<html>", "[".repeat(100_000), builtIn.edit("\"schema\": 1", "\"schema\": 2"),
            builtIn.replace("\"enabled\": true", "\"enabled\": false"), builtIn + " ".repeat(256 * 1024),
        )) {
            serve(bad)
            assertNothingSaved()
        }
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { silent ->
            assertNothingSaved(refresh(port = silent.localPort, timeoutMs = 300))
        }
    }

    @Test
    fun aBadLabsFileKeepsTheBuiltInLabsAndTheGoodMainList() {
        serve(renamed, "not json")
        assertTrue(refresh().fetch())
        assertEquals("Bazzite new", refresh().load().main.first().name)
        assertEquals(Catalog.parse(builtInLabs), refresh().load().labs)
        assertEquals(1, logs.size)
    }

    @Test
    fun oneBadEntryIsDroppedAlone() {
        val bad = adding(entry("plain", "http://e.example/x.iso")) // http, new id
        serve(adding(entry("odd", "https://e.example/x.iso", "\"format\":\"raw-xz\","), bad))
        assertTrue(refresh().fetch())
        assertEquals(shipped.map { it.id }, refresh().load().main.map { it.id })
        assertFallsBack("steamos", renamed.edit("https://steamdeck-images", "http://steamdeck-images"))
        assertFallsBack("steamos", renamed.edit("\"raw-bz2\"", "\"raw-xz\""))
        // A step that isn't text would crash the screen that shows it.
        assertFallsBack("steamos", renamed.edit("\"When it finishes, remove the USB drive and restart.\"", "7"))
    }

    @Test
    fun signatureDowngradeFallsBack() {
        assertFallsBack("bazzite-deck", renamed.edit("\"require_signature\": true", "\"require_signature\": false"))
        assertFallsBack("bazzite-deck", renamed.edit("keys/bazzite-cosign.pub", "keys/other.pub"))
        assertFallsBack("bazzite-deck", renamed.edit("\"keys/bazzite-cosign.pub\"", "null"))
        val extra = """{"label":"x","iso_url":"https://download.bazzite.gg/x.iso","checksum_url":null},"""
        // Added after the two shipped images.
        assertFallsBack("bazzite-deck", renamed.edit("\"require_signature\": false\n        }", "\"require_signature\": false\n        }, ${extra.dropLast(1)}"))
    }

    @Test
    fun knownSystemsCannotBeWeakenedOrMoved() {
        val sum = "\"https://iso.cachyos.org/handheld/260628/cachyos-handheld-linux-260628.iso.sha256\""
        assertFallsBack("cachyos-handheld", renamed.edit(sum, "null"))
        assertFallsBack("steamos", renamed.edit("steamdeck-images.steamos.cloud", "evil.example"))
        assertFallsBack("steamos", renamed.edit("steamdeck-images.steamos.cloud", "steamdeck-images.steamos.cloud@evil.example"))
        // The page read for the newest build and the signature file count as addresses too.
        assertFallsBack("cachyos-handheld", renamed.edit("https://cachyos.org/download/", "https://evil.example/download/"))
        assertFallsBack("bazzite-deck", renamed.edit("https://download.bazzite.gg/bazzite-deck-stable-live-amd64.iso.sig", "https://evil.example/x.sig"))
        assertFallsBack("bazzite-deck", renamed.edit("keys/bazzite-cosign.pub", "keys/../distros.json"))
        assertFallsBack("steamos", renamed.edit("\"public_key\": null", "\"public_key\": \"keys/missing.pub\""))
    }

    @Test
    fun aRegularSystemMovedToLabsIsStillChecked() {
        serve(renamed, adding(entry("steamos", "https://evil.example/x.img"), builtInLabs))
        assertTrue(refresh().fetch())
        assertEquals(listOf("batocera", "systemrescue"), refresh().load().labs.map { it.id })
    }

    @Test
    fun fetchesAtMostOnceADayUnlessAsked() {
        serve(builtIn)
        assertTrue(refresh().refreshIfDue())
        clock += day - 1
        assertFalse(refresh().refreshIfDue())
        assertEquals(2, hits.size)
        assertTrue(refresh().fetch()) // asked for
        assertEquals(4, hits.size)
        clock += day + 1
        assertTrue(refresh().refreshIfDue())
        assertEquals(6, hits.size)
        clock -= 10 * day // the phone's clock was set back
        assertTrue(refresh().refreshIfDue())
    }

    @Test
    fun aFailedFetchKeepsTheSavedCopyAndIsTriedAgain() {
        serve(renamed)
        assertTrue(refresh().fetch())
        clock += 2 * day
        serve("nonsense")
        assertFalse(refresh().refreshIfDue())
        assertEquals("Bazzite new", refresh().load().main.first().name)
        serve(builtIn)
        assertTrue(refresh().refreshIfDue())
    }

    @Test
    fun aCopyFromAnOlderAppIsIgnored() {
        serve(renamed)
        assertTrue(refresh(version = 1000).fetch())
        assertEquals("Bazzite new", refresh(version = 1000).load().main.first().name)
        assertEquals(shipped, refresh(version = 1001).load().main)
        assertTrue(refresh(version = 1001).refreshIfDue())
    }
}
