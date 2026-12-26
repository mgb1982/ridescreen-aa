// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Each cause arrives in Cloudflare under one name, in every language, and none is left out. */
class CauseTest {
    private val sources = File("src/main/java").walk().filter { it.extension == "kt" }.associate { it.name to it.readText() }

    @Test fun namesAreFixedAndTheirOwn() {
        assertEquals(Cause.entries.size, Cause.entries.map { it.title }.toSet().size)
        for (c in Cause.entries) {
            // The server groups with the figures taken out, and cuts what comes before "...Exception" or "...Error".
            assertFalse(c.title, Regex("""\d|Exception|Error""").containsMatchIn(c.title))
            assertTrue(c.title, c.title.length <= 160 && c.title.all { it.code in 32..126 })
            assertEquals(c.title, c.notice, c.title.startsWith("Notice: "))
        }
    }

    @Test fun noErrorWithoutItsCause() {
        val bare = Regex("""\b(set|say)\(\s*Phase\.ERROR""")
        assertEquals(emptyList<String>(), sources.filter { bare.containsMatchIn(it.value) }.keys.toList())
    }

    @Test fun everyCauseIsUsed() {
        val code = sources.filterKeys { it != "Cause.kt" }.values.joinToString("\n")
        for (c in Cause.entries) assertTrue(c.name, Regex("""\bCause\.${c.name}\b""").containsMatchIn(code))
    }

    @Test fun theShortcutToTheServerIsForAndroidAutosOwnFailures() {
        assertEquals(listOf(Cause.AA_NOT_ATTACHED, Cause.AA_DROPPED, Cause.AA_FROZEN), Cause.entries.filter { it.aaServer })
    }
}
