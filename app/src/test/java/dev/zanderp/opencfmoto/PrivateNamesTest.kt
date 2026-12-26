// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateNamesTest {
    private fun m(line: String, vararg names: String) = PrivateNames.mask(line, names.toList())

    @Test fun devicesInTheRadioLines() {
        assertEquals("[BT-TRIG] *** (**:**:**:**:BB:CC) is the saved bike — using it as the Bluetooth trigger from now on",
            m("[BT-TRIG] PKE-4404 (**:**:**:**:BB:CC) is the saved bike — using it as the Bluetooth trigger from now on"))
        assertEquals("[BT-TRIG] trigger device *** (**:**:**:**:BB:CC) connected · AA service=false",
            m("[BT-TRIG] trigger device Casco de Ana (2) (**:**:**:**:BB:CC) connected · AA service=false"))
        assertEquals("[P2P] peer: name='***' addr=**:**:**:**:22:33 status=AVAILABLE", m("[P2P] peer: name='Ana's phone' addr=**:**:**:**:22:33 status=AVAILABLE"))
        assertEquals("P2P join failed: x — trying the dash's network '***'", m("P2P join failed: x — trying the dash's network 'ZT851066'", "ZT851066"))
        assertEquals("[P2P] joined the dash's network '***' as normal Wi‑Fi", m("[P2P] joined the dash's network 'ZT851066' as normal Wi‑Fi"))
        assertEquals("[PKE] found the box: **:**:**:**:22:33 '***' -61 dBm", m("[PKE] found the box: **:**:**:**:22:33 'BT-1234' -61 dBm"))
        assertEquals("[OBD] live reader on for '***' (read only)", m("[OBD] live reader on for 'V-LINK' (read only)"))
        assertEquals("[BTN] music-only device \"***\" → KEYCODE_MEDIA_NEXT passed", m("[BTN] music-only device \"Cardo de Luis\" → KEYCODE_MEDIA_NEXT passed"))
        assertEquals("[MIC] using Bluetooth headset mic (***) — input not listed yet", m("[MIC] using Bluetooth headset mic (Cardo de Luis) — input not listed yet"))
        assertEquals("[WEAR-UPD] sent 3100 KB to *** in 41s", m("[WEAR-UPD] sent 3100 KB to Reloj de Ana in 41s"))
    }

    @Test fun aNameThePhoneKnowsGoesEverywhere() {
        assertEquals("Wi-Fi joined: *** (network=101, bind deferred until AA video)", m("Wi-Fi joined: ZT851066 (network=101, bind deferred until AA video)", "ZT851066"))
        assertEquals("→ Auto-connect: '***' (in range)", m("→ Auto-connect: 'La negra' (in range)", "La negra", "ZT851066"))
    }

    @Test fun theCrashItselfStaysReadable() {
        val stack = "java.lang.NullPointerException: Attempt to invoke virtual method 'void android.view.View.setVisibility(int)' on a null object reference\n" +
            "\tat dev.zanderp.opencfmoto.AnonymousTelemetry.flush(AnonymousTelemetry.kt:201)"
        assertEquals("a rider called Ana, and a name too short to look for", stack, m(stack, "Ana", "Vi"))
        assertEquals("[RESTART] state was 'Connecting'", m("[RESTART] state was 'Connecting'"))
        assertEquals("[BT-TRIG] ? (null) connected", m("[BT-TRIG] ? (null) connected"))
    }

    @Test fun inTheLogSharedByHand() {
        assertEquals("13 letters", PrivateNames.letters("Calle Mayor 5")); assertEquals("0 letters", PrivateNames.letters(null))
        val o = PrivateNames.other("[TV] Salón de Ana"); assertFalse("Ana" in o); assertTrue(o.endsWith("(17)"))
        assertEquals("", PrivateNames.other(null))
    }
}
