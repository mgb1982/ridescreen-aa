// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** A doubled backslash reaches the screen as "\", and Android drops a quotation mark that is not escaped. */
class TextEscapesTest {
    @Test fun noStrayMarksInAnyLanguage() {
        val text = Regex("<(?:string|item)[^>]*>(.*?)</(?:string|item)>", RegexOption.DOT_MATCHES_ALL)
        val quoted = Regex("\\s*(&quot;|\").*(&quot;|\")\\s*", RegexOption.DOT_MATCHES_ALL)
        val loose = Regex("(?<!\\\\)(&quot;|\")")
        val bad = ArrayList<String>()
        for (dir in File("src/main/res").listFiles { f -> f.name.startsWith("values") }!!.sorted())
            for (file in dir.listFiles { f -> f.name.startsWith("strings") }!!.sorted())
                for (m in text.findAll(file.readText())) {
                    val v = m.groupValues[1]
                    if ("\\\\" in v || (!quoted.matches(v) && loose.containsMatchIn(v))) bad += "${dir.name}/${file.name}: ${v.take(80)}"
                }
        assertEquals(emptyList<String>(), bad)
    }
}
