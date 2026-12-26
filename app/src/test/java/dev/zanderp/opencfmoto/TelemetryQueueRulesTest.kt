package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.TelemetryQueueRules.Outcome
import org.json.JSONArray
import org.json.JSONObject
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

    private fun queue(vararg types: String) = JSONArray(types.mapIndexed { i, t -> JSONObject().put("type", t).put("ts", i) })
    private fun JSONArray.told() = (0 until length()).map { getJSONObject(it).getString("type") + getJSONObject(it).getInt("ts") }

    @Test fun aNewPingTakesThePlaceOfTheOnesWaiting() {
        assertEquals(listOf("error1", "crash3"), TelemetryQueueRules.withoutPings(queue("ping", "error", "ping", "crash", "ping")).told())
        assertEquals(emptyList<String>(), TelemetryQueueRules.withoutPings(queue("ping", "ping")).told())
        assertEquals(emptyList<String>(), TelemetryQueueRules.withoutPings(JSONArray()).told())
    }

    @Test fun whatHasBeenAnsweredLeavesTheQueue() {
        val q = queue("error", "ping", "crash")
        assertEquals(listOf("error0", "ping1", "crash2"), TelemetryQueueRules.from(q, 0).told())
        assertEquals(listOf("ping1", "crash2"), TelemetryQueueRules.from(q, 1).told())
        assertEquals(emptyList<String>(), TelemetryQueueRules.from(q, 3).told())
    }
}
