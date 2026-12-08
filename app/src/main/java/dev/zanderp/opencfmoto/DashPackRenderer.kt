// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws a [DashPack] in the 800×416 design space, in the same two passes as [DashboardRenderer] (which
 * calls it, already scaled): [draw] with `still = true` builds the cached layer (pictures, fixed text, gauge
 * tracks, unlit lamps), with `still = false` the live values on top. Only called under the renderer's lock.
 */
internal object DashPackRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val matrix = Matrix()
    private val fonts = HashMap<String, Typeface>()

    /** The bike's full scale for gauges that follow it ([DashPack.Scale]); set by [draw]. */
    private var speedMax = 240
    private var rpmMax = 14_000
    private fun top(l: DashPack.Layer, own: Double) = DashPack.maxOf(own, l.scale, speedMax, rpmMax)

    fun draw(
        ctx: Context, c: Canvas, inst: DashPackStore.Installed, d: DashboardMode.Data, day: Boolean, still: Boolean,
        speedMax: Int = 240, rpmMax: Int = 14_000,
    ) {
        this.speedMax = speedMax
        this.rpmMax = rpmMax
        for (layer in inst.pack.layers(day)) {
            val turn = layer.turn
            if (turn != null) { c.save(); c.rotate(turn.deg, turn.x, turn.y) }
            try {
                when (layer) {
                    is DashPack.Layer.Image -> if (still) image(c, inst, layer)
                    is DashPack.Layer.Text -> if (still != layer.live) text(ctx, c, layer, d)
                    is DashPack.Layer.Arc -> arc(c, layer, d, still)
                    is DashPack.Layer.Bar -> bar(c, inst, layer, d, still)
                    is DashPack.Layer.Needle -> if (!still) needle(c, inst, layer, d)
                    is DashPack.Layer.Lamps -> lamps(c, inst, layer, d, still)
                    is DashPack.Layer.Ticks -> if (still) ticks(ctx, c, layer)
                    // The picture itself is put there by the compositor (AaWindowLayout.packScreen); here only its ground.
                    is DashPack.Layer.Screen -> if (still) { reset(); paint.color = layer.color; c.drawRect(layer.x, layer.y, layer.x + layer.w, layer.y + layer.h, paint) }
                }
            } catch (_: Exception) {
                // One bad layer (a picture that went missing…) must not take the whole dash down.
            } finally {
                if (turn != null) c.restore()
            }
        }
    }

    /**
     * A dash wider (or taller) than 800×416 shows the design centred. Instead of plain bars, the sides carry on the
     * pack's full background: its outer edge (a 3% strip) stretched over the bar and softened through a tiny
     * bitmap, so sky, sea or snow just continue. Static pass, real canvas pixels.
     */
    fun bleed(c: Canvas, inst: DashPackStore.Installed, w: Int, h: Int, day: Boolean) {
        val k = minOf(w / DashPack.W, h / DashPack.H)
        val dx = (w - DashPack.W * k) / 2f
        val dy = (h - DashPack.H * k) / 2f
        if (dx < 1f && dy < 1f) return
        val bg = with(DashPack) { inst.pack.backdrop(day) } ?: return
        val src = bitmap(inst, bg.src) ?: return
        // The part of the picture inside the design space (a background framed in the editor can be larger).
        val kx = src.width / bg.w; val ky = src.height / bg.h
        val vx0 = ((0f - bg.x) * kx).toInt().coerceIn(0, src.width - 1)
        val vy0 = ((0f - bg.y) * ky).toInt().coerceIn(0, src.height - 1)
        val vx1 = ((DashPack.W - bg.x) * kx).toInt().coerceIn(vx0 + 1, src.width)
        val vy1 = ((DashPack.H - bg.y) * ky).toInt().coerceIn(vy0 + 1, src.height)
        val sw = ((vx1 - vx0) * .03f).toInt().coerceAtLeast(1)
        val sh = ((vy1 - vy0) * .03f).toInt().coerceAtLeast(1)
        fun strip(x: Int, y: Int, sw0: Int, sh0: Int, dst: RectF) {
            val part = Bitmap.createBitmap(src, x, y, sw0, sh0)
            val small = Bitmap.createScaledBitmap(part, if (sw0 < sh0) 2 else 24, if (sw0 < sh0) 24 else 2, true)
            reset()
            c.drawBitmap(small, null, dst, paint)
            small.recycle(); if (part !== src) part.recycle()
        }
        val top = dy; val bottom = dy + DashPack.H * k
        if (dx >= 1f) {
            strip(vx0, vy0, sw, vy1 - vy0, RectF(0f, top, dx + 1f, bottom))
            strip(vx1 - sw, vy0, sw, vy1 - vy0, RectF(w - dx - 1f, top, w.toFloat(), bottom))
        }
        if (dy >= 1f) {
            strip(vx0, vy0, vx1 - vx0, sh, RectF(0f, 0f, w.toFloat(), dy + 1f))
            strip(vx0, vy1 - sh, vx1 - vx0, sh, RectF(0f, h - dy - 1f, w.toFloat(), h.toFloat()))
        }
    }

    /** The reading a layer is bound to; null when there is none right now. */
    fun value(d: DashboardMode.Data, bind: String): Double? = when (bind) {
        "speed" -> d.speedKmh
        "rpm" -> d.rpm
        "coolant" -> d.coolant
        // The same throttle the built-in designs show: the relative one (PID 0x45, scaled by ThrottleScale);
        // PID 0x11 is no longer asked for, so d.throttle is only a fallback.
        "throttle" -> d.relativeThrottle ?: d.throttle
        "volt" -> d.volt
        "load" -> d.load
        "intake" -> d.intake
        "baro" -> d.baro
        "absolute_load" -> d.absoluteLoad
        "relative_throttle" -> d.relativeThrottle
        "clock" -> d.clockMs?.let { ms ->
            val cal = Calendar.getInstance().apply { timeInMillis = ms }
            (cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)).toDouble()
        }
        "trip_km" -> d.tripKm
        "avg_kmh" -> d.avgKmh
        "max_kmh" -> d.maxKmh
        "phone_battery" -> d.phoneBatteryPct?.toDouble()
        "altitude" -> d.altitudeM
        "heading" -> d.headingDeg
        "outside" -> d.outsideC
        "next_turn_m" -> d.nextTurnM?.toDouble()
        else -> null
    }

    private fun reset() {
        paint.reset()
        paint.isAntiAlias = true
        paint.isFilterBitmap = true
    }

    private fun withAlpha(color: Int, a: Float): Int {
        val ca = (color ushr 24) and 0xFF
        return (color and 0x00FFFFFF) or (((ca * a).toInt().coerceIn(0, 255)) shl 24)
    }

    private fun bitmap(inst: DashPackStore.Installed, name: String): Bitmap? = DashPackStore.bitmap(inst, name)

    // ── layers ──────────────────────────────────────────────────────────────────────────────

    private fun image(c: Canvas, inst: DashPackStore.Installed, l: DashPack.Layer.Image) {
        val bmp = bitmap(inst, l.src) ?: return
        reset()
        paint.alpha = (l.alpha * 255).toInt()
        rect.set(l.x, l.y, l.x + l.w, l.y + l.h)
        c.drawBitmap(bmp, null, rect, paint)
    }

    private fun font(ctx: Context, name: String): Typeface = fonts.getOrPut(name) {
        val id = when (name) {
            "archivo-black" -> R.font.archivo_black
            "archivo-extrabold" -> R.font.archivo_extrabold
            "archivo-semibold" -> R.font.archivo_semibold
            "archivo-medium" -> R.font.archivo_medium
            "archivo-regular" -> R.font.archivo_regular
            "barlow-bold" -> R.font.barlow_condensed_bold
            "barlow-bold-italic" -> R.font.barlow_condensed_bold_italic
            "barlow-semibold-italic" -> R.font.barlow_condensed_semibold_italic
            else -> R.font.barlow_condensed_medium
        }
        try { ResourcesCompat.getFont(ctx, id) } catch (_: Exception) { null } ?: Typeface.DEFAULT_BOLD
    }

    private fun text(ctx: Context, c: Canvas, l: DashPack.Layer.Text, d: DashboardMode.Data) {
        val v = l.bind?.let { value(d, it) }
        val main = l.literal ?: DashPack.format(l.bind!!, v, l.decimals, l.div, l.missing)
        val unit = if (l.literal == null && v != null) l.unit else ""
        if (main.isEmpty()) return
        val face = font(ctx, l.font)
        // Measured left to right (value, then unit at its own size); the whole run is placed by [align].
        fun setup(size: Float) {
            reset()
            paint.typeface = face
            paint.textSize = size
            paint.textSkewX = l.skew
            paint.letterSpacing = l.spacing
            paint.textAlign = Paint.Align.LEFT
        }
        var size = l.size
        var uSize = l.unitSize ?: l.size
        setup(size); var wMain = paint.measureText(main)
        setup(uSize); var wUnit = if (unit.isEmpty()) 0f else paint.measureText(unit)
        l.maxWidth?.let { max ->
            if (wMain + wUnit > max) {
                val k = max / (wMain + wUnit)
                size *= k; uSize *= k; wMain *= k; wUnit *= k
            }
        }
        val total = wMain + wUnit
        val x0 = when (l.align) {
            DashPack.Align.LEFT -> l.x
            DashPack.Align.CENTER -> l.x - total / 2f
            DashPack.Align.RIGHT -> l.x - total
        }
        fun run(prepare: (size: Float) -> Unit) {
            setup(size); prepare(size); c.drawText(main, x0, l.y, paint)
            if (unit.isNotEmpty()) { setup(uSize); prepare(uSize); c.drawText(unit, x0 + wMain, l.y, paint) }
        }
        val hasFill = l.color != null || l.gradient != null
        l.glow?.let { g ->
            run {
                paint.color = withAlpha(g.color, l.alpha)
                paint.maskFilter = BlurMaskFilter(g.radius, BlurMaskFilter.Blur.NORMAL)
                if (!hasFill && l.stroke != null) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = l.stroke.width + 2f
                    paint.strokeJoin = Paint.Join.ROUND
                }
            }
        }
        if (hasFill) run { size ->
            val g = l.gradient
            if (g != null && g.size > 1) {
                paint.shader = LinearGradient(0f, l.y - size * .74f, 0f, l.y, g, l.stops, Shader.TileMode.CLAMP)
                paint.color = withAlpha(0xFFFFFFFF.toInt(), l.alpha)
            } else {
                paint.color = withAlpha(g?.get(0) ?: l.color!!, l.alpha)
            }
        }
        l.stroke?.let { st ->
            run {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = st.width
                paint.strokeJoin = Paint.Join.ROUND
                paint.color = withAlpha(st.color, l.alpha)
            }
        }
    }

    private fun arc(c: Canvas, l: DashPack.Layer.Arc, d: DashboardMode.Data, still: Boolean) {
        rect.set(l.cx - l.r, l.cy - l.r, l.cx + l.r, l.cy + l.r)
        val cap = if (l.round) Paint.Cap.ROUND else Paint.Cap.BUTT
        if (still) {
            l.track?.let { t ->
                reset()
                paint.style = Paint.Style.STROKE; paint.strokeWidth = l.width; paint.strokeCap = cap; paint.color = t
                c.drawArc(rect, l.start, l.sweep, false, paint)
            }
            return
        }
        val f = DashPack.fraction(value(d, l.bind), l.min, top(l, l.max)) ?: return
        if (f <= 0f) return
        val sw = l.sweep * f
        l.glow?.let { g ->
            reset()
            paint.style = Paint.Style.STROKE; paint.strokeWidth = l.width + g.radius * .8f; paint.strokeCap = cap
            paint.color = g.color
            paint.maskFilter = BlurMaskFilter(g.radius, BlurMaskFilter.Blur.NORMAL)
            c.drawArc(rect, l.start, sw, false, paint)
        }
        reset()
        paint.style = Paint.Style.STROKE; paint.strokeWidth = l.width; paint.strokeCap = cap
        if (l.colors.size == 1) paint.color = l.colors[0] else {
            // The colours spread over the whole sweep, so a fuller gauge reaches further along them.
            val span = (abs(l.sweep) / 360f).coerceIn(.01f, 1f)
            val pos = FloatArray(l.colors.size) { i -> span * i / (l.colors.size - 1) }
            val cols = if (l.sweep >= 0) l.colors else l.colors.reversedArray()
            val from = if (l.sweep >= 0) l.start else l.start + l.sweep
            val sh = SweepGradient(l.cx, l.cy, cols, pos)
            matrix.reset(); matrix.postRotate(from, l.cx, l.cy); sh.setLocalMatrix(matrix)
            paint.shader = sh
        }
        c.drawArc(rect, l.start, sw, false, paint)
        l.core?.let { core ->
            reset()
            paint.style = Paint.Style.STROKE; paint.strokeWidth = core.width; paint.strokeCap = cap; paint.color = core.color
            c.drawArc(rect, l.start, sw, false, paint)
        }
        l.dot?.let { dot ->
            val a = Math.toRadians((l.start + sw).toDouble())
            val x = l.cx + l.r * cos(a).toFloat()
            val y = l.cy + l.r * sin(a).toFloat()
            dot.glow?.let { g ->
                reset(); paint.color = g.color; paint.maskFilter = BlurMaskFilter(g.radius, BlurMaskFilter.Blur.NORMAL)
                c.drawCircle(x, y, dot.radius + g.radius * .5f, paint)
            }
            reset(); paint.color = dot.color
            c.drawCircle(x, y, dot.radius, paint)
        }
    }

    private fun bar(c: Canvas, inst: DashPackStore.Installed, l: DashPack.Layer.Bar, d: DashboardMode.Data, still: Boolean) {
        if (still) {
            l.track?.let { t ->
                reset(); paint.color = t
                rect.set(l.x, l.y, l.x + l.w, l.y + l.h)
                c.drawRoundRect(rect, l.radius, l.radius, paint)
            }
            return
        }
        val f0 = DashPack.fraction(value(d, l.bind), l.min, top(l, l.max)) ?: return
        val f = DashPack.stepped(f0, l.steps)
        if (f <= 0f) return
        if (l.dir == DashPack.Dir.RIGHT) rect.set(l.x, l.y, l.x + l.w * f, l.y + l.h)
        else rect.set(l.x, l.y + l.h * (1 - f), l.x + l.w, l.y + l.h)
        if (l.src != null) {
            val bmp = bitmap(inst, l.src) ?: return
            c.save()
            c.clipRect(rect)
            reset()
            rect.set(l.x, l.y, l.x + l.w, l.y + l.h)
            c.drawBitmap(bmp, null, rect, paint)
            c.restore()
            return
        }
        l.glow?.let { g ->
            reset(); paint.color = g.color; paint.maskFilter = BlurMaskFilter(g.radius, BlurMaskFilter.Blur.NORMAL)
            c.drawRoundRect(rect, l.radius, l.radius, paint)
        }
        reset(); paint.color = l.color ?: return
        c.drawRoundRect(rect, l.radius, l.radius, paint)
    }

    private fun needle(c: Canvas, inst: DashPackStore.Installed, l: DashPack.Layer.Needle, d: DashboardMode.Data) {
        val f = DashPack.fraction(value(d, l.bind), l.min, top(l, l.max)) ?: return
        val deg = l.start + l.sweep * f
        if (l.src != null) {
            val bmp = bitmap(inst, l.src) ?: return
            c.save()
            c.rotate(deg, l.cx, l.cy)
            reset()
            // The picture points east (0°); its pivot sits on the centre.
            rect.set(l.cx - l.pivotX, l.cy - l.pivotY, l.cx - l.pivotX + l.w, l.cy - l.pivotY + l.h)
            c.drawBitmap(bmp, null, rect, paint)
            c.restore()
            return
        }
        val a = Math.toRadians(deg.toDouble())
        val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
        val x0 = l.cx - l.tail * ca; val y0 = l.cy - l.tail * sa
        val x1 = l.cx + l.length * ca; val y1 = l.cy + l.length * sa
        l.glow?.let { g ->
            reset()
            paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = l.width + g.radius * .6f; paint.color = g.color
            paint.maskFilter = BlurMaskFilter(g.radius, BlurMaskFilter.Blur.NORMAL)
            c.drawLine(x0, y0, x1, y1, paint)
        }
        reset()
        paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = l.width; paint.color = l.color
        c.drawLine(x0, y0, x1, y1, paint)
    }

    private fun lamps(c: Canvas, inst: DashPackStore.Installed, l: DashPack.Layer.Lamps, d: DashboardMode.Data, still: Boolean) {
        if (still) {
            for (lamp in l.items) lamp.off?.let { drawLamp(c, inst, lamp, it) }
            return
        }
        val n = DashPack.litCount(DashPack.fraction(value(d, l.bind), l.min, top(l, l.max)), l.items.size)
        for (i in 0 until n) drawLamp(c, inst, l.items[i], l.items[i].on)
    }

    private fun ticks(ctx: Context, c: Canvas, l: DashPack.Layer.Ticks) {
        val max = (if (l.scale == DashPack.Scale.SPEED) speedMax else rpmMax) / l.div
        val step = if (l.every > 0) l.every else DashPack.labelStep(max)
        val n = (max / step + 1e-6).toInt()
        fun angle(v: Double) = Math.toRadians((l.start + l.sweep * (v / max)).toDouble())
        fun mark(m: DashPack.Layer.Mark, v: Double) {
            val a = angle(v); val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
            reset(); paint.style = Paint.Style.STROKE; paint.strokeWidth = m.width; paint.strokeCap = Paint.Cap.ROUND; paint.color = m.color
            c.drawLine(l.cx + m.r1 * ca, l.cy + m.r1 * sa, l.cx + m.r2 * ca, l.cy + m.r2 * sa, paint)
        }
        for (i in 0..n) {
            val v = i * step
            l.tick?.let { mark(it, v) }
            if (l.minor != null && l.minorPer > 0 && i < n) for (k in 1..l.minorPer) mark(l.minor, v + step * k / (l.minorPer + 1))
            val a = angle(v)
            val label = if (step % 1.0 == 0.0) v.toLong().toString() else String.format(java.util.Locale.US, "%.1f", v)
            val x = l.cx + l.r * cos(a).toFloat(); val y = l.cy + l.r * sin(a).toFloat() + l.size * .36f
            reset(); paint.typeface = font(ctx, l.font); paint.textSize = l.size; paint.textAlign = Paint.Align.CENTER
            l.glow?.let { g ->
                paint.color = g.color; paint.maskFilter = BlurMaskFilter(g.radius, BlurMaskFilter.Blur.NORMAL)
                c.drawText(label, x, y, paint); paint.maskFilter = null
            }
            paint.color = l.color
            c.drawText(label, x, y, paint)
        }
    }

    private fun drawLamp(c: Canvas, inst: DashPackStore.Installed, lamp: DashPack.Layer.Lamp, src: String) {
        val bmp = bitmap(inst, src) ?: return
        reset()
        c.save()
        if (lamp.rot != 0f) c.rotate(lamp.rot, lamp.x + lamp.w / 2f, lamp.y + lamp.h / 2f)
        rect.set(lamp.x, lamp.y, lamp.x + lamp.w, lamp.y + lamp.h)
        c.drawBitmap(bmp, null, rect, paint)
        c.restore()
    }
}
