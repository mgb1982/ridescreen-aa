package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrDataTest {
    @Test
    fun parsesCarbitSsidPwd() {
        val raw =
            "http://www.carbit.com.cn/downsdk/657/658/_sdk?modelid=37426&sn=Vasr&action=1" +
                "&ssid=CFMOTO4288&pwd=e278450c&uid=abc"
        val qr = QrData.parse(raw)!!
        assertEquals("CFMOTO4288", qr.ssid)
        assertEquals("e278450c", qr.pwd)
        assertEquals(1, qr.action)
        assertTrue(qr.supportsAp)
        assertFalse(qr.supportsP2p)
    }

    @Test
    fun parsesMotoMoriniWifiHashFormat() {
        val raw =
            "http://admin.motomorini.com/app.html?Wifi=ML174167#12345678#dc0d30da1b6c" +
                "&MachineID=dc0d30da1b6c&ProductID=00297"
        val qr = QrData.parse(raw)
        assertNotNull(qr)
        assertEquals("ML174167", qr!!.ssid)
        assertEquals("12345678", qr.pwd)
        assertEquals("dc:0d:30:da:1b:6c", qr.mac)
        assertEquals("00297", qr.modelId)
        assertEquals("dc0d30da1b6c", qr.sn)
        assertTrue(qr.supportsAp)
        assertFalse(qr.supportsP2p)
    }

    @Test
    fun rejectsVehicleInfoQr() {
        assertNull(QrData.parse("code:&engine:&vin:&color:Fuji White"))
        val hint = QrData.parseFailureHint("code:&engine:&vin:&color:Fuji White")
        assertNotNull(hint)
        assertEquals(R.string.qr_hint_bike_info, hint!!)
    }

    @Test
    fun parsesPhoneHotspotAction128() {
        val raw =
            "http://www.carbit.com.cn/down6/645/644/_ylqxos?modelid=21322&sn=t6J4&action=128" +
                "&bm=DD%3A0D%3A30%3A24%3A87%3A6D"
        val qr = QrData.parse(raw)
        assertNotNull(qr)
        assertTrue(qr!!.supportsPhoneHotspot)
        assertFalse(qr.supportsAp)
        assertEquals("dd:0d:30:24:87:6d", qr.mac)
        assertEquals("21322", qr.modelId)
        assertTrue(qr.ssid.startsWith("PHONE-HOTSPOT"))
        assertTrue(qr.pwd.isEmpty())
    }

    @Test
    fun parsesCarbitTokenQr() {
        val qr = QrData.parse("CARBITDC0D3024876D")
        assertNotNull(qr)
        assertTrue(qr!!.supportsPhoneHotspot)
        assertEquals("dc:0d:30:24:87:6d", qr.mac)
    }

    @Test
    fun parsesP2pOnlyZontesSoftApQr() {
        val raw =
            "http://www.carbit.com.cn/down6/645/644/_ylqxos?modelid=34808&action=8" +
                "&ssid=ZT5Gcf3b&pwd=secret&auth=WPA2&mac=34%3A28%3A4a%3A04%3Acf%3A3b&name=ZT5Gcf3b"
        val qr = QrData.parse(raw)!!
        assertEquals("ZT5Gcf3b", qr.ssid)
        assertTrue(qr.supportsP2p)
        assertFalse(qr.supportsAp)
        assertFalse(qr.supportsPhoneHotspot)
        assertEquals("34:28:4a:04:cf:3b", qr.mac)
    }

    @Test
    fun parsesAP2pQrThatOnlyCarriesAName() {
        val raw = "http://www.carbit.com.cn/down6/645/644/_ylqxos?modelid=39605&sn=VPeO&action=8&name=qj_moto_P2P_4039"
        val qr = QrData.parse(raw)!!
        assertEquals("qj_moto_P2P_4039", qr.ssid)
        assertEquals("qj_moto_P2P_4039", qr.name)
        assertEquals("", qr.pwd)
        assertEquals(null, qr.mac)
        assertEquals("39605", qr.modelId)
        assertTrue(qr.supportsP2p)
        assertFalse(qr.supportsAp)
        assertFalse(qr.supportsPhoneHotspot)
    }

    @Test
    fun aP2pQrWithNeitherNameNorMacIsStillRefused() {
        assertEquals(null, QrData.parse("http://www.carbit.com.cn/down6/645/644/_ylqxos?modelid=39605&sn=VPeO&action=8"))
        assertEquals(null, QrData.parse("http://www.carbit.com.cn/down6/645/644/_ylqxos?modelid=39605&sn=VPeO&action=1&name=qj_moto_AP_4039"))
    }

    @Test
    fun aPeerIsMatchedByItsNameWithSomeSlack() {
        assertTrue(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", "qj_moto_P2P_4039"))
        assertTrue(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", "QJ_MOTO_P2P_4039 "))
        assertTrue(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", "DIRECT-xy-qj_moto_P2P_4039"))
        assertTrue(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", "qj_moto_4039"))
        assertFalse(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", "qj_moto_8EAA"))
        assertFalse(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", "ZT_4039"))
        assertFalse(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", "moto"))
        assertFalse(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", ""))
        assertFalse(BikeWifiP2p.peerNameMatches("qj_moto_P2P_4039", null))
        assertTrue(BikeWifiP2p.peerNameMatches("ZT_AABBCC", "ZT_AABBCC"))
    }

    @Test
    fun theDashIsKnownByItsAddressOrByItsName() {
        val qr = QrData.parse("http://g.thinkerride.com?CQKY_5e1c6cb10&81316044&ap=1")!!
            .copy(ssid = "ZT_AABBCC", mac = "02:11:22:33:44:55")
        assertTrue(BikeWifiP2p.isDash(qr, "02:11:22:33:44:55", null))
        assertTrue(BikeWifiP2p.isDash(qr, "021122334456", "another name"))   // some announce the next address
        assertTrue(BikeWifiP2p.isDash(qr, "02:aa:bb:cc:dd:ee", "zt_aabbcc"))
        assertFalse(BikeWifiP2p.isDash(qr, "02:11:22:33:44:59", "TV"))
        assertFalse(BikeWifiP2p.isDash(qr.copy(mac = null), "02:11:22:33:44:55", ""))
    }

    @Test
    fun parsesThinkerridePositionalSoftApQr() {
        val raw = "http://g.thinkerride.com?CQKY_5e1c6cb10&81316044&ap=1"
        val qr = QrData.parse(raw)
        assertNotNull(qr)
        assertEquals("CQKY_5e1c6cb10", qr!!.ssid)
        assertEquals("81316044", qr.pwd)
        assertEquals(1, qr.action)
        assertTrue(qr.supportsAp)
        assertFalse(qr.supportsP2p)
        assertEquals("CQKY_5e1c6cb10", qr.name)
    }

    @Test
    fun parsesBareThinkerrideCqkyToken() {
        val qr = QrData.parse("CQKY_5e1c6cb10&81316044&ap=1")
        assertNotNull(qr)
        assertEquals("CQKY_5e1c6cb10", qr!!.ssid)
        assertEquals("81316044", qr.pwd)
        assertTrue(qr.supportsAp)
    }

    @Test
    fun rejectsIncompleteThinkerrideQr() {
        assertNull(QrData.parse("http://g.thinkerride.com?CQKY_onlyssid&ap=1"))
        assertNull(QrData.parse("http://g.thinkerride.com?ap=1"))
        val hint = QrData.parseFailureHint("http://g.thinkerride.com/download")
        assertNotNull(hint)
        assertEquals(R.string.qr_hint_kove, hint!!)
    }
}
