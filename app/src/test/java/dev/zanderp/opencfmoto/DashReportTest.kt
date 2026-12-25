package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.DashReport.FAIL
import dev.zanderp.opencfmoto.DashReport.OK
import dev.zanderp.opencfmoto.DashReport.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(Outcome("37426", OK), DashReport.next(started, "37426", Phase.MIRRORING))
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
}
