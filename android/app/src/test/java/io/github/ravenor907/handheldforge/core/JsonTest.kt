package io.github.ravenor907.handheldforge.core

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JsonTest {
    private fun refused(text: String) {
        try {
            Json.parse(text)
            fail("accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message, e.message!!.startsWith("JSON: nested too deep at "))
        }
    }

    private fun nested(depth: Int) = "[".repeat(depth) + "]".repeat(depth)

    @Test fun endlessListsAreRefused() = refused("[".repeat(100_000))

    @Test fun endlessObjectsAreRefused() = refused("""{"a":""".repeat(100_000))

    @Test fun sixtyFourDeepParses() {
        Json.parse(nested(64))
        // Depth, not the number of lists and objects.
        Json.parse(List(200) { """{"a":[]}""" }.joinToString(",", "[", "]"))
    }

    @Test fun sixtyFiveDeepIsRefused() {
        refused(nested(65))
        refused("""{"a":""" + nested(64) + "}")
    }
}
