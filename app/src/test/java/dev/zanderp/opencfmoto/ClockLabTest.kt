package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ClockLabTest {
    @Test fun onlyTheDashesThatTakeTheTimeGetTheButton() {
        assertTrue(ClockLab.canSetClock("21340")); assertTrue(ClockLab.canSetClock("37504"))
        for (other in listOf("21334", "21313", "21321", "48405", "39605", "37501", "", null)) assertFalse("$other", ClockLab.canSetClock(other))
    }

    @Before
    fun resetDefaults() {
        ClockLab.applyFrom(ClockQueryMode.EMPTY, ClockTimeSyncMode.ECHO, false, keepWifi = false)
    }

    @Test
    fun defaultsMatchLatest() {
        assertEquals(ClockLabPreset.LATEST, ClockLab.matchingPreset())
        assertEquals(
            "[CLOCK-LAB] query=empty timeSync=echo bt=off keepWifi=off channel=-",
            ClockLab.banner(null),
        )
    }

    @Test
    fun presetsFillKnobs() {
        ClockLab.applyPreset(ClockLabPreset.V2012)
        assertEquals(ClockQueryMode.CARBIT, ClockLab.query)
        assertEquals(ClockTimeSyncMode.ECHO, ClockLab.timeSync)
        assertEquals(false, ClockLab.bluetooth)
        assertEquals(ClockLabPreset.V2012, ClockLab.matchingPreset())

        ClockLab.applyPreset(ClockLabPreset.ZONTES)
        assertEquals(ClockQueryMode.ZONTES, ClockLab.query)
        assertEquals(ClockLabPreset.ZONTES, ClockLab.matchingPreset())

        ClockLab.applyPreset(ClockLabPreset.PHONE_SYNC)
        assertEquals(ClockTimeSyncMode.PHONE, ClockLab.timeSync)
        assertEquals(ClockLabPreset.PHONE_SYNC, ClockLab.matchingPreset())

        ClockLab.applyPreset(ClockLabPreset.BT_LISTEN)
        assertEquals(true, ClockLab.bluetooth)
        assertEquals(ClockLabPreset.BT_LISTEN, ClockLab.matchingPreset())
    }

    @Test
    fun presetLeavesKeepWifiAlone() {
        ClockLab.keepWifi = true
        ClockLab.applyPreset(ClockLabPreset.ZONTES)
        assertEquals(true, ClockLab.keepWifi)
        assertEquals(ClockLabPreset.ZONTES, ClockLab.matchingPreset())
    }

    @Test
    fun clockFixReachesThe125mOnlyOnThePhoneHotspot() {
        assertEquals(true, PxcHandshake.clockFixDash("21340", phoneHotspotDash = false))
        assertEquals(true, PxcHandshake.clockFixDash(" 21340 ", phoneHotspotDash = true))
        assertEquals(true, PxcHandshake.clockFixDash("21322", phoneHotspotDash = true))
        assertEquals(true, PxcHandshake.clockFixDash("21334", phoneHotspotDash = false))
        assertEquals(true, PxcHandshake.clockFixDash("21313", phoneHotspotDash = false))
        assertEquals(true, PxcHandshake.clockFixDash("21321", phoneHotspotDash = false))
        assertEquals(true, PxcHandshake.clockFixDash("34808", phoneHotspotDash = false))
        // Moto Morini & co. share the Carbit channels but host their own Wi‑Fi: no change for them.
        assertEquals(false, PxcHandshake.clockFixDash("21322", phoneHotspotDash = false))
        assertEquals(false, PxcHandshake.clockFixDash("21333", phoneHotspotDash = true))
        assertEquals(false, PxcHandshake.clockFixDash(null, phoneHotspotDash = true))
        assertEquals(false, PxcHandshake.clockFixDash("", phoneHotspotDash = false))
    }

    @Test
    fun likeTheOfficialAppOnlyActsOnTheVogeAndTheQj() {
        val lab = ClockQueryMode.OFFICIAL
        assertEquals(lab, ClockQueryMode.byId("official"))
        assertEquals(true, PxcHandshake.officialClockLab(" 37504 ", lab))
        assertEquals(lab, PxcHandshake.queryModeFor("37504", lab, phoneHotspotDash = false))
        // With the option off that dash gets the standard time, never the Zontes one nor an empty ack.
        assertEquals(false, PxcHandshake.officialClockLab("37504", ClockQueryMode.EMPTY))
        assertEquals(ClockQueryMode.STANDARD, PxcHandshake.queryModeFor("37504", ClockQueryMode.EMPTY, false))
        assertEquals(true, PxcHandshake.isVoge(" 37504 "))
        assertEquals(false, PxcHandshake.isVoge("37501"))
        assertEquals(false, PxcHandshake.isVoge(null))
        // The QJ has it with the option on and by default.
        assertEquals(true, PxcHandshake.officialClockLab(" 37501 ", lab))
        assertEquals(lab, PxcHandshake.queryModeFor("37501", lab, phoneHotspotDash = false))
        assertEquals(true, PxcHandshake.officialClockLab(" 37501 ", ClockQueryMode.EMPTY))
        assertEquals(lab, PxcHandshake.queryModeFor("37501", ClockQueryMode.EMPTY, false))
        // On other dashes the option is the default answer.
        for (ch in listOf("37502", "21333", "", null)) {
            assertEquals(false, PxcHandshake.officialClockLab(ch, lab))
            assertEquals(ClockQueryMode.EMPTY, PxcHandshake.queryModeFor(ch, lab, false))
        }
        assertEquals(ClockQueryMode.ZONTES, PxcHandshake.queryModeFor("21340", lab, false))
        assertEquals(ClockQueryMode.ZONTES, PxcHandshake.queryModeFor("21340", ClockQueryMode.EMPTY, false))
        assertEquals(ClockQueryMode.NO_ACK, PxcHandshake.queryModeFor("21340", ClockQueryMode.NO_ACK, false))
    }

    @Test
    fun theQjRiderCanTakeItsDefaultAway() {
        val plain = ClockQueryMode.PLAIN
        assertEquals(plain, ClockQueryMode.byId("plain"))
        assertEquals(false, PxcHandshake.officialClockLab("37501", plain))
        assertEquals(ClockQueryMode.EMPTY, PxcHandshake.queryModeFor("37501", plain, false))
        // The other lab answers go alone, as before.
        for (m in listOf(ClockQueryMode.STANDARD, ClockQueryMode.CARBIT, ClockQueryMode.ZONTES, ClockQueryMode.NO_ACK)) {
            assertEquals(false, PxcHandshake.officialClockLab("37501", m))
            assertEquals(m, PxcHandshake.queryModeFor("37501", m, false))
        }
        // On any other dash it changes nothing.
        for (ch in listOf("21340", "21334", "37504", "37502", "21333", "", null)) {
            assertEquals(false, PxcHandshake.officialClockLab(ch, plain))
            assertEquals(PxcHandshake.queryModeFor(ch, ClockQueryMode.EMPTY, false), PxcHandshake.queryModeFor(ch, plain, false))
        }
    }

    @Test
    fun mixedKnobsHaveNoPreset() {
        ClockLab.applyFrom(ClockQueryMode.ZONTES, ClockTimeSyncMode.PHONE, true)
        assertNull(ClockLab.matchingPreset())
        assertEquals(
            "[CLOCK-LAB] query=zontes timeSync=phone bt=on keepWifi=off channel=21340",
            ClockLab.banner("21340"),
        )
    }

    @Test
    fun smartThresholdDefaultsTo2_3ValueAndIsInTheLabOptions() {
        assertEquals(2_000L, ClockLab.DEFAULT_SMART_THRESHOLD_MS)
        assertEquals(listOf(1_950L, 2_000L, 2_100L, 2_200L, 2_450L), ClockLab.SMART_THRESHOLD_OPTIONS)
        assert(ClockLab.DEFAULT_SMART_THRESHOLD_MS in ClockLab.SMART_THRESHOLD_OPTIONS)
        // Same default as 2.3's constant: no behaviour change unless the rider picks another in the lab.
        assertEquals(PxcHandshake.SLOW_QUERY_TIME_MS, ClockLab.DEFAULT_SMART_THRESHOLD_MS)
    }

    @Test
    fun clockWrongLineCarriesDelayHeartbeatAndResyncs() {
        val before = Triple(ClockLab.lastQueryTimeAfterMs, ClockLab.lastBeatFirst, ClockLab.resyncsThisBoot)
        val beforeDash = ClockLab.lastDashBootEpochMs to ClockLab.connsThisBoot
        try {
            ClockLab.lastQueryTimeAfterMs = 2_050L
            ClockLab.lastBeatFirst = true
            ClockLab.resyncsThisBoot = 1
            ClockLab.lastDashBootEpochMs = 0L
            ClockLab.connsThisBoot = 0
            assertEquals(
                "[RESYNC] rider fixed clock by hand (button) — last QUERY_TIME after 2050ms, our heartbeat before it: yes, resyncs this boot 1, dash up ?, connection 0 of this boot",
                ClockLab.clockWrongLine("button"),
            )
            // The dash booted 85 s before "now": the line says how long it has been up when the button is pressed.
            ClockLab.lastDashBootEpochMs = 1_000_000L
            ClockLab.connsThisBoot = 2
            assertEquals(
                "[RESYNC] rider fixed clock by hand (button) — last QUERY_TIME after 2050ms, our heartbeat before it: yes, resyncs this boot 1, dash up ~85 s, connection 2 of this boot",
                ClockLab.clockWrongLine("button", nowMs = 1_000_000L + 85_400L),
            )
        } finally {
            ClockLab.lastQueryTimeAfterMs = before.first
            ClockLab.lastBeatFirst = before.second
            ClockLab.resyncsThisBoot = before.third
            ClockLab.lastDashBootEpochMs = beforeDash.first
            ClockLab.connsThisBoot = beforeDash.second
        }
    }

    @Test
    fun firstResyncOfABootGoesAfterTheShortDelay() {
        assertEquals(3_000L, ClockLab.resyncDelayMs(0, null, 3_000L))
        assertEquals(3_000L, ClockLab.resyncDelayMs(0, 5_000L, 3_000L))
    }

    @Test
    fun laterResyncsWait20sSinceThePreviousOne() {
        // 16 Nov 2026: resyncs 4-7 s apart all came back late.
        assertEquals(13_000L, ClockLab.resyncDelayMs(1, 7_000L, 3_000L))
        assertEquals(3_000L, ClockLab.resyncDelayMs(2, 30_000L, 3_000L))
        assertEquals(3_000L, ClockLab.resyncDelayMs(1, 18_500L, 3_000L))
    }

    @Test fun dashLooksStuckAfterThreeLateResyncsInARow() {
        // 25 Nov 2026, 05:01 (125X, cold): 2094 → resync → 2120 → resync → 2039 → third try 1992 = clock right.
        // So two late resyncs aren't enough to call it stuck; a third one still is (17 Nov: all late, 00:00).
        assertEquals(false, ClockLab.dashLooksStuck(0))
        assertEquals(false, ClockLab.dashLooksStuck(1))
        assertEquals(false, ClockLab.dashLooksStuck(2))
        assertEquals(true, ClockLab.dashLooksStuck(3))
        assertEquals(true, ClockLab.dashLooksStuck(4))
    }
}
