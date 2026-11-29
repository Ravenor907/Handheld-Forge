package io.github.ravenor907.handheldforge.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.concurrent.thread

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

    /** A pattern that matches nothing but takes for ever to say so on a long run of "a". */
    private val endless = "(.*a){20}$"

    private val slow = "https://e.example/" + "a".repeat(60) + "!.iso"

    private fun lookup(id: String, pattern: String, url: String) =
        """{"id":"$id","name":"$id","enabled":true,"images":[{"label":"a","iso_url":"$url","checksum_url":null,""" +
            """"latest_page":"https://e.example/p","latest_pattern":"$pattern"}]}"""

    @Test(timeout = 15_000)
    fun patternsAndAddressesCannotHangOrBloatTheList() {
        val start = "https://e.example/"
        val long = start + "x".repeat(2001 - start.length - 4) + "/iso" // a short file name: only the address is long
        val ok = start + "os-1.iso"
        val atLimit = "os-(1)" + "x?".repeat(97) // 200 characters
        serve(
            adding(
                listOf(
                    lookup("wordy", atLimit + "y", start + "os-1y.iso"),
                    entry("long", long),
                    lookup("fine", atLimit, ok),
                    entry("edge", long.dropLast(1)),
                ).joinToString(","),
            ),
        )
        val began = System.nanoTime()
        assertTrue(refresh().fetch())
        val ids = refresh().load().main.map { it.id }
        assertTrue(System.nanoTime() - began < 10_000_000_000L)
        assertEquals(listOf("fine", "edge") + shipped.map { it.id }, ids)
    }

    /** The shipped list with three more entries whose patterns never finish. */
    private fun hostile() = adding((1..3).joinToString(",") { lookup("slow$it", endless, slow) })

    private fun assertWithinOneBudget(work: () -> Unit) {
        val began = System.nanoTime()
        work()
        assertTrue(System.nanoTime() - began < 4_000_000_000L)
    }

    @Test(timeout = 15_000)
    fun aFileWithSeveralSlowPatternsIsRefusedWithinOneBudget() {
        serve(hostile())
        assertWithinOneBudget { assertNothingSaved() }
    }

    @Test(timeout = 15_000)
    fun aSlowPatternInTheLastEntryRefusesTheFileToo() {
        // No entry follows it, so only the look at the clock after the entry can refuse the file.
        serve("""{"schema":1,"distros":[${entry("fine", "https://e.example/os-1.iso")},${lookup("slow", endless, slow)}]}""")
        assertWithinOneBudget { assertNothingSaved() }
    }

    @Test(timeout = 15_000)
    fun aSavedCopyThatRunsOutOfTimeIsDeleted() {
        val copy = File(dir, "distros.json")
        copy.writeText("1000 $clock\n" + hostile())
        assertWithinOneBudget { assertEquals(shipped, refresh().load().main) }
        assertFalse(copy.exists())
    }

    @Test(timeout = 5_000)
    fun aMatchIsGivenUpEvenWhenTheEngineNeverReadsThroughTheWrapper() {
        // Android's matcher copies the text with toString() first, so a clock in the wrapper never runs.
        assertTrue(timedMatch("a", "a", 300) { _, _ -> Thread.sleep(60_000) }.isFailure)
        assertTrue(timedMatch(endless, "a".repeat(60) + "!", 300) { re, t -> re.find(t) }.isFailure)
        assertTrue(timedMatch("((?:a|b)*)x", "ab".repeat(500_000), 300) { re, t -> re.find(t) }.isFailure)
        assertTrue(timedMatch("(", "a", 300) { re, t -> re.find(t) }.isFailure)
        assertEquals("1", timedMatch("os-(1)", "os-1", 300) { re, t -> re.find(t)!!.groupValues[1] }.getOrThrow())
    }

    @Test
    fun aDriveSizeOutOfRangeOrBelowTheBuiltInOneFallsBack() {
        val size = Regex("\"min_drive_gb\": \\d+")
        // The first size in the file is Bazzite's.
        for (bad in listOf("4294967296", "0", "-1", "4097", "16.5", "\"64\"", "null", "1")) {
            assertFallsBack("bazzite-deck", renamed.replaceFirst(size, "\"min_drive_gb\": $bad"))
        }
        serve(adding(entry("big", "https://e.example/x.iso", "\"min_drive_gb\":4096,")))
        assertTrue(refresh().fetch())
        assertEquals(4096, refresh().load().main.first().minDriveGb)
    }

    @Test
    fun anIdStaysInItsOwnFile() {
        // The real built-in entries, so no other check can be what drops them.
        fun cut(list: String, from: String, to: String) =
            "{" + list.substringAfter("\"id\": \"$from\"").substringBefore("\"id\": \"$to\"").let { "\"id\": \"$from\"$it" }
                .trimEnd().removeSuffix("{").trimEnd().removeSuffix(",")
        serve(
            adding(cut(builtInLabs, "batocera", "systemrescue")),
            adding(cut(builtIn, "steamos", "cachyos-handheld"), builtInLabs),
        )
        assertTrue(refresh().fetch())
        assertEquals(shipped, refresh().load().main)
        assertEquals(listOf("batocera", "systemrescue"), refresh().load().labs.map { it.id })
    }

    @Test
    fun aKnownSystemCannotLoseItsWarningOrChangeHowItIsWritten() {
        val warning = Regex("\"warning\": \"[^\"]*\",")
        // The only warning and "write" in the main list are CachyOS's.
        for (bad in listOf("", "\"warning\": \"\",", "\"warning\": null,")) {
            assertFallsBack("cachyos-handheld", renamed.replaceFirst(warning, bad))
        }
        assertFallsBack("cachyos-handheld", renamed.edit("\"write\": \"raw\",", "\"write\": \"copy\","))
        assertFallsBack("cachyos-handheld", renamed.edit("\"write\": \"raw\",", ""))
        val labs = builtInLabs.edit("\"Batocera\",", "\"Batocera new\",")
        serve(builtIn, labs.edit("\"raw-gz\"", "\"raw-bz2\""))
        assertTrue(refresh().fetch())
        assertEquals(Catalog.parse(builtInLabs), refresh().load().labs)
    }

    @Test
    fun aFileNameThatDoesNotBelongDropsTheEntry() {
        val start = "https://e.example/"
        val entries = listOf(
            "up" to "$start..",
            "hidden" to "$start.hidden",
            "slash" to "${start}os.iso/",
            "query" to "${start}os.iso?x=1",
            "long" to start + "x".repeat(201),
            // The image store's own names and endings: a file saved as one would be read as its mark.
            "marker" to "${start}os.iso.verified",
            "upper" to "${start}OS.ISO.VERIFIED",
            "partial" to "${start}os.iso.part",
            "expected" to "${start}os.iso.part.expected",
            "temp" to "${start}os.tmp",
            "index" to "${start}Images.TXT",
            "folder" to "${start}Ventoy",
            "plain" to "${start}My_os-1.0+b.iso",
            "edge" to start + "x".repeat(200),
        )
        serve(adding(entries.joinToString(",") { entry(it.first, it.second) }))
        assertTrue(refresh().fetch())
        assertEquals(listOf("plain", "edge") + shipped.map { it.id }, refresh().load().main.map { it.id })
    }

    @Test
    fun theBuiltInListsPassTheirOwnChecks() {
        // A dropped entry would come back as the built-in one, under its old name.
        fun String.marked() = replace(Regex("\"edition\": \""), "\"edition\": \"new ")
        serve(builtIn.marked(), builtInLabs.marked())
        assertTrue(refresh().fetch())
        val got = refresh().load()
        for (d in got.main + got.labs) assertTrue(d.id, d.edition.startsWith("new "))
        assertEquals(shipped.size, got.main.size)
        assertEquals(Catalog.parse(builtInLabs).size, got.labs.size)
    }

    /** Sends [start], then [drip] a byte every 200 ms for 6 seconds at most. */
    private fun assertCutOff(start: String, drip: String) {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { s ->
            thread(isDaemon = true) {
                runCatching {
                    s.accept().use { sock ->
                        val out = sock.getOutputStream()
                        out.write(start.toByteArray())
                        for (c in drip.take(30)) {
                            out.write(c.code)
                            out.flush()
                            Thread.sleep(200)
                        }
                    }
                }
            }
            val began = System.nanoTime()
            assertNothingSaved(refresh(port = s.localPort, timeoutMs = 500))
            assertTrue(System.nanoTime() - began < 2_000_000_000L)
        }
    }

    @Test
    fun aDrippedBodyIsCutOffAtTheLimit() = assertCutOff("HTTP/1.1 200 OK\r\nContent-Length: 100000\r\n\r\n", builtIn)

    @Test
    fun drippedHeadersAreCutOffAtTheLimit() = assertCutOff("HTTP/1.1 200 OK\r\n", "X-Slow: " + "a".repeat(100))

    /** With no length given, closing the connection looks like the end of the file. */
    @Test
    fun aListCutOffAtTheLimitIsNotTakenAsWhole() =
        assertCutOff("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$builtIn", " ".repeat(100))
}

