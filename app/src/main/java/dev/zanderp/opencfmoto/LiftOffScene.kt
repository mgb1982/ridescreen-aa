// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import dev.zanderp.opencfmoto.LiftOffPlan.Part
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/** What "Lift-off" says; all of it real, and what is not known is left out. */
internal class LiftOffInfo(
    val name: String, val photo: Bitmap?,
    val checks: List<Pair<String, String>>,
    val riders: List<Rider>, val more: Int,
    val rider: LiftOffPlan.Spot, val groundM: Double?, val route: String?,
    val speedMax: Int, val rpmMax: Int, val speedUnit: String, val nowMs: Long,
    /** The welcome instead of the whole film: how it greets. */
    val hello: String? = null,
    /** Asked again while it is on: it may come in the meantime. */
    val sky: () -> Sky? = { null },
) {
    class Sky(val temp: String, val icon: String, val words: String, val rain: String?)
    class Rider(val name: String, val initials: String, val colour: Int, val photo: Bitmap?)
}

/**
 * Draws "Lift-off" at any moment on any canvas: the dash and the phone show the same film from the same clock. In units of
 * 800×416 (400 wide on a portrait dash), centred. No blur masks: the dash's canvas is hardware drawn, and light is made of layers.
 */
internal class LiftOffScene(private val ctx: Context, private val info: LiftOffInfo, private val globe: LiftOffGlobe?, private val film: LiftOffFilm?, val times: LiftOffPlan.Times) {
    private val black = font(R.font.archivo_black)
    private val semi = font(R.font.archivo_semibold)
    private val mono = font(R.font.share_tech_mono)
    private val sun = LiftOffPlan.sunAt(info.nowMs)
    /** It ends melting into the map and not with a flash: the welcome is seen every day, and at night a white dash dazzles. */
    private val soft = info.hello != null || LiftOffPlan.seen(sun.first, sun.second, info.rider.lat, info.rider.lon).third < 0.05
    private val filmMs: Long get() = times.start(Part.OUT) - times.start(Part.FILM)
    /** The same film, to be painted by another thread. */
    fun twin() = LiftOffScene(ctx, info, globe?.twin(), film, times)
    private val stars = Random(7).let { r -> FloatArray(130 * 3) { r.nextFloat() } }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    private var w = 0f
    private var h = 0f
    private var k = 1f
    private var tall = false
    /** The part of the canvas nothing of the bike's dash covers ends here. */
    private var floor = 0f
    private val cx get() = w / 2
    private val cy get() = if (tall) h * 0.44f else floor * 0.47f

    /** False: nothing left to draw. */
    @Synchronized fun draw(c: Canvas, cw: Int, ch: Int, ms: Long): Boolean {
        w = cw.toFloat(); h = ch.toFloat()
        tall = TallLayout.isTall(cw, ch)
        k = if (tall) w / 400f else minOf(w / 800f, h / 416f)
        floor = AaWindowLayout.visibleBottom(cw, ch).toFloat()
        val at = times.at(ms)
        when (at.part) {
            Part.HELLO -> { c.drawColor(Color.BLACK); hello(c, at.ms) }
            Part.BOOT -> { c.drawColor(Color.BLACK); ground(c, ms, at.share); boot(c, at.ms) }
            Part.CHECK -> { c.drawColor(Color.BLACK); ground(c, ms, 1f); check(c, at.ms, at.length) }
            Part.TEAM -> { c.drawColor(Color.BLACK); ground(c, ms, 1f - at.share * at.share); team(c, at.ms, at.length) }
            Part.GLOBE -> { c.drawColor(Color.BLACK); globe(c, at.share.toDouble()); if (info.hello != null) greeting(c, 1f, LiftOffPlan.ease(at.share / 0.22).toFloat()) }
            Part.FILM -> filmed(c, at.ms, at.length)
            Part.OUT -> if (soft) { c.saveLayerAlpha(0f, 0f, w, h, ((1f - at.share) * 255).toInt()); filmed(c, filmMs - 1, filmMs); c.restore() } else flash(c, 1f - at.share)
            Part.DONE -> return false
        }
        return true
    }

    // ---- the floor of light under the first two parts

    private fun ground(c: Canvas, ms: Long, alpha: Float) {
        val hz = cy + (if (tall) 0.16f * h else 62 * k)
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        fill.alpha = 255; fill.shader = LinearGradient(0f, hz - 90 * k, 0f, h, intArrayOf(0, argb(a * 60 / 255, 20, 110, 170), argb(a * 26 / 255, 10, 50, 90)), floatArrayOf(0f, 0.28f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, hz - 90 * k, w, h, fill)
        fill.shader = null
        for (i in -14..14) {
            line.color = argb((a * (0.34f - abs(i) * 0.016f)).toInt().coerceAtLeast(0), 70, 190, 255); line.strokeWidth = 1.2f * k
            c.drawLine(cx + i * 15 * k, hz, cx + i * 150 * k, h, line)
        }
        val run = (ms % 900) / 900f
        for (i in 0 until 9) {
            val d = (i + run) / 9f
            val y = hz + (h - hz) * d * d
            line.color = argb((a * 0.55f * d).toInt(), 70, 190, 255); line.strokeWidth = (0.8f + 1.6f * d) * k
            c.drawLine(0f, y, w, y, line)
        }
    }

    private fun boot(c: Canvas, ms: Long) {
        val grow = LiftOffPlan.out(ms / 520.0).toFloat()
        val open = LiftOffPlan.out((ms - 480) / 520.0).toFloat()
        val away = ((ms - 1_420) / 280f).coerceIn(0f, 1f)
        val half = grow * w * 0.40f
        val gap = open * 52 * k
        for (side in intArrayOf(-1, 1)) {
            ray(c, cx - half, cx + half, cy + side * gap, 1f - away)
            if (gap == 0f) break
        }
        if (open > 0f) {
            c.save()
            c.clipRect(0f, cy - gap, w, cy + gap)
            pen(black, 62 * k, WHITE, 1f - away)
            text.letterSpacing = 0.02f + 0.5f * (1 - LiftOffPlan.out((ms - 480) / 900.0).toFloat())
            fit(info.name.uppercase(), w * 0.86f)
            middle(c, info.name.uppercase(), cx, cy)
            text.letterSpacing = 0f
            c.restore()
        }
    }

    /** A thread of light, white in the middle and gone at its ends. */
    private fun ray(c: Canvas, x0: Float, x1: Float, y: Float, alpha: Float) {
        if (x1 - x0 < 1f) return
        for ((t, a) in RAYS) {
            fill.alpha = 255; fill.shader = LinearGradient(x0, 0f, x1, 0f, intArrayOf(0, argb((a * alpha * 255).toInt(), 120, 215, 255), argb((a * alpha * 255).toInt(), 255, 250, 235), argb((a * alpha * 255).toInt(), 120, 215, 255), 0), floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(x0, y - t * k, x1, y + t * k, fill)
        }
        fill.shader = null
    }

    // ---- the checks

    private fun check(c: Canvas, ms: Long, length: Long) {
        val come = LiftOffPlan.out(ms / 600.0).toFloat()
        val go = LiftOffPlan.ease((ms - (length - 420)) / 420.0).toFloat()
        val a = come * (1 - go)
        // The needles go to the end and back, as when the key is turned.
        val sweep = when {
            ms < 350 -> 0.0
            ms < 1_500 -> LiftOffPlan.ease((ms - 350) / 1_150.0)
            else -> 1 - LiftOffPlan.ease((ms - 1_560) / 1_100.0)
        }.toFloat()
        val r = (if (tall) 78 else 98) * k
        val gy = if (tall) h * 0.20f else cy - 32 * k
        val gx = if (tall) 96 * k else 136 * k
        gauge(c, gx - (1 - come) * 90 * k, gy, r, sweep, (info.speedMax * sweep).toInt().toString(), info.speedUnit, false, a)
        gauge(c, w - gx + (1 - come) * 90 * k, gy, r, sweep, String.format(java.util.Locale.ROOT, "%.1f", info.rpmMax * sweep / 1000f), "x1000", true, a)
        val by = if (tall) h * 0.43f else gy
        val n = info.checks.size
        val ok = ms - (900 + n * CHECK_STEP)
        // It makes room for the words that fall on it.
        badge(c, cx, by, (if (tall) 84 else 80) * k, ms, a * (1 - 0.82f * (ok / 260f).coerceIn(0f, 1f)))

        // One by one, each with its tick.
        val cols = if (tall) 2 else minOf(3, maxOf(1, n))
        val cw = (if (tall) 184 else 236) * k
        val chh = 46 * k
        val top = if (tall) h * 0.58f else floor - 2 * chh - 16 * k
        info.checks.forEachIndexed { i, (label, value) ->
            val t0 = 700 + i * CHECK_STEP
            val p = LiftOffPlan.out((ms - t0) / 380.0).toFloat()
            if (p <= 0f) return@forEachIndexed
            val row = i / cols
            val inRow = minOf(cols, n - row * cols)
            val x = cx + (i % cols - (inRow - 1) / 2f) * (cw + 8 * k)
            val y = top + row * (chh + 7 * k) + chh / 2 + (1 - p) * 22 * k
            chip(c, x, y, cw, chh, label, value, p * a, ((ms - t0 - 220) / 260f).coerceIn(0f, 1f))
        }
        if (ok > 0) stamp(c, ctx.getString(R.string.lo_ready), cx, by, 54 * k, ok, a)
    }

    private fun gauge(c: Canvas, x: Float, y: Float, r: Float, v: Float, value: String, unit: String, red: Boolean, alpha: Float) {
        val from = 140f; val span = 260f
        box.set(x - r, y - r, x + r, y + r)
        line.strokeWidth = 7 * k; line.strokeCap = Paint.Cap.BUTT
        line.color = argb((alpha * 46).toInt(), 150, 200, 230)
        c.drawArc(box, from, span, false, line)
        if (red) { line.color = argb((alpha * 130).toInt(), 255, 60, 50); c.drawArc(box, from + span * 0.9f, span * 0.1f, false, line) }
        for ((t, a) in GLOW) {
            line.strokeWidth = t * k
            line.color = if (red && v > 0.9f) argb((alpha * a * 255).toInt(), 255, 80, 60) else argb((alpha * a * 255).toInt(), 70, 205, 255)
            c.drawArc(box, from, span * v, false, line)
        }
        for (i in 0..20) {
            val d = Math.toRadians((from + span * i / 20f).toDouble())
            val big = i % 5 == 0
            val on = i / 20f <= v
            line.strokeWidth = (if (big) 2.6f else 1.4f) * k
            line.color = argb((alpha * if (on) 240 else 90).toInt(), 235, 245, 250)
            val i0 = r - (if (big) 21 else 15) * k; val i1 = r - 9 * k
            c.drawLine(x + (cos(d) * i0).toFloat(), y + (sin(d) * i0).toFloat(), x + (cos(d) * i1).toFloat(), y + (sin(d) * i1).toFloat(), line)
        }
        val d = Math.toRadians((from + span * v).toDouble())
        for ((t, a) in NEEDLE) {
            line.strokeWidth = t * k; line.color = argb((alpha * a * 255).toInt(), 255, 190, 80)
            c.drawLine(x + (cos(d) * r * 0.42).toFloat(), y + (sin(d) * r * 0.42).toFloat(), x + (cos(d) * (r + 3 * k)).toFloat(), y + (sin(d) * (r + 3 * k)).toFloat(), line)
        }
        line.strokeCap = Paint.Cap.ROUND
        pen(black, r * 0.46f, WHITE, alpha); middle(c, value, x, y)
        pen(mono, r * 0.19f, MUTED, alpha); middle(c, unit, x, y + r * 0.46f)
    }

    /** The bike's photo between turning rings; without one, the hour. */
    private fun badge(c: Canvas, x: Float, y: Float, r: Float, ms: Long, alpha: Float) {
        fill.alpha = 255; fill.shader = RadialGradient(x, y, r * 1.55f, intArrayOf(argb((alpha * 120).toInt(), 40, 160, 230), 0), floatArrayOf(0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r * 1.55f, fill)
        fill.shader = null
        val p = info.photo
        if (p != null) {
            picture.alpha = (alpha * 255).toInt()
            box.set(x - r, y - r, x + r, y + r)
            c.drawBitmap(p, null, box, picture)
            picture.alpha = 255
        } else {
            pen(black, r * 0.62f, WHITE, alpha)
            middle(c, android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(info.nowMs)).filter { it.isDigit() || it == ':' }, x, y)
        }
        ring(c, x, y, r + 5 * k, ms * 0.05f, 3, 74f, 3.2f, alpha * 0.95f)
        ring(c, x, y, r + 12 * k, -ms * 0.09f, 5, 38f, 2f, alpha * 0.6f)
        ring(c, x, y, r + 19 * k, ms * 0.03f, 36, 3f, 5f, alpha * 0.4f)
    }

    private fun ring(c: Canvas, x: Float, y: Float, r: Float, turn: Float, n: Int, arc: Float, thick: Float, alpha: Float) {
        line.strokeWidth = thick * k; line.strokeCap = Paint.Cap.BUTT
        line.color = argb((alpha * 255).toInt(), 110, 215, 255)
        box.set(x - r, y - r, x + r, y + r)
        for (i in 0 until n) c.drawArc(box, turn + i * 360f / n, arc, false, line)
        line.strokeCap = Paint.Cap.ROUND
    }

    private fun chip(c: Canvas, x: Float, y: Float, cw: Float, chh: Float, label: String, value: String, alpha: Float, tick: Float) {
        box.set(x - cw / 2, y - chh / 2, x + cw / 2, y + chh / 2)
        fill.color = argb((alpha * 205).toInt(), 9, 24, 38)
        c.drawRoundRect(box, 9 * k, 9 * k, fill)
        line.strokeWidth = 1.4f * k; line.color = argb((alpha * 150).toInt(), 80, 190, 240)
        c.drawRoundRect(box, 9 * k, 9 * k, line)
        val left = box.left + 13 * k
        val end = box.right - 38 * k
        pen(mono, 14 * k, MUTED, alpha); fit(label, end - left); c.drawText(label, left, y - 6 * k, text)
        pen(black, 21 * k, WHITE, alpha); fit(value, end - left); c.drawText(value, left, y + 16 * k, text)
        if (tick > 0f) {
            val tx = box.right - 21 * k
            fill.color = argb((alpha * 70).toInt(), 60, 230, 140)
            c.drawCircle(tx, y, 13 * k * LiftOffPlan.land(tick.toDouble()).toFloat().coerceAtLeast(0f), fill)
            line.strokeWidth = 3 * k; line.color = argb((alpha * 255).toInt(), 90, 255, 165)
            val path = Path().apply { moveTo(tx - 6 * k, y); lineTo(tx - 1.5f * k, y + 5 * k); lineTo(tx + 7 * k, y - 5.5f * k) }
            c.save(); c.clipRect(tx - 9 * k, y - 12 * k, tx - 9 * k + 20 * k * tick, y + 12 * k); c.drawPath(path, line); c.restore()
        }
    }

    /** Words that fall into place, with a light that crosses them. */
    private fun stamp(c: Canvas, words: String, x: Float, y: Float, size: Float, ms: Long, alpha: Float) {
        val t = (ms / 340.0).coerceIn(0.0, 1.0)
        val a = alpha * (t * 1.6).coerceIn(0.0, 1.0).toFloat()
        val s = (1 + 0.9 * (1 - LiftOffPlan.land(t))).toFloat()
        val band = 64 * k * (size / (54 * k))
        fill.alpha = 255; fill.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(0, argb((a * 225).toInt(), 4, 10, 18), argb((a * 225).toInt(), 4, 10, 18), 0), floatArrayOf(0f, 0.25f, 0.75f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, y - band * 0.72f, w, y + band * 0.72f, fill)
        fill.shader = null
        ray(c, w * 0.12f, w * 0.88f, y - band * 0.72f, a); ray(c, w * 0.12f, w * 0.88f, y + band * 0.72f, a)
        c.save()
        c.scale(s, s, x, y)
        pen(black, size, GOLD, a); text.letterSpacing = 0.05f; fit(words, w * 0.80f)
        val half = text.measureText(words) / 2
        val lit = x - half + 2 * half * ((ms - 260) / 900f).coerceIn(-0.2f, 1.2f)
        text.shader = LinearGradient(lit - 60 * k, 0f, lit + 60 * k, 0f, intArrayOf(GOLD, Color.WHITE, GOLD), null, Shader.TileMode.CLAMP)
        middle(c, words, x, y)
        text.shader = null; text.letterSpacing = 0f
        c.restore()
    }

    // ---- the group

    private fun team(c: Canvas, ms: Long, length: Long) {
        val a = 1f - LiftOffPlan.ease((ms - (length - 350)) / 350.0).toFloat()
        val list = info.riders
        val cols = if (tall) 3 else minOf(list.size, if (list.size > 5) 4 else 5).coerceAtLeast(1)
        val rows = (list.size + cols - 1) / cols
        val r = (if (rows > 1) 40 else 54) * k
        val stepX = if (tall) w / 3.2f else minOf(170 * k, (w - 60 * k) / cols)
        val stepY = 2 * r + 38 * k
        val y0 = (if (tall) h * 0.42f else cy + 20 * k) - (rows - 1) * stepY / 2
        pen(black, 34 * k, GOLD, a * LiftOffPlan.out(ms / 400.0).toFloat())
        val n = list.size + info.more
        middle(c, ctx.getString(R.string.lo_team, n), cx, y0 - r - 40 * k)
        list.forEachIndexed { i, m ->
            val t = (ms - 200 - i * 150L) / 420.0
            if (t <= 0) return@forEachIndexed
            val row = i / cols
            val inRow = minOf(cols, list.size - row * cols)
            val x = cx + (i % cols - (inRow - 1) / 2f) * stepX
            val y = y0 + row * stepY - ((1 - LiftOffPlan.land(t)) * 160 * k).toFloat()
            val b = a * (t * 1.5).coerceIn(0.0, 1.0).toFloat()
            for ((g, q) in HALOS) { fill.color = alphaOf(m.colour, b * q); c.drawCircle(x, y, r + g * k, fill) }
            fill.color = alphaOf(m.colour, b); c.drawCircle(x, y, r + 3 * k, fill)
            if (m.photo != null) {
                picture.alpha = (b * 255).toInt(); box.set(x - r, y - r, x + r, y + r); c.drawBitmap(m.photo, null, box, picture); picture.alpha = 255
            } else { pen(black, r * 0.8f, WHITE, b); middle(c, m.initials, x, y) }
            pen(semi, 18 * k, WHITE, b); fit(m.name, stepX - 10 * k); middle(c, m.name, x, y + r + 20 * k)
        }
    }

    // ---- the welcome

    private var skyAt = -10_000L
    @Volatile private var skyNow: LiftOffInfo.Sky? = null
    /** Since when the weather is there: it comes in by itself, late or not. */
    private var skyFrom = -1L
    /** What the weather is called in [o], which said it first: this one goes on from there. */
    fun sameSky(o: LiftOffScene) { skyNow = o.skyNow }

    private fun hello(c: Canvas, ms: Long) {
        globe(c, 0.0, helloMs = ms)
        if (ms - skyAt > 500) { skyAt = ms; skyNow = info.sky(); if (skyNow != null && skyFrom < 0) skyFrom = ms }
        greeting(c, LiftOffPlan.out((ms - 350) / 700.0).toFloat(), 0f, if (skyFrom < 0) 0f else LiftOffPlan.out((ms - maxOf(skyFrom, 700L)) / 700.0).toFloat())
    }

    /** Who and what the weather is like, at the sides of the globe (over and under it on a portrait dash); [away] = they leave. */
    private fun greeting(c: Canvas, come: Float, away: Float, comeSky: Float = 1f) {
        val a = come * (1 - away)
        val b = comeSky * (1 - away)
        val out = 70 * k
        val side = if (tall) w - 48 * k else w / 2 - 150 * k - 24 * k
        val name = info.name.uppercase()
        if (a > 0f) {
            val x = if (tall) cx else 24 * k - ((1 - come) + away) * out
            val y = if (tall) h * 0.12f else cy - 8 * k
            pen(semi, 22 * k, GOLD, a); fit(info.hello.orEmpty(), side); put(c, info.hello.orEmpty(), x, y - 34 * k)
            pen(black, 40 * k, WHITE, a)
            // A long name goes in two lines, at a space.
            val cut = if (text.measureText(name) <= side) -1 else name.indices.filter { name[it] == ' ' }.minByOrNull { abs(it - name.length / 2) } ?: -1
            if (cut < 0) { fit(name, side); put(c, name, x, y + 6 * k) }
            else { val (n1, n2) = name.substring(0, cut) to name.substring(cut + 1)
                fit(if (text.measureText(n1) > text.measureText(n2)) n1 else n2, side); put(c, n1, x, y + 6 * k); put(c, n2, x, y + 6 * k + text.textSize * 1.08f) }
        }
        val s = skyNow ?: return
        if (b <= 0f) return
        val x = if (tall) cx else w - 24 * k + ((1 - comeSky) + away) * out
        val y = if (tall) h * 0.80f else cy - 8 * k
        pen(black, 66 * k, WHITE, b); put(c, s.temp, x, y, true)
        val words = "${s.icon} ${s.words}"
        pen(semi, 24 * k, WHITE, b); fit(words, side); put(c, words, x, y + 36 * k, true)
        if (s.rain != null) { pen(semi, 19 * k, GOLD, b); rows(s.rain, side).forEachIndexed { i, r -> put(c, r, x, y + (66 + 24 * i) * k, true) } }
    }

    /** From [x] to the right, or up to [x] when [right]; centred on a portrait dash. */
    private fun put(c: Canvas, s: String, x: Float, y: Float, right: Boolean = false) {
        c.drawText(s, if (tall) x - text.measureText(s) / 2 else if (right) x - text.measureText(s) else x, y, text)
    }

    /** [s] in lines no wider than [max], three at most. */
    private fun rows(s: String, max: Float): List<String> {
        val out = ArrayList<String>()
        for (word in s.split(' ')) {
            val more = if (out.isEmpty()) word else out.last() + " " + word
            if (out.isEmpty() || (text.measureText(more) > max && out.size < 3)) out += word else out[out.size - 1] = more
        }
        return out
    }

    // ---- space

    private fun sky(c: Canvas, drift: Float, alpha: Float) {
        for (i in 0 until stars.size / 3) {
            val deep = 0.3f + 0.7f * stars[i * 3 + 2]
            val x = ((stars[i * 3] + drift * deep * 0.12f) % 1f) * w
            fill.color = argb((alpha * 220 * deep * (0.6f + 0.4f * sin(drift * 40 + i))).toInt().coerceIn(0, 255), 215, 230, 255)
            c.drawCircle(x, stars[i * 3 + 1] * h, (0.5f + 1.1f * deep * deep) * k, fill)
        }
    }

    /** [under] = it only shows through the first pictures of the film, at their zoom: they put their own altitude and place. */
    private fun globe(c: Canvas, t: Double, under: Double? = null, helloMs: Long = -1) {
        val spin = LiftOffPlan.ease(t / 0.86)
        val lat = LiftOffPlan.mix(8.0, info.rider.lat, LiftOffPlan.ease(t / 0.75))
        // Under the greeting it turns slowly by itself, and the fall begins from wherever it has got to.
        val turned = if (info.hello == null) 0.0 else LiftOffPlan.helloTurn(if (helloMs >= 0) helloMs else times.helloMs)
        val lon = info.rider.lon - (LiftOffPlan.SPIN - turned) * (1 - spin)
        val grown = if (helloMs >= 0) LiftOffPlan.out(helloMs / 1_100.0) else if (info.hello != null) 1.0 else LiftOffPlan.out(t / 0.25)
        val small = (if (tall) 120 else 136) * k.toDouble()
        val big = LiftOffPlan.radiusAt(LiftOffPlan.FROM_ZOOM, info.rider.lat) * ch() / MAP_H()
        val near = LiftOffPlan.ease((t - 0.42) / 0.58)
        fun size(t: Double) = (small * (big / small).pow(LiftOffPlan.near(t)) * (0.55 + 0.45 * grown) * 2.0.pow((under ?: LiftOffPlan.FROM_ZOOM) - LiftOffPlan.FROM_ZOOM)).toFloat()
        val r = size(t)
        val x = cx
        // It comes to the middle of the canvas, where the film has it.
        val y = LiftOffPlan.mix(cy.toDouble(), h / 2.0, near).toFloat()
        sky(c, t.toFloat() + turned.toFloat() / 60, (1 - near * 0.8).toFloat())
        for ((g, q) in AIR) {
            fill.alpha = 255; fill.shader = RadialGradient(x, y, r * g, intArrayOf(0, argb((q * 255).toInt(), 60, 160, 255), 0), floatArrayOf(0.985f / g, 1f / g, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r * g, fill)
        }
        fill.shader = null
        val g = globe
        if (g != null) {
            val b = g.draw((w / 2).toInt(), (h / 2).toInt(), x / 2, y / 2, r / 2, lat, lon, sun.first, sun.second)
            // As far as it grows while the shutter is open: see [smeared].
            val to = if (helloMs >= 0 || under != null) 1f else size(t + SHUTTER_MS / LiftOffPlan.GLOBE_MS) / r
            val n = shots(c, (to - 1) * w / 2)
            for (j in 0 until n) {
                val q = 1 + (to - 1) * j / n
                box.set(x - x * q, y - y * q, x + (w - x) * q, y + (h - y) * q)
                picture.alpha = 255 / (j + 1); c.drawBitmap(b, null, box, picture)
            }
            picture.alpha = 255
        } else { fill.color = 0xFF0A2038.toInt(); c.drawCircle(x, y, r, fill) }
        if (under != null || helloMs >= 0) return
        val p = LiftOffPlan.seen(info.rider.lat, info.rider.lon, lat, lon)
        if (p.third > 0.15) beacon(c, x + (p.first * r).toFloat(), y - (p.second * r).toFloat(), t * LiftOffPlan.GLOBE_MS / 1000, 1f, ((p.third - 0.15) * 3).coerceIn(0.0, 1.0).toFloat())
        altimeter(c, LiftOffPlan.altitude(LiftOffPlan.EARTH_M / r, h.toInt()), LiftOffPlan.out((t - if (info.hello != null) 0.2 else 0.0) / 0.2).toFloat())   // once the greeting has gone
    }

    private fun beacon(c: Canvas, x: Float, y: Float, sec: Double, flat: Float, alpha: Float) {
        for (i in 0..2) {
            val t = ((sec * 0.9 + i / 3.0) % 1.0).toFloat()
            line.strokeWidth = (3.4f - 2.4f * t) * k; line.color = argb((alpha * (1 - t) * 230).toInt(), 255, 205, 110)
            val r = (4 + 40 * t) * k
            box.set(x - r, y - r * flat, x + r, y + r * flat); c.drawOval(box, line)
        }
        fill.color = argb((alpha * 255).toInt(), 255, 240, 205); c.drawCircle(x, y, 4 * k, fill)
    }

    // ---- the film

    private fun ch() = h.toDouble()
    /** The film is drawn for the dash; on another canvas it is stretched to its height. */
    @Suppress("FunctionName") private fun MAP_H() = (film?.h ?: h.toInt()).toDouble()

    private fun filmed(c: Canvas, ms: Long, length: Long) {
        c.drawColor(Color.BLACK)
        val f = film
        val x = ms * (f?.fps ?: LiftOffPlan.FPS) / 1000.0
        val i = x.toInt()
        val at = f?.before(i) ?: -1
        val pic = if (at < 0) null else f?.picture(at)
        val words = ms - (length - LiftOffPlan.WORDS_MS)
        if (pic == null || f == null) {
            sky(c, 1f + ms / 9_000f, 1f)
            stamp(c, ctx.getString(R.string.lo_end), cx, cy, 78 * k, ms, 1f)
            return
        }
        val cam = LiftOffPlan.between(f.cams, x)
        val join = (ms / 380f).coerceIn(0f, 1f)
        if (join < 1f) globe(c, 1.0, under = cam.zoom)
        smeared(c, pic, f.cams[at], x, f, join)
        // Walking round the bike the buildings turn, and no picture can be bent into the next: one goes into the other.
        val after = f.cams.getOrNull(at + 1)
        if (join >= 1f && at == i && after != null && cam.tilt > 30 && abs(after.zoom - f.cams[at].zoom) < 0.05 && f.before(at + 1) == at + 1)
            f.picture(at + 1)?.let { put(c, it, after, cam, f, (x - i).toFloat().coerceIn(0f, 1f)) }
        // Darker edges: the eye goes to the middle.
        fill.alpha = 255; fill.shader = RadialGradient(cx, h / 2, maxOf(w, h) * 0.62f, intArrayOf(0, 0, 0xD0000000.toInt()), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, fill); fill.shader = null
        val next = f.cams[minOf(i + 1, f.cams.size - 1)]
        val rush = ((next.zoom - cam.zoom) * f.fps / 3.6).coerceIn(0.0, 1.0).toFloat()
        if (rush > 0.15f) streaks(c, ms, rush)
        if (cam.onRider && cam.zoom > 9) {
            val flat = cos(cam.tilt * PI / 180).toFloat()
            val a = ((cam.zoom - 9) / 3).coerceIn(0.0, 1.0).toFloat()
            beam(c, cx, h / 2, a, flat, ms)
        }
        if (words < 0) altimeter(c, LiftOffPlan.altitude(LiftOffPlan.metresPerPixel(cam.zoom, cam.lat) * f.h / h, h.toInt()), 1f)
        else {
            val under = floor - 74 * k
            fill.alpha = 255; fill.shader = LinearGradient(0f, under - 110 * k, 0f, h, intArrayOf(0, 0xE0000000.toInt()), null, Shader.TileMode.CLAMP)
            c.drawRect(0f, under - 110 * k, w, h, fill); fill.shader = null
            stamp(c, ctx.getString(R.string.lo_end), cx, under - 6 * k, 58 * k, words, 1f)
            val sub = info.route ?: if (info.hello != null) skyNow?.let { "${it.temp} · ${it.icon} ${it.words}" } ?: info.name else info.name
            pen(semi, 24 * k, WHITE, LiftOffPlan.out((words - 500) / 400.0).toFloat()); fit(sub, w * 0.8f)
            middle(c, sub, cx, floor - 13 * k)
        }
        // © of the map, as it asks.
        pen(mono, 10 * k, MUTED, 0.75f); c.drawText("© OpenStreetMap", 8 * k, 14 * k, text)
        val end = (ms - (length - 130)) / 130f
        if (end > 0 && !soft) flash(c, end)
    }

    private val bend = android.graphics.Matrix()

    /** A picture of the film taken from [from], as it looks from [to]: the dash gets something new every time it asks. */
    private fun put(c: Canvas, b: Bitmap, from: LiftOffPlan.Cam, to: LiftOffPlan.Cam, f: LiftOffFilm, alpha: Float) {
        val (size, turn, right, down) = LiftOffPlan.moved(from, to)
        val s = h / f.h
        bend.setTranslate(-b.width / 2f, -b.height / 2f)
        bend.postScale(w / b.width, h / b.height / cos(from.tilt * PI / 180).toFloat())
        bend.postRotate(turn.toFloat())
        bend.postScale(size.toFloat(), size.toFloat() * cos(to.tilt * PI / 180).toFloat())
        bend.postTranslate(w / 2 + right.toFloat() * s, h / 2 + down.toFloat() * s)
        picture.alpha = (alpha * 255).toInt(); c.drawBitmap(b, bend, picture); picture.alpha = 255
    }

    /**
     * What goes by while a camera's shutter is open, as in the cinema: a dash takes 10 to 15 pictures a second, and
     * sharp ones at that pace look like leaps. The faster it goes, the more of them are laid one over another.
     */
    private fun smeared(c: Canvas, b: Bitmap, from: LiftOffPlan.Cam, x: Double, f: LiftOffFilm, alpha: Float) {
        val span = SHUTTER_MS * f.fps / 1000
        val m = LiftOffPlan.moved(LiftOffPlan.between(f.cams, x), LiftOffPlan.between(f.cams, x + span))
        val n = shots(c, ((abs(m[0] - 1) + abs(m[1]) * PI / 180) * w / 2 + hypot(m[2], m[3])).toFloat())
        for (j in 0 until n) put(c, b, from, LiftOffPlan.between(f.cams, x + span * j / n), f, alpha / (j + 1))
    }
    /** Over Android Auto the canvas is drawn by hand, without the graphics chip: fewer there. */
    private fun shots(c: Canvas, px: Float): Int = ceil(abs(px) / (5 * k)).toInt().coerceIn(1, if (c.isHardwareAccelerated) 9 else 4)

    private fun streaks(c: Canvas, ms: Long, rush: Float) {
        for (i in 0 until 46) {
            val a = stars[i * 3] * 2 * PI
            val t = (stars[i * 3 + 1] + ms / 520f * (0.6f + stars[i * 3 + 2])) % 1f
            val r0 = maxOf(w, h) * (0.16f + 0.55f * t * t)
            val r1 = r0 + 90 * k * t * rush
            line.strokeWidth = (0.6f + 1.6f * t) * k; line.color = argb((150 * t * rush).toInt(), 190, 230, 255)
            c.drawLine(cx + (cos(a) * r0).toFloat(), h / 2 + (sin(a) * r0).toFloat(), cx + (cos(a) * r1).toFloat(), h / 2 + (sin(a) * r1).toFloat(), line)
        }
    }

    /** Where the bike is: rings on the ground, a column of light, and its photo over it. */
    private fun beam(c: Canvas, x: Float, y: Float, a: Float, flat: Float, ms: Long) {
        beacon(c, x, y, ms / 1000.0, flat, a)
        val up = (1 - flat) * 170 * k
        if (up < 8 * k) return
        for ((t, q) in BEAM) {
            fill.alpha = 255; fill.shader = LinearGradient(0f, y, 0f, y - up, argb((a * q * 255).toInt(), 255, 214, 130), argb((a * q * 60).toInt(), 255, 214, 130), Shader.TileMode.CLAMP)
            c.drawRect(x - t * k, y - up, x + t * k, y, fill)
        }
        fill.shader = null
        val r = 27 * k
        val py = y - up - r
        fill.color = argb((a * 90).toInt(), 255, 200, 100); c.drawCircle(x, py, r + 8 * k, fill)
        fill.color = argb((a * 255).toInt(), 255, 214, 130); c.drawCircle(x, py, r + 2.5f * k, fill)
        val p = info.photo
        if (p != null) { picture.alpha = (a * 255).toInt(); box.set(x - r, py - r, x + r, py + r); c.drawBitmap(p, null, box, picture); picture.alpha = 255 }
        else { fill.color = argb((a * 255).toInt(), 10, 22, 34); c.drawCircle(x, py, r, fill); pen(black, r, GOLD, a); middle(c, info.name.take(1).uppercase(), x, py) }
    }

    private fun altimeter(c: Canvas, metres: Double, alpha: Float) {
        val ground = info.groundM ?: 0.0
        val m = if (metres < 900) LiftOffPlan.mix(ground, metres + ground, ((metres - 380) / 520).coerceIn(0.0, 1.0)) else metres + ground
        val (v, km) = LiftOffPlan.altitudeParts(m)
        val feet = Fmt.imperial(ctx)
        val s = when {
            feet && km -> String.format(java.util.Locale.getDefault(), if (v * 0.6214 < 10) "%.1f mi" else "%,.0f mi", v * 0.6214)
            feet -> String.format(java.util.Locale.getDefault(), "%,.0f ft", v * 3.2808)
            km -> String.format(java.util.Locale.getDefault(), if (v < 10) "%.1f km" else "%,.0f km", v)
            else -> String.format(java.util.Locale.getDefault(), "%.0f m", v)
        }
        val x = 24 * k
        val y = floor - 22 * k
        fill.alpha = 255; fill.shader = LinearGradient(0f, 0f, 270 * k, 0f, argb((alpha * 170).toInt(), 0, 6, 12), 0, Shader.TileMode.CLAMP)
        c.drawRect(0f, y - 58 * k, 270 * k, y + 13 * k, fill); fill.shader = null
        fill.color = alphaOf(GOLD, alpha); c.drawRect(x - 10 * k, y - 48 * k, x - 6 * k, y + 2 * k, fill)
        pen(mono, 15 * k, MUTED, alpha); c.drawText(ctx.getString(R.string.lo_altitude), x, y - 36 * k, text)
        pen(black, 34 * k, WHITE, alpha); c.drawText(s, x, y, text)
    }

    private fun flash(c: Canvas, a: Float) { c.drawColor(argb((a.coerceIn(0f, 1f) * 255).toInt(), 255, 247, 228)) }

    // ---- tools

    private fun font(id: Int): Typeface = try { ResourcesCompat.getFont(ctx, id) } catch (_: Exception) { null } ?: Typeface.DEFAULT_BOLD
    private fun pen(face: Typeface, size: Float, color: Int, alpha: Float) {
        text.typeface = face; text.textSize = size; text.textScaleX = 1f; text.color = alphaOf(color, alpha); text.shader = null
    }
    private fun fit(s: String, max: Float) { val m = text.measureText(s); if (m > max && m > 0) text.textSize *= max / m }
    private fun middle(c: Canvas, s: String, x: Float, y: Float) {
        c.drawText(s, x - text.measureText(s) / 2, y - (text.ascent() + text.descent()) / 2, text)
    }
    private fun argb(a: Int, r: Int, g: Int, b: Int) = Color.argb(a.coerceIn(0, 255), r, g, b)
    private fun alphaOf(color: Int, a: Float) = (color and 0xFFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

    companion object {
        /** Half of the time between two pictures of a dash: what cinema cameras do. */
        const val SHUTTER_MS = 36.0
        /** From one check to the next. */
        const val CHECK_STEP = 420L
        const val MAX_CHECKS = 6
        private const val WHITE = 0xFFF4F8FB.toInt()
        private const val MUTED = 0xFF9DB6C6.toInt()
        private const val GOLD = 0xFFFFC861.toInt()
        private val RAYS = arrayOf(9f to 0.10f, 4.5f to 0.22f, 1.3f to 1f)
        private val GLOW = arrayOf(20f to 0.10f, 13f to 0.20f, 7f to 1f)
        private val NEEDLE = arrayOf(11f to 0.18f, 6f to 0.35f, 2.6f to 1f)
        private val HALOS = arrayOf(22f to 0.12f, 12f to 0.22f)
        private val AIR = arrayOf(1.22f to 0.30f, 1.07f to 0.55f)
        private val BEAM = arrayOf(11f to 0.14f, 5f to 0.30f, 1.5f to 0.95f)
    }
}
