// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.CrashSmsBatch.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One test per defect of the audit of 22 Dec 2026 (first batch), for the parts that run without Android. */
class AuditFixesTest {
    // ── crash

    @Test fun aSpeedFromBeforeTheBlowDoesNotDismissACrash() {
        // Last position 200 ms before the impact, at 80 km/h; the GPS then goes quiet.
        val impact = 10_000L
        var since = 0L
        for (now in impact..impact + 8_000L step 20) {
            since = CrashRules.movingSince(since, CrashRules.speedSince(impact, impact - 200, 80f, now), 15f, now)
            assertFalse("dismissed at +${now - impact} ms", CrashRules.rodeOn(since, now, 5_000L))
        }
        // Really riding on: a new position every second.
        since = 0L
        var rode = false
        for (now in impact + 1..impact + 8_000L step 20) {
            val fixAt = impact + (now - impact) / 1000 * 1000
            since = CrashRules.movingSince(since, CrashRules.speedSince(impact, fixAt, 40f, now), 15f, now)
            rode = rode || CrashRules.rodeOn(since, now, 5_000L)
        }
        assertTrue(rode)
        assertNull(CrashRules.speedSince(impact, impact + 100, 40f, impact + 100 + CrashRules.FRESH_FIX_MS + 1))
        assertNull(CrashRules.speedSince(impact, null, null, impact + 1))
    }

    @Test fun aSmsCountsAsSentOnlyWhenEveryPartLeft() {
        val b = CrashSmsBatch(listOf("Ana", "Joan"), maxTries = 2)
        val a1 = b.begin(0, 2); val j1 = b.begin(1, 1)
        assertEquals(emptyList<String>(), b.sent)
        assertEquals(Next.NOTHING, b.part(0, a1, true))
        assertEquals(emptyList<String>(), b.sent)
        assertEquals(Next.SETTLED, b.part(0, a1, true))
        assertEquals(listOf("Ana"), b.sent)
        assertEquals(Next.RETRY, b.part(1, j1, false))
        assertTrue(b.retrying); assertFalse(b.done)
        val j2 = b.begin(1, 1)
        assertEquals("a late answer of the first try", Next.NOTHING, b.part(1, j1, true))
        assertEquals(Next.SETTLED, b.part(1, j2, false))
        assertEquals(listOf("Joan"), b.failed)
        assertTrue(b.done)
    }

    @Test fun oneFailedPartFailsTheTryOnceAndSilenceIsNotSent() {
        val b = CrashSmsBatch(listOf("Ana"), maxTries = 3)
        val n = b.begin(0, 3)
        assertEquals(Next.RETRY, b.part(0, n, false))
        assertEquals("the other parts of the same try", Next.NOTHING, b.part(0, n, false))
        assertEquals(Next.NOTHING, b.silent(0, n))
        val m = b.begin(0, 3)
        assertEquals(Next.SETTLED, b.silent(0, m))
        assertEquals(emptyList<String>(), b.sent)
        assertEquals(listOf("Ana"), b.failed)
    }

    // ── lock

    @Test fun aLockWithoutAnAnswerIsNotDone() {
        fun done(after: Boolean?, reply: String?) = PkeReply.run {
            val acc = accepted(reply, "2"); val rej = rejected(reply, "2")
            PkeUnlock.Result(true, null, PkeUnlock.Action.LOCK, after, rej, unconfirmed = unconfirmed(true, after, acc, rej)).done
        }
        assertFalse("no reply, no state", done(null, null))
        assertFalse("another frame", done(null, "*AT,1,10,008,AABB#"))
        assertTrue("the box said yes", done(null, "*AT,1,10,001,2,1#"))
        assertTrue("read back locked", done(true, null))
        assertFalse("read back open", done(false, "*AT,1,10,001,2,1#"))
        assertFalse("rejected", done(null, "*AT,1,10,001,2,0#"))
        assertTrue("seat: no reply", PkeReply.unconfirmed(null, null, accepted = false, rejected = false))
        assertFalse("seat: accepted", PkeReply.unconfirmed(null, null, accepted = true, rejected = false))
    }

    @Test fun anOldLaunchOrderIsNotCarriedOutAgain() {
        assertFalse(LaunchOrders.stale(rebuilt = false, flags = 0))
        assertTrue(LaunchOrders.stale(rebuilt = true, flags = 0))
        assertTrue(LaunchOrders.stale(rebuilt = false, flags = 0x00100000 or 0x10000000))   // reopened from Recents
        assertTrue(LaunchOrders.KEYS.containsAll(listOf(MainActivity.EXTRA_WIDGET_CONNECT, MainActivity.EXTRA_BT_TRIGGER, AndroidAutoService.EXTRA_RESUME)))
    }

    // ── privacy

    @Test fun theDashPasswordNeverReachesTheLog() {
        val qrs = listOf(
            "https://www.motomorini.com/app?Wifi=ML_TEST#Secreto9#aabbccddeeff&MachineID=123",
            "https://download.thinkerride.com/x?CQKY_TEST&Secreto9&ap=1",
            "CQKY_TEST&Secreto9&ap=1",
            "http://x.y/z?ssid=ZT_TEST&pwd=Secreto9&action=1",
        )
        for (q in qrs) {
            val out = QrData.loggableRaw(q)
            assertFalse(out, out.contains("Secreto9"))
            assertTrue(out, out.contains("TEST"))
        }
        assertEquals("https://example.com/manual", QrData.loggableRaw("https://example.com/manual"))
    }

    // ── cameras

    @Test fun nearARestrictedCountryTheLastAnswerIsWorthLittle() {
        val figueres = KnownCountry("ES", 42.27, 2.96, 0.0)
        assertTrue(CameraCountryPolicy.camerasAllowed(figueres, 42.29, 2.94))
        assertFalse("Perpignan, 47 km on", CameraCountryPolicy.camerasAllowed(figueres, 42.69, 2.90))
        assertFalse("Hendaye", CameraCountryPolicy.camerasAllowed(KnownCountry("ES", 43.31, -1.90, 0.0), 43.36, -1.77))
        val madrid = KnownCountry("ES", 40.42, -3.70, 0.0)
        assertTrue(CameraCountryPolicy.camerasAllowed(madrid, 40.80, -3.70))
        assertFalse(CameraCountryPolicy.camerasAllowed(madrid, 40.90, -3.70))
    }

    // ── notifications

    @Test fun nothingElseUsesTheCrashAlarmsNotification() {
        val dir = java.io.File("src/main/java/dev/zanderp/opencfmoto").takeIf { it.isDirectory } ?: java.io.File("app/src/main/java/dev/zanderp/opencfmoto")
        val users = dir.walkTopDown().filter { it.extension == "kt" && Regex("""\b450[12]\b""").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(listOf("CrashDetector.kt"), users)
    }
}
