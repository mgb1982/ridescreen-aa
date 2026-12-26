// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DashScreenHintTest {
    private val es = "ponlo en la interfaz de screen mirroring (en la 125X, la 3) y toca Conectar (si sigue igual, apaga y enciende el contacto)"

    @Test fun onlyThe125xIsToldItsScreen() {
        assertEquals(es, DashScreenHint.fit(es, "21340"))
        assertEquals(es, DashScreenHint.fit(es, null))
        assertEquals("ponlo en la interfaz de screen mirroring y toca Conectar (si sigue igual, apaga y enciende el contacto)", DashScreenHint.fit(es, "37504"))
        assertEquals("请切换到仪表的投屏界面，然后点按“连接”", DashScreenHint.fit("请切换到仪表的投屏界面（125X 上是第 3 个界面），然后点按“连接”", "21334"))
    }

    /** The aside is in brackets in every language: if a translation changes that, this says it. */
    @Test fun itComesOutInEveryLanguage() {
        val dirs = File("src/main/res").listFiles { f -> f.name.startsWith("values") }!!
        var seen = 0
        for (d in dirs) for (f in d.listFiles { x -> x.extension == "xml" }!!) {
            for (m in Regex("""<string name="(conn_detail_bike_wifi_not_found|conn_detail_looking|conn_detail_dash_no_media|help_interfaces_body)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(f.readText())) {
                seen++
                assertTrue("${d.name} ${m.groupValues[1]}", "125X" in m.groupValues[2])
                val out = DashScreenHint.fit(m.groupValues[2], "37504")
                assertFalse("${d.name} ${m.groupValues[1]}: $out", "125X" in out || "  " in out || " ," in out)
            }
        }
        assertTrue("$seen", seen >= 4 * 20)
    }
}
