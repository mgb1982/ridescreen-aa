// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChinaRegionTest {
    private val inside = mapOf(
        "Beijing" to (39.904 to 116.407), "Shanghai" to (31.230 to 121.474), "Guangzhou" to (23.129 to 113.264),
        "Chengdu" to (30.573 to 104.066), "Kunming" to (25.038 to 102.718), "Lhasa" to (29.652 to 91.172),
        "Urumqi" to (43.825 to 87.617), "Kashgar" to (39.470 to 75.990), "Harbin" to (45.757 to 126.642),
        "Haikou" to (20.044 to 110.199), "Xiamen" to (24.480 to 118.089), "Dalian" to (38.914 to 121.615),
        "Hohhot" to (40.842 to 111.749), "Chongqing" to (29.563 to 106.551),
    )
    private val outside = mapOf(
        "Hong Kong" to (22.302 to 114.177), "Macao" to (22.199 to 113.544), "Taipei" to (25.033 to 121.565),
        "Pyongyang" to (39.039 to 125.762), "Seoul" to (37.566 to 126.978), "Ulaanbaatar" to (47.886 to 106.906),
        "Hanoi" to (21.028 to 105.854), "Kathmandu" to (27.717 to 85.324), "Vladivostok" to (43.115 to 131.886),
        "Almaty" to (43.238 to 76.946), "Tokyo" to (35.676 to 139.650), "Madrid" to (40.417 to -3.704),
        "Bangkok" to (13.756 to 100.502),
    )

    @Test fun citiesInMainlandChina() {
        for ((name, p) in inside) assertTrue(name, ChinaRegion.inMainland(p.first, p.second))
    }

    @Test fun placesOutsideMainlandChina() {
        for ((name, p) in outside) assertFalse(name, ChinaRegion.inMainland(p.first, p.second))
    }

    @Test fun keysAreThirtyTwoHex() {
        assertTrue(ChinaRegion.validKey("0123456789abcdef0123456789ABCDEF"))
        assertFalse(ChinaRegion.validKey(""))
        assertFalse(ChinaRegion.validKey("0123456789abcdef0123456789abcde"))
        assertFalse(ChinaRegion.validKey("0123456789abcdef0123456789abcdeg"))
    }

    @Test fun tileAddressCarriesLayerAndKey() {
        val u = ChinaRegion.tileUrl(3, "cva", "k")
        assertTrue(u, u.startsWith("https://t3.tianditu.gov.cn/cva_w/wmts?"))
        assertTrue(u, u.contains("LAYER=cva") && u.contains("TILEMATRIXSET=w") && u.endsWith("&tk=k"))
        assertTrue(u, u.contains("TILEMATRIX={z}&TILEROW={y}&TILECOL={x}"))
    }
}
