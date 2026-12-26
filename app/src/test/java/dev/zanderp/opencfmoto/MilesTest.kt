// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** A rider on miles: the dash, the shared cards, the trip video and the maintenance book. */
class MilesTest {
    @Test fun gaugeScales() {
        val options = DashboardMode.SPEED_MAX_OPTIONS.toList()
        assertEquals(listOf(80, 90, 100, 140, 160), options.map { FmtCore.speedScale(it, true) })
        assertEquals(options, options.map { FmtCore.speedScale(it, false) })
    }

    @Test fun readingsChangeTogether() {
        val km = DashboardMode.Data(5000.0, 100.0, false, 90.0, null, null, null, null, null, null, null, true,
            tripKm = 16.09344, avgKmh = 50.0, maxKmh = 120.0, nextTurnM = 350)
        val mi = km.inMiles()
        assertEquals(62.137, mi.speedKmh!!, 0.01)
        assertEquals(31.07, mi.avgKmh!!, 0.01)
        assertEquals(74.56, mi.maxKmh!!, 0.01)
        assertEquals(10.0, mi.tripKm!!, 0.001)
        assertEquals(5000.0, mi.rpm!!, 0.0)
        assertEquals(90.0, mi.coolant!!, 0.0)
        assertEquals(350, mi.nextTurnM)
        assertNull(DashboardMode.Data(null, null, false, null, null, null, null, null, null, null, null, true).inMiles().speedKmh)
    }

    @Test fun nextTurn() {
        assertEquals("330" to "ft", DashPhoneMath.turnText(100, Locale.US, true))
        assertEquals("0.8" to "mi", DashPhoneMath.turnText(1234, Locale.US, true))
        assertEquals("0,8" to "mi", DashPhoneMath.turnText(1234, Locale.GERMANY, true))
        assertEquals("1.2" to "km", DashPhoneMath.turnText(1234, Locale.US))
    }

    @Test fun arcCaption() {
        assertEquals("mph", DashSkinMath.arcScale(DashSkinMath.Secondary.SPEED, 80, 10_000, "mph").caption)
        assertEquals("km/h", DashSkinMath.arcScale(DashSkinMath.Secondary.SPEED, 120, 10_000).caption)
        assertEquals("×1000 r/min", DashSkinMath.arcScale(DashSkinMath.Secondary.RPM, 80, 10_000, "mph").caption)
    }

    @Test fun labels() {
        assertEquals("Mi shown on the dash", FmtCore.relabel("Km shown on the dash", true))
        assertEquals("계기판에 표시된 mi를 입력하세요", FmtCore.relabel("계기판에 표시된 km를 입력하세요", true))
        assertEquals("mi'yi düzelt", FmtCore.relabel("km'yi düzelt", true))
        assertEquals("Corrigir milhas", FmtCore.relabel("Corrigir quilómetros", true))
        assertEquals("Corregir km", FmtCore.relabel("Corregir km", false))
        assertEquals("kmart", FmtCore.relabel("kmart", true))
    }

    /** No text shown with a number in miles may keep "km", in any language. */
    @Test fun everyLanguageLosesTheKm() {
        val keys = listOf("share_km", "share_avg", "share_max", "dc_km_today", "dc_kmh_avg", "dc_kmh_max", "tvl_of_km", "maint_odometer_input", "maint_fix_km",
            "maint_done_dialog", "maint_interval_km", "maint_last_km", "maint_first_km", "maint_odometer_unset", "maint_odometer_dialog", "records_line",
            "record_top_speed", "record_best_day")
        val left = Regex("(?iu)(?<!\\p{L})(km|км)|kilom(?!étrage)|quil[oó]metro|χιλι[οό]μ|χλμ|килом|кілом")
        val dirs = File("src/main/res").listFiles { f -> f.name.startsWith("values") && File(f, "strings_v2.xml").exists() }!!
        assertTrue(dirs.size >= 20)
        for (dir in dirs) {
            val xml = dir.listFiles { f -> f.name.startsWith("strings") }!!.joinToString("\n") { it.readText() }
            for (key in keys) {
                val text = Regex("<string name=\"$key\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1) ?: continue
                val said = FmtCore.relabel(text, true)
                assertFalse("${dir.name} $key: $said", left.containsMatchIn(said))
            }
            val plural = Regex("<plurals name=\"trips_day_summary\"[^>]*>(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1) ?: continue
            assertFalse(dir.name, left.containsMatchIn(FmtCore.relabel(plural, true)))
        }
    }
}
