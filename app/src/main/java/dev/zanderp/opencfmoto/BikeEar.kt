// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Hears [BikeBox] through the adapter that is reading the engine. An ELM327 does one thing at a time: while it listens it
 * asks for nothing, and the needles stand still. But the six values come back every ten seconds, a second apart from each
 * other and always at the same moment. So it looks for one of them in short goes, and from then on it only listens when
 * the next one is due, for about half a second. It never listens for so long that the engine's readings get old
 * (5 s, [ObdLive.engineRunning]): what refuses to lock a bike with its engine running depends on them.
 *
 * Nothing is sent to the bike: only commands that stay in the adapter ([ALLOWED]). No Android here, so it is unit tested.
 */
internal class BikeEar(
    private val port: Port,
    private val now: () -> Long,
    private val busy: () -> Boolean,
    private val log: (String) -> Unit,
    start: BikeBox = BikeBox(),
    /** False: only the module with the tyres, never [glance]. */
    private val glances: Boolean = true,
    /** With what has just been heard, and when it began. */
    private val onGlance: (BikeBox, Long) -> Unit = { _, _ -> },
    private val onBox: (BikeBox) -> Unit,
) {
    /** The adapter: one command, or its monitor for up to [ms], each line to [onLine] until it says true (heard enough). */
    interface Port {
        fun at(c: String): String
        /** False: this adapter can't monitor. */
        fun monitor(ms: Long, busy: () -> Boolean, onLine: (String) -> Boolean): Boolean
    }

    /** False: this bike or this adapter doesn't give them; nothing more is tried on this connection. */
    var alive = true
        private set
    private var box = start
    private var period = PERIOD_MS.toDouble()
    private var anchor: Long? = null              // when value 6 was last due; null: not found yet
    private var searches = 0
    private var searchAt = now()
    private var wordHeard = false
    private var whole = true                      // the first time, all of them in one go
    private var step = 0
    private var misses = 0
    private var listenedAt = Long.MIN_VALUE / 2
    private var strangers = 0
    private var deaf = 0
    val isGlancing: Boolean get() = glances && deaf < 6
    private var turn = 0

    /** How long until [listen] has to be called; 0: now. [roundMs]: what a round of the engine's values takes. */
    fun msToWindow(roundMs: Long): Long = when {
        !alive -> Long.MAX_VALUE
        anchor == null -> (searchAt - now()).coerceAtLeast(0)
        else -> (due(first()) - EARLY_MS - roundMs.coerceIn(0, 600) - now()).coerceAtLeast(0)
    }

    /** One go: looking for any of the values, or hearing the next one in turn. */
    fun listen() {
        if (!alive) return
        if (anchor == null) search() else hearNext()
        listenedAt = now()
        if (strangers > 5) { alive = false; log("the adapter doesn't choose what it hears: not listening to the bike") }
    }

    /**
     * Any of the six will do. Each go falls [SEARCH_MS] later in the round than the one before, so four of them cover it.
     * The module says something every second whatever happens: without a word in the first go, there is no such module.
     */
    private fun search() {
        val from = now()
        val ok = open { port.monitor(SEARCH_MS, busy) { line -> hear(line) != null || strangers > 5 } }
        when {
            !ok -> { alive = false; log("the adapter can't listen to the bike") }
            busy() || anchor != null -> Unit
            !wordHeard -> { alive = false; log("no tyre or km data on this bike") }
        }
        searches++
        searchAt = from + if (searches % ROUND_OF_SEARCHES == 0) REST_MS else PERIOD_MS + SEARCH_MS - OVERLAP_MS
        if (alive && anchor == null && searches == ROUND_OF_SEARCHES) log("the module with the tyres is there, but says none of its values")
    }

    private fun hearNext() {
        val n = first()
        val at = due(n)
        // The moment went by while the engine was being asked: next round.
        if (at - now() > EARLY_MS + 1_000) return
        val last = if (whole) WHOLE.last() else n
        val until = at + after(n, last) + LATE_MS * (misses + 1)
        val got = HashSet<Int>()
        val ok = open {
            port.monitor(until - now(), busy) { line -> hear(line)?.let { got += it }; last in got || strangers > 5 }
                .also { if (it && got.isNotEmpty() && strangers <= 5 && !busy()) glance() }
        }
        if (!ok) { alive = false; log("the adapter stopped listening to the bike"); return }
        if (got.isEmpty()) {
            if (busy()) return
            if (++misses >= LOST) { anchor = null; misses = 0; searches = 0; searchAt = now(); log("bike data: not where it was · looking for it again") }
            return
        }
        misses = 0
        if (whole) { whole = false; log("bike data · ${box.rawText()}") } else step++
    }

    /**
     * Inside [open], with the adapter set to hear: one frame of each thing the engine and the brakes say all the time. The wheels
     * every round and one of the other groups. [CLOSE] comes next. An adapter that gives none is not insisted on.
     *
     * One at a time: with more than one of the fast ones let through, Manel's adapter chokes without a word. With everything from
     * 100 to 13F it gave something 2 times out of 25; with 128 to 12F, 6 out of 115, and with 110 and 111, 4 out of 20; with a
     * single one, 111 out of 116 (27 and 28 Dec 2026). Another of the same model, on another 125X, 245 out of 249: why, not known.
     */
    private fun glance() {
        if (!glances || deaf >= 6) return
        val since = now()
        val heard = HashSet<Int>()
        glance(WHEELS, heard)
        if (!busy()) glance(GLANCES[turn++ % GLANCES.size], heard)
        if (heard.isEmpty()) { if (++deaf == 6) log("bike data: nothing from the engine's own frames"); return }
        deaf = 0
        onBox(box); onGlance(box, since)
    }

    private fun glance(group: Triple<String, String, Set<Int>>, heard: MutableSet<Int>) {
        val (mask, filter, wanted) = group
        port.at("ATCM$mask"); port.at("ATCF$filter")
        port.monitor(GLANCE_MS, busy) { line ->
            val id = if (line.length == 19) line.take(3).toIntOrNull(16) else null
            if (id != null && id in wanted) {
                val was = box
                box = box.with(now(), id, line.drop(3))
                if (box !== was) heard += id
            }
            heard.containsAll(wanted)
        }
    }

    private fun first(): Int = if (whole) WHOLE.first() else TURNS[step % TURNS.size]

    private fun after(a: Int, b: Int): Long = Math.floorMod(OFFSET.getValue(b) - OFFSET.getValue(a), PERIOD_MS)

    /** When [n] is next due: not so soon that there is no time to get ready, nor twice in the same round. */
    private fun due(n: Int): Long {
        val from = maxOf(now() + READY_MS, if (whole) 0L else listenedAt + APART_MS)
        val first = (anchor ?: now()) + OFFSET.getValue(n)
        return first + Math.round(Math.ceil((from - first) / period) * period)
    }

    /** A line of the monitor: the value it brings, if any. Every one heard says again when all the others are due. */
    private fun hear(line: String): Int? {
        if (line.length !in 3..19 || !line.all { it in '0'..'9' || it in 'A'..'F' }) return null
        val id = line.take(3).toInt(16)
        if (id != BikeBox.ANSWERS) { strangers++; return null }
        wordHeard = true
        val data = line.drop(3)
        val n = BikeBox.valueIn(id, data) ?: return null
        val t = now()
        val was = box.rawOf(n)
        box = box.with(t, id, data)
        if (!whole && box.rawOf(n) != was) log("bike data $n: ${box.rawOf(n)?.joinToString(" ")}")
        val a = t - OFFSET.getValue(n)
        anchor?.let { old ->
            val rounds = Math.round((a - old) / period)
            val measured = if (rounds >= 1) (a - old).toDouble() / rounds else 0.0
            if (measured in PERIOD_MS * 0.98..PERIOD_MS * 1.02) period = period * 0.7 + measured * 0.3
        }
        anchor = a
        onBox(box)
        return n
    }

    /** The adapter set to hear only that module, [body], and back to how the engine's questions need it. */
    private fun open(body: () -> Boolean): Boolean {
        try {
            for (c in OPEN) port.at(c)
            return body()
        } finally {
            for (c in CLOSE) port.at(c)
        }
    }

    companion object {
        val ALLOWED = Regex("^(ATH[01]|ATCAF[01]|ATCSM1|ATCM(7F[F8]|29F)|ATCF461|ATCF7E8|ATCF001|ATMA|ATCF(12A|12C|212|222|101|110|111|118))$")
        /** Identifiers shown, bytes as they are, without a word on the bus, and only 0x461. */
        val OPEN = listOf("ATH1", "ATCAF0", "ATCSM1", "ATCM7FF", "ATCF461")
        /** The engine answers from 0x7E8 to 0x7EF. */
        val CLOSE = listOf("ATCF7E8", "ATCM7F8", "ATCAF1", "ATH0")

        const val PERIOD_MS = 10_000L
        /** When each value comes after 6: 5, 6, 1, 2, 3 and 4 follow one another, and then four silent seconds. */
        private val OFFSET = mapOf(5 to -1_000L, 6 to 0L, 1 to 1_000L, 2 to 2_000L, 3 to 3_000L, 4 to 4_000L)
        /** The first time, these four in one go: with 3 and 4 too, the engine's readings would get old. */
        private val WHOLE = listOf(5, 6, 1, 2)
        /** Then the tyres every other round, and the rest in between. */
        private val TURNS = listOf(6, 3, 6, 4, 6, 5, 6, 1, 6, 2)

        /** Mask, filter and what is wanted of all that passes: only that one, see [glance]. */
        private fun only(id: Int) = Triple("7FF", "%03X".format(id), setOf(id))
        private val GLANCES = listOf(0x212, 0x101, 0x118, 0x12A, 0x212, 0x110, 0x222, 0x111).map(::only)
        private val WHEELS = only(0x12C)
        const val GLANCE_MS = 300L
        /** The same for [BikeFast], which already hears 101: the wheels every other time. */
        internal val LOOKS = GLANCES.filter { 0x101 !in it.third }.distinct().flatMap { listOf(WHEELS, it) }

        const val SEARCH_MS = 2_600L
        private const val OVERLAP_MS = 100L
        private const val ROUND_OF_SEARCHES = 5
        private const val REST_MS = 180_000L
        private const val EARLY_MS = 350L          // setting the adapter up included
        private const val LATE_MS = 400L
        private const val READY_MS = 250L
        private const val APART_MS = 5_000L
        private const val LOST = 3
    }
}
