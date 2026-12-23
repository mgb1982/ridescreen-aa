package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.TelemetryQueueRules.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryQueueRulesTest {
    @Test fun successIsSent() { assertEquals(Outcome.SENT, TelemetryQueueRules.classify(200)); assertEquals(Outcome.SENT, TelemetryQueueRules.classify(204)) }
    @Test fun rejectedItemsAreDropped() { for (c in listOf(400, 401, 403, 404, 413, 422)) assertEquals(c.toString(), Outcome.DROP, TelemetryQueueRules.classify(c)) }
    @Test fun transientFailuresStay() { for (c in listOf(null, 408, 429, 500, 502, 503)) assertEquals(c.toString(), Outcome.KEEP, TelemetryQueueRules.classify(c)) }
    @Test fun oldItemsExpire() {
        val now = 100L * 24 * 60 * 60 * 1000
        assertTrue(TelemetryQueueRules.isExpired(now - TelemetryQueueRules.MAX_AGE_MS - 1, now))
        assertFalse(TelemetryQueueRules.isExpired(now - 1000, now))
        assertFalse(TelemetryQueueRules.isExpired(0L, now))
    }
}
