package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.DashReport.FAIL
import dev.zanderp.opencfmoto.DashReport.OK
import dev.zanderp.opencfmoto.DashReport.Outcome
import dev.zanderp.opencfmoto.DashReport.Reached
import dev.zanderp.opencfmoto.DashReport.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashReportTest {
    @Test fun modelIdsPass() {
        assertEquals("37426", DashReport.cleanDash(" 37426 "))
        assertEquals("66660703", DashReport.cleanDash("66660703"))
        assertEquals("CF 800-MT", DashReport.cleanDash("CF  800-MT"))
    }

    @Test fun anythingThatCouldIdentifyABikeStaysOnThePhone() {
        for (s in listOf(null, "", "aa:bb:cc:dd:ee:ff", "aa-bb-cc-dd-ee-ff", "AABBCCDDEEFF", "112233445566", "123456789", "A1B2C3",
            "SN12345678", "moto ñ", "x".repeat(41))) assertNull("$s", DashReport.cleanDash(s))
    }

    @Test fun screenSize() {
        assertEquals("1024x464", DashReport.cleanRes(1024 to 464))
        assertNull(DashReport.cleanRes(null))
        assertNull(DashReport.cleanRes(99 to 464))
    }

    @Test fun aConnectionCountsAsFailedUntilThePictureArrives() {
        val started = DashReport.next(null, "37426", Phase.JOINING_WIFI)
        assertEquals(Outcome("37426", FAIL), started)
        assertEquals(started, DashReport.next(started, "37426", Phase.ERROR))
        assertEquals(Outcome("37426", OK), DashReport.next(started, "37426", Phase.STREAMING))
    }

    /** The map and mirroring modes said MIRRORING before they connected, so by itself it is no picture. */
    @Test fun startingToMirrorIsNotAPicture() {
        val started = DashReport.next(null, "37426", Phase.MIRRORING)
        assertEquals(Outcome("37426", FAIL), started)
        assertEquals(Outcome("37426", OK), DashReport.next(started, "37426", Phase.STREAMING))
        assertEquals(Step.TRY, DashReport.stepOf(Phase.MIRRORING))
    }

    @Test fun aLaterFailureDoesNotUndoAPicture() {
        val ok = Outcome("37426", OK)
        assertEquals(ok, DashReport.next(ok, "37426", Phase.JOINING_WIFI))
    }

    @Test fun anotherBikeStartsAfresh() =
        assertEquals(Outcome("21340", FAIL), DashReport.next(Outcome("37426", OK), "21340", Phase.JOINING_WIFI))

    @Test fun noModelNoOutcome() = assertNull(DashReport.next(null, null, Phase.STREAMING))

    @Test fun whatHappensDuringTheUploadIsNotLost() {
        val fail = Outcome("37426", FAIL)
        val ok = Outcome("37426", OK)
        assertNull(DashReport.afterSent(fail, fail))
        assertEquals(ok, DashReport.afterSent(ok, fail))
    }

    // ── how far it got ───────────────────────────────────────────────────────────────────────────

    /** The values agreed with the iPhone app and the server, in order. */
    @Test fun stepNames() = assertEquals(listOf("none", "qr", "try", "aa", "wifi", "dash", "picture"), Step.entries.map { it.id })

    private fun walk(vararg phases: Phase): Reached? =
        phases.fold(null as Reached?) { r, p -> DashReport.stepOf(p)?.let { DashReport.further(r, "37426", it, own = true) } ?: r }

    @Test fun theFurthestStepStays() {
        assertEquals(Step.TRY, walk(Phase.STARTING_AA, Phase.JOINING_WIFI, Phase.ERROR)?.step)                       // no Android Auto
        assertEquals(Step.AA, walk(Phase.STARTING_AA, Phase.JOINING_WIFI, Phase.AA_VIDEO_LIVE, Phase.STOPPED)?.step)  // no Wi-Fi
        assertEquals(Step.WIFI, walk(Phase.STARTING_AA, Phase.AA_VIDEO_LIVE, Phase.PXC_CONNECTING, Phase.ERROR)?.step)
        assertEquals(Step.PICTURE, walk(Phase.PXC_CONNECTING, Phase.STREAMING, Phase.RECONNECTING, Phase.STARTING_AA)?.step)
    }

    @Test fun stepsOfAnotherDashStartAfresh() {
        val r = Reached("37426", Step.PICTURE, own = true)
        assertEquals(Reached("21340", Step.TRY, own = false), DashReport.further(r, "21340", Step.TRY, own = false))
        assertEquals(Reached(null, Step.TRY, own = true), DashReport.further(r, null, Step.TRY, own = true))
    }

    @Test fun beforeAnyAttemptOnlyTheSavedCodeCounts() {
        assertEquals(Step.NONE, DashReport.stepToSend(null, null, hasCode = false))
        assertEquals(Step.QR, DashReport.stepToSend(null, "37426", hasCode = true))
        assertEquals(Step.QR, DashReport.stepToSend(null, null, hasCode = true))      // a code without a usable model
    }

    @Test fun aStepIsNeverSentNextToAnotherDash() {
        assertEquals(Step.DASH, DashReport.stepToSend(Reached("37426", Step.DASH, true), "37426", hasCode = true))
        assertNull(DashReport.stepToSend(Reached("37426", Step.DASH, true), "21340", hasCode = true))
    }

    @Test fun oneExtraPingAfterTheFirstAttempt() {
        val tried = Reached("37426", Step.TRY, own = true)
        for (last in listOf(null, "none", "qr")) assertTrue("$last", DashReport.extraDue(false, last, tried))
        assertFalse(DashReport.extraDue(true, "qr", tried))          // already used
        assertFalse(DashReport.extraDue(false, "try", tried))        // the server already knows of an attempt
        assertFalse(DashReport.extraDue(false, "none", null))        // nothing tried
    }

    @Test fun anAutoConnectAtHomeDoesNotSpendIt() {
        val auto = DashReport.further(null, "37426", Step.TRY, own = false)
        assertFalse(DashReport.extraDue(false, "qr", auto))
        assertTrue(DashReport.extraDue(false, "qr", DashReport.further(auto, "37426", Step.WIFI, own = true)))
    }

    @Test fun aStepReachedDuringTheUploadIsNotLost() {
        val sent = Reached("37426", Step.WIFI, own = true)
        assertNull(DashReport.afterSent(sent, sent))
        val later = sent.copy(step = Step.PICTURE)
        assertEquals(later, DashReport.afterSent(later, sent))
    }
}
