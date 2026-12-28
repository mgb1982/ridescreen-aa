// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Revs and speed by listening alone. The engine of a Zontes 125X says both in one message (0x101), with the coolant, some
 * hundred times a second (ride of 28 Dec 2026, up to 52 km/h); asked for one by one they come five or six times. With the
 * filter of [OPEN] the adapter lets that message and the module with the tyres ([BikeBox.ANSWERS]) through and nothing else
 * known of that bus, so in one stretch it hears everything and [BikeEar] is not needed.
 *
 * Other bikes put other things in 0x101 (a 368G counts the revs another way), so nothing is taken for good because of the
 * model: the engine is still asked after every stretch, and what was heard counts only while it agrees with the answer. What
 * refuses to lock a bike with its engine running reads the same revs.
 *
 * Nothing is sent to the bike, only commands that stay in the adapter. No Android here, so it is unit tested.
 */
internal class BikeFast(
    private val port: BikeEar.Port,
    private val now: () -> Long,
    private val busy: () -> Boolean,
    private val log: (String) -> Unit,
    /** What the bike's modules have said, as in [BikeEar]. */
    private val box: () -> BikeBox,
    private val onBox: (BikeBox) -> Unit,
    /** Only what can be believed: no speed while it has not been seen to agree. */
    private val onEngine: (Heard) -> Unit,
) {
    /** [kmh] null: not to be trusted yet. */
    class Heard(val rpm: Double, val kmh: Double?, val throttleRaw: Double?, val atMs: Long)

    /** False: not on this bike or this adapter; [BikeEar] takes over. */
    var alive = true
        private set
    private var rpmYes = 0
    private var rpmNo = 0
    private var kmhYes = 0
    private var kmhNo = 0
    private var deaf = 0
    private var tries = 0
    private var last: Frame? = null
    private var handedAt = Long.MIN_VALUE / 2
    private val throttle = ThrottleFit()
    private var heard = 0
    private var stretches = 0
    private var turn = 0

    /** The revs are believed: [listen] goes on for a whole stretch. */
    val trusted: Boolean get() = rpmYes >= PROOFS
    val speedTrusted: Boolean get() = kmhYes >= PROOFS
    /** Shorter while the throttle is still asked for: it would stand still for the whole stretch. */
    private val stretchMs: Long get() = if (!trusted) PROOF_MS else if (throttle.ready) STRETCH_MS else SHORT_MS

    /** One stretch. A short one while it is still being compared with the engine's answers. */
    fun listen() {
        if (!alive) return
        val from = now()
        val until = from + stretchMs
        var spoke = from
        last = null
        var n = 0
        val ok: Boolean
        try {
            // The look at the rest comes first: between the last message heard and the answer it is compared with, as little as can be.
            for (c in OPEN.take(3)) port.at(c)
            if (trusted) glance()
            for (c in OPEN.drop(3)) port.at(c)
            spoke = now()
            ok = port.monitor(until - now(), { busy() || now() - spoke > SILENCE_MS }) { line ->
                val id = if (line.length in 4..19) line.take(3).toIntOrNull(16) else null
                if (id == ENGINE) spoke = now()
                if (id == BikeBox.ANSWERS) box().let { was -> was.with(now(), id, line.drop(3)).let { if (it !== was) onBox(it) } }
                val f = if (id == ENGINE) frame(line.drop(3), now()) else null
                if (f != null) {
                    // Its coolant goes with the rest of the bike's data: once a stretch is plenty.
                    if (n++ == 0) box().let { was -> was.with(f.atMs, ENGINE, line.drop(3)).let { if (it !== was) onBox(it) } }
                    last = f; hand(f)
                }
                // Moving, and its speed not proven yet: the engine is asked instead of leaving the old one there.
                f != null && ((!trusted && n >= 3) || (trusted && !speedTrusted && f.kmh > 0 && now() - from > PROOF_MS))
            }
        } finally {
            for (c in BikeEar.CLOSE) port.at(c)
        }
        heard += n
        if (busy()) { last = null; return }
        when {
            !ok -> { alive = false; log("fast: the adapter can't listen") }
            n > 0 -> { deaf = 0; stretches++ }
            ++deaf >= DEAF -> { alive = false; log("fast: nothing from the engine by itself · asking for everything, as before") }
        }
    }

    /** What the engine answered just after [listen]: does it say the same? */
    fun compare(rpm: Double?, kmh: Double?, throttleRaw: Double?) {
        val f = last ?: return
        last = null
        if (!alive || rpm == null) return
        if (rpm >= RUNNING || f.rpm >= RUNNING) {
            tries++
            if (Math.abs(f.rpm - rpm) <= maxOf(RPM_MARGIN, rpm * 0.15)) { rpmYes++; rpmNo = 0; if (rpmYes == PROOFS) log("fast: revs heard ${f.rpm.toInt()}, answered ${rpm.toInt()} · listening from now on") }
            else {
                rpmNo++
                // One may only be a hard pull between the two; two, or one saying stopped and the other running, are not
                // believed until they agree again.
                if (rpmNo >= 2 || (rpm >= RUNNING) != (f.rpm >= RUNNING)) rpmYes = 0
            }
            if (rpmNo >= GIVE_UP) { alive = false; log("fast: revs heard ${f.rpm.toInt()}, answered ${rpm.toInt()} · not the same thing on this bike"); return }
        }
        // Two zeros prove nothing.
        if (kmh != null && maxOf(kmh, f.kmh) >= MOVING) {
            if (Math.abs(f.kmh - kmh) <= KMH_MARGIN) { kmhYes++; kmhNo = 0; if (kmhYes == PROOFS) log("fast: speed heard ${f.kmh.toInt()}, answered ${kmh.toInt()} · that one too") }
            else if (++kmhNo >= 2) kmhYes = 0
            if (kmhNo >= GIVE_UP) { alive = false; log("fast: speed heard ${f.kmh.toInt()}, answered ${kmh.toInt()} · not the same thing on this bike"); return }
        }
        if (throttleRaw != null && throttle.add(f.gas, throttleRaw)) log("fast: throttle · ${throttle.text()}")
        if (trusted) tries = 0
        if (!trusted && tries >= MAX_TRIES) { alive = false; log("fast: never sure of the revs heard · asking for them, as before") }
    }

    /** For the log: how much was heard since the last time. */
    fun take(): String = "fast: $heard messages in $stretches stretches".also { heard = 0; stretches = 0 }

    private fun hand(f: Frame) {
        if (!trusted || f.atMs - handedAt < EVERY_MS) return
        handedAt = f.atMs
        // Standing still it is 0 in both, so it is said before being proven; anything else waits.
        onEngine(Heard(f.rpm, f.kmh.takeIf { speedTrusted }, throttle.of(f.gas), f.atMs))
    }

    /** One message of each other thing worth a look, a group each time. */
    private fun glance() {
        val (mask, filter, wanted) = BikeEar.LOOKS[turn++ % BikeEar.LOOKS.size]
        port.at("ATCM$mask"); port.at("ATCF$filter")
        val got = HashSet<Int>()
        port.monitor(GLANCE_MS, busy) { line ->
            val id = if (line.length == 19) line.take(3).toIntOrNull(16) else null
            if (id != null && id in wanted) { val was = box(); val b = was.with(now(), id, line.drop(3)); if (b !== was) { got += id; onBox(b) } }
            got.containsAll(wanted)
        }
    }

    internal class Frame(val rpm: Double, val kmh: Double, val gas: Int, val atMs: Long)

    /**
     * The throttle the engine answers (PID 45) against the fourth byte of the message, whose unit nobody has told: a line
     * through the pairs seen, used only once it goes through all of them.
     */
    internal class ThrottleFit {
        private val pairs = ArrayDeque<Pair<Int, Double>>()
        private var a = 0.0; private var b = 0.0; private var error = Double.MAX_VALUE
        private var said = false
        val ready: Boolean get() = error <= MAX_ERROR
        /** True the first time it can be used. */
        fun add(gas: Int, raw: Double): Boolean {
            pairs.addLast(gas to raw); if (pairs.size > 40) pairs.removeFirst()
            val n = pairs.size
            if (n < 8 || pairs.maxOf { it.first } - pairs.minOf { it.first } < 8) { error = Double.MAX_VALUE; return false }
            val mx = pairs.sumOf { it.first } / n.toDouble(); val my = pairs.sumOf { it.second } / n
            val sxx = pairs.sumOf { (it.first - mx) * (it.first - mx) }
            b = pairs.sumOf { (it.first - mx) * (it.second - my) } / sxx; a = my - b * mx
            error = Math.sqrt(pairs.sumOf { val e = it.second - (a + b * it.first); e * e } / n)
            return (ready && !said).also { if (it) said = true }
        }
        fun of(gas: Int): Double? = if (ready) (a + b * gas).coerceIn(0.0, 100.0) else null
        fun text() = String.format(java.util.Locale.US, "%.2f + %.2f x, off by %.1f", a, b, error)
        private companion object { const val MAX_ERROR = 2.0 }
    }

    companion object {
        const val ENGINE = 0x101
        /** Of the ids known on this bus only 101 and 461 fit: the four bits that tell them apart are not looked at. */
        val OPEN = listOf("ATH1", "ATCAF0", "ATCSM1", "ATCM29F", "ATCF001")
        fun passes(id: Int): Boolean = (id and 0x29F) == 0x001

        const val STRETCH_MS = 3_500L
        const val SHORT_MS = 1_200L
        const val PROOF_MS = 300L
        const val GLANCE_MS = 150L
        private const val SILENCE_MS = 500L
        private const val EVERY_MS = 40L
        private const val PROOFS = 3
        private const val GIVE_UP = 5
        private const val DEAF = 3
        private const val MAX_TRIES = 40
        private const val RUNNING = 400.0
        private const val RPM_MARGIN = 250.0
        private const val MOVING = 8.0
        private const val KMH_MARGIN = 3.0

        fun frame(data: String, atMs: Long): Frame? {
            if (data.length != 16) return null
            val d = data.chunked(2).map { it.toIntOrNull(16) ?: return null }
            return Frame(((d[0] shl 8) or d[1]) / 4.0, d[2].toDouble(), d[3], atMs)
        }
    }
}
