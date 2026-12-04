// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YamahaDiagTest {

    @Test
    fun maskAddress_masksMiddleOctets() {
        assertEquals("AA:BB:**:**:**:EE", YamahaDiag.maskAddress("AA:BB:CC:DD:11:EE"))
        assertEquals("AA:BB:**:**:**:EE", YamahaDiag.maskAddress("aa:bb:cc:dd:11:ee"))
    }

    @Test
    fun maskAddress_handlesMalformed() {
        assertEquals("??", YamahaDiag.maskAddress(null))
        assertEquals("??", YamahaDiag.maskAddress(""))
        assertEquals("??", YamahaDiag.maskAddress("AA:BB"))
    }

    @Test
    fun mayConnectSdl_onlyOnWifiWithGateway() {
        assertTrue(YamahaDiag.mayConnectSdl(true, "192.168.1.1"))
        assertFalse(YamahaDiag.mayConnectSdl(false, "192.168.1.1"))
        assertFalse(YamahaDiag.mayConnectSdl(true, null))
        assertFalse(YamahaDiag.mayConnectSdl(true, ""))
    }

    @Test
    fun profile_summary() {
        assertEquals("Tracer 9 (2023)", YamahaDiag.Profile(YamahaDiag.Model.TRACER9, 2023).summary)
        assertEquals("Tracer 9", YamahaDiag.Profile(YamahaDiag.Model.TRACER9, null).summary)
    }

    @Test
    fun profile_modelSetIsComplete() {
        // Todos los modelos de la lista tienen id y etiqueta no vacíos.
        for (m in YamahaDiag.Model.values()) {
            assertTrue("model ${m.name} sin id", m.id.isNotBlank())
            assertTrue("model ${m.name} sin label", m.label.isNotBlank())
        }
    }
}
