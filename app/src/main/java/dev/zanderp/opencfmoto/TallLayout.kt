// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * 3.2 · layout of the on-dash dashboards on a portrait dash (480×736, 592×752…). Pure Kotlin, unit tested.
 *
 * The designs were made for 800×416; centred on a portrait dash they came out as a small band with most of the
 * screen empty. Here every design is a list of rows of pieces (a dial, a bar, the big speed), each with its natural
 * size in a space [W] units wide. [solve] scales the pieces by one factor so that they fill the height (a row that
 * reaches the full width stops growing), and leaves the rest to the telemetry cards and the gaps.
 *
 * The threshold and the 400-unit space are shared with the iPhone app, so both look the same on the same bike.
 */
internal object TallLayout {
    /** Width of the portrait space; its height is [height]. */
    const val W = 400f
    private const val TALL_RATIO = 1.15f

    /** Free strip at the top: the shift lights and the "no OBD" notice. */
    const val TOP = 26f
    const val BOTTOM = 10f
    const val SIDE = 10f
    private const val GAP = 10f
    private const val CARD_GAP = 8f
    /** Biggest enlargement of a piece over its natural size. */
    private const val MAX_SCALE = 1.5f
    const val CARD_MIN = 46f
    const val CARD_MAX = 72f

    fun isTall(w: Int, h: Int): Boolean = w > 0 && h >= w * TALL_RATIO

    /** Height in units of a [w]×[h] canvas. */
    fun height(w: Int, h: Int): Float = W * h / w

    /** Scale of menus and full-screen notices: 416 units of height, or 494 of width on a narrow dash. */
    fun noticeScale(w: Int, h: Int): Float = minOf(h / 416f, w / 494f)

    /** Natural size of a piece. */
    data class Size(val w: Float, val h: Float)

    /** Top-left corner and scale of a piece. */
    data class Spot(val x: Float, val y: Float, val k: Float)

    data class Result(val rows: List<List<Spot>>, val cards: List<DashLayout.Box>)

    /** Places [rows] from top to bottom, then [cards] cards, in a space [height] units high. */
    fun solve(rows: List<List<Size>>, cards: Int, height: Float, bottom: Float = BOTTOM): Result {
        val used = rows.filter { it.isNotEmpty() }
        val cardRows = (cards + 1) / 2
        val cardsMin = if (cards == 0) 0f else cardRows * CARD_MIN + (cardRows - 1) * CARD_GAP
        val blocks = used.size + if (cards > 0) 1 else 0
        if (blocks == 0) return Result(rows.map { emptyList() }, emptyList())
        val room = height - TOP - bottom - GAP * (blocks - 1) - cardsMin
        val inner = W - 2 * SIDE
        fun rowW(r: List<Size>) = r.sumOf { it.w.toDouble() }.toFloat()
        fun rowScale(r: List<Size>, k: Float) = minOf(k, (inner - GAP * (r.size - 1)) / rowW(r))
        fun total(k: Float) = used.sumOf { r -> (r.maxOf { it.h } * rowScale(r, k)).toDouble() }.toFloat()
        // The biggest common factor that fits; the total only grows with it, so halving finds it.
        var k = .1f
        var hi = MAX_SCALE
        if (total(hi) <= room) k = hi else repeat(24) { val mid = (k + hi) / 2f; if (total(mid) <= room) k = mid else hi = mid }
        // What the pieces leave free: first taller cards, then wider gaps.
        var spare = (room - total(k)).coerceAtLeast(0f)
        val cardsExtra = minOf(spare, cardRows * (CARD_MAX - CARD_MIN))
        spare -= cardsExtra
        val pad = spare / (blocks + 1)
        var y = TOP + pad
        val out = rows.map { r ->
            if (r.isEmpty()) return@map emptyList()
            val kr = rowScale(r, k)
            val rowH = r.maxOf { it.h } * kr
            // Even gaps, but never less than GAP between two pieces: the outer margins give way first.
            val between = maxOf((inner - rowW(r) * kr) / (r.size + 1), GAP)
            var x = (W - rowW(r) * kr - between * (r.size - 1)) / 2f
            val spots = r.map { s -> Spot(x, y + (rowH - s.h * kr) / 2f, kr).also { x += s.w * kr + between } }
            y += rowH + GAP + pad
            spots
        }
        val area = DashLayout.Area(
            left = SIDE, top = y, right = W - SIDE, bottom = y + cardsMin + cardsExtra,
            stepX = Float.MAX_VALUE, stepBottom = Float.MAX_VALUE, gapX = CARD_GAP, gapY = CARD_GAP, maxH = CARD_MAX,
        )
        return Result(out, DashLayout.cards(area, cards))
    }
}
