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
 * Draws a [DashPack] in its own design space (800×416, or 400×508 for its portrait version), in the same two passes as [DashboardRenderer] (which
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
                    is DashPack.Layer.GroupList -> if (!still) groupList(ctx, c, inst, layer, d)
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
     * 3.2 · the group's design on a portrait dash ([TallGroup]), in a space 400 wide and [h] high: the same picture and
     * the same layers, each block moved to its new place.
     */
    fun drawTallGroup(
        ctx: Context, c: Canvas, inst: DashPackStore.Installed, d: DashboardMode.Data, day: Boolean, still: Boolean, h: Float,
        speedMax: Int, rpmMax: Int,
    ) {
        this.speedMax = speedMax
        this.rpmMax = rpmMax
        val p = TallGroup.place(h)
        val w = TallLayout.W
        val headX = 10f
        val chipX = floatArrayOf(w * .25f + 4f - TallGroup.LAST[2] / 2f, w * .75f - 4f - TallGroup.STOP[2] / 2f)
        val layers = inst.pack.layers(day)
        if (still) {
            val bg = with(DashPack) { inst.pack.backdrop(day) } ?: return
            val src = bitmap(inst, bg.src) ?: return
            val kx = src.width / bg.w; val ky = src.height / bg.h
            fun piece(sx: Float, sy: Float, sw: Float, sh: Float, x: Float, y: Float, dw: Float, dh: Float) {
                val from = android.graphics.Rect(
                    ((sx - bg.x) * kx).toInt().coerceIn(0, src.width - 1), ((sy - bg.y) * ky).toInt().coerceIn(0, src.height - 1),
                    ((sx + sw - bg.x) * kx).toInt().coerceIn(1, src.width), ((sy + sh - bg.y) * ky).toInt().coerceIn(1, src.height),
                )
                rect.set(x, y, x + dw, y + dh)
                c.drawBitmap(src, from, rect, paint)
            }
            reset()
            // The ground: the plain texture at the left of the frame, repeated at its own size.
            var y = 0f
            while (y < h) { var x = 0f; while (x < w) { piece(-100f, 120f, 80f, 80f, x, y, 80f, 80f); x += 80f }; y += 80f }
            // The window's frame keeps its corners and stretches its sides.
            val (wx, wy, ww, wh) = TallGroup.WINDOW
            val k = 30f
            val sx = floatArrayOf(wx, wx + k, wx + ww - k); val sw = floatArrayOf(k, ww - 2 * k, k)
            val sy = floatArrayOf(wy, wy + k, wy + wh - k); val sh = floatArrayOf(k, wh - 2 * k, k)
            val dw = w - 2f
            val dx = floatArrayOf(1f, 1f + k, 1f + dw - k); val dws = floatArrayOf(k, dw - 2 * k, k)
            val dy = floatArrayOf(4f, 4f + k, 4f + p.windowH - k); val dhs = floatArrayOf(k, p.windowH - 2 * k, k)
            for (i in 0..2) for (j in 0..2) piece(sx[i], sy[j], sw[i], sh[j], dx[i], dy[j], dws[i], dhs[j])
            TallGroup.HEADER.let { piece(it[0], it[1], it[2], it[3], headX, p.headerY, it[2], it[3]) }
            TallGroup.LIST.let { piece(it[0], it[1], it[2], it[3], headX, p.listY, it[2], p.listH) }
            TallGroup.LAST.let { piece(it[0], it[1], it[2], it[3], chipX[0], p.footerY, it[2], it[3]) }
            TallGroup.STOP.let { piece(it[0], it[1], it[2], it[3], chipX[1], p.footerY, it[2], it[3]) }
        }
        for (layer in layers) {
            fun at(from: FloatArray, x: Float, y: Float, draw: () -> Unit) { c.save(); c.translate(x - from[0], y - from[1]); draw(); c.restore() }
            when (layer) {
                is DashPack.Layer.Text -> if (still != layer.live) when {
                    layer.y < TallGroup.LIST[1] -> at(TallGroup.HEADER, headX, p.headerY) { text(ctx, c, layer, d) }
                    layer.x < TallGroup.STOP[0] -> at(TallGroup.LAST, chipX[0], p.footerY) { text(ctx, c, layer, d) }
                    else -> at(TallGroup.STOP, chipX[1], p.footerY) { text(ctx, c, layer, d) }
                }
                is DashPack.Layer.Bar -> at(TallGroup.HEADER, headX, p.headerY) { bar(c, inst, layer, d, still) }
                is DashPack.Layer.GroupList -> if (!still)
                    groupList(ctx, c, inst, layer.copy(x = headX + 2f, y = p.listY + 4f, w = 376f, h = p.listH - 8f, rows = p.rows, gap = p.rowGap), d)
                else -> {}
            }
        }
    }

    /**
     * A dash wider (or taller) than 800×416 shows the design centred. Instead of plain bars, the sides carry on the
     * pack's full background: its outer edge (a 3% strip) stretched over the bar and softened through a tiny
     * bitmap, so sky, sea or snow just continue. Static pass, real canvas pixels.
     */
    fun bleed(c: Canvas, inst: DashPackStore.Installed, w: Int, h: Int, day: Boolean) {
        val k = minOf(w / inst.pack.w, h / inst.pack.h)
        val dx = (w - inst.pack.w * k) / 2f
        val dy = (h - inst.pack.h * k) / 2f
        if (dx < 1f && dy < 1f) return
        val bg = with(DashPack) { inst.pack.backdrop(day) } ?: return
        val src = bitmap(inst, bg.src) ?: return
        // The part of the picture inside the design space (a background framed in the editor can be larger).
        val kx = src.width / bg.w; val ky = src.height / bg.h
        val vx0 = ((0f - bg.x) * kx).toInt().coerceIn(0, src.width - 1)
        val vy0 = ((0f - bg.y) * ky).toInt().coerceIn(0, src.height - 1)
        val vx1 = ((inst.pack.w - bg.x) * kx).toInt().coerceIn(vx0 + 1, src.width)
        val vy1 = ((inst.pack.h - bg.y) * ky).toInt().coerceIn(vy0 + 1, src.height)
        val sw = ((vx1 - vx0) * .03f).toInt().coerceAtLeast(1)
        val sh = ((vy1 - vy0) * .03f).toInt().coerceAtLeast(1)
        fun strip(x: Int, y: Int, sw0: Int, sh0: Int, dst: RectF) {
            val part = Bitmap.createBitmap(src, x, y, sw0, sh0)
            val small = Bitmap.createScaledBitmap(part, if (sw0 < sh0) 2 else 24, if (sw0 < sh0) 24 else 2, true)
            reset()
            c.drawBitmap(small, null, dst, paint)
            small.recycle(); if (part !== src) part.recycle()
        }
        val top = dy; val bottom = dy + inst.pack.h * k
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
        "group_count" -> d.group?.count?.toDouble()
        "group_last_km" -> d.group?.lastKm
        "group_first_km" -> d.group?.firstKm
        "group_stop_km" -> d.group?.stopKm
        "tyre_front_bar" -> d.bike?.frontBar
        "tyre_rear_bar" -> d.bike?.rearBar
        "tyre_front_c" -> d.bike?.frontC
        "tyre_rear_c" -> d.bike?.rearC
        "odo_km" -> d.bike?.odoKm
        "bike_trip_km" -> d.bike?.tripKm
        "fuel_pct" -> d.bike?.fuelPct
        "range_km" -> d.bike?.rangeKm
        "service_km" -> d.bike?.serviceKm
        "engine_min" -> d.bike?.engineMin
        "engine_hours" -> d.bike?.engineHours
        "live_l100" -> d.bike?.liveL100
        "ride_l100" -> d.bike?.rideL100
        "avg_l100" -> d.bike?.avgL100
        "wheel_a" -> d.bike?.wheelA
        "wheel_b" -> d.bike?.wheelB
        "bike_coolant_c" -> d.bike?.coolantC
        "bike_engine_c" -> d.bike?.engineC
        "bike_module_c" -> d.bike?.moduleC
        "bike_volt" -> d.bike?.volt
        "bike_map_kpa" -> d.bike?.mapKpa
        else -> null
    }

    private val path = android.graphics.Path()
    private val bounds = android.graphics.Rect()

    /** Format 2 · the riders of the group, a row each. The geometry is the agreed one, in shares of the row height. */
    private fun groupList(ctx: Context, c: Canvas, inst: DashPackStore.Installed, l: DashPack.Layer.GroupList, d: DashboardMode.Data) {
        val group = d.group
        if (group == null) {
            val bmp = l.empty?.let { bitmap(inst, it) } ?: return
            reset(); rect.set(l.x, l.y, l.x + l.w, l.y + l.h); c.drawBitmap(bmp, null, rect, paint)
            return
        }
        val rowH = (l.h - l.gap * (l.rows - 1)) / l.rows
        val (shown, more) = GroupDashLogic.visible(group.rows, l.rows)
        val black = font(ctx, "archivo-black")
        for (i in 0 until l.rows) {
            val top = l.y + i * (rowH + l.gap)
            val cy = top + rowH / 2f
            val rider = shown.getOrNull(i)
            val plus = rider == null && more > 0 && i == shown.size
            (if (rider != null || plus) l.row else l.rowEmpty)?.let { bitmap(inst, it) }?.let { bmp ->
                reset(); rect.set(l.x, top, l.x + l.w, top + rowH); c.drawBitmap(bmp, null, rect, paint)
            }
            if (rider == null && !plus) continue
            val r = 0.37f * rowH
            val cx = l.x + 0.14f * rowH + r
            if (rider == null) {
                reset(); paint.color = l.dim; c.drawCircle(cx, cy, r, paint)
                paint.color = l.color; paint.strokeWidth = 0.07f * rowH; paint.strokeCap = Paint.Cap.ROUND
                c.drawLine(cx - 0.4f * r, cy, cx + 0.4f * r, cy, paint); c.drawLine(cx, cy - 0.4f * r, cx, cy + 0.4f * r, paint)
                reset(); paint.textAlign = Paint.Align.LEFT; paint.typeface = font(ctx, l.numFont); paint.textSize = 0.46f * rowH; paint.color = l.numColor
                c.drawText("+$more", cx + r + 0.22f * rowH, capBase(cy), paint)
                continue
            }
            val lost = rider.state == GroupMemberState.LOST
            val fade = if (lost) 0.55f else 1f
            val colour = GroupDashLogic.colour(rider.colourIndex)
            // The circle: the rider's colour, or only its outline without signal.
            reset()
            if (lost) {
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.055f * rowH; paint.color = withAlpha(colour, fade)
                c.drawCircle(cx, cy, r - paint.strokeWidth / 2f, paint)
            } else {
                paint.color = colour; c.drawCircle(cx, cy, r, paint)
            }
            reset(); paint.typeface = black; paint.textSize = 0.36f * rowH; paint.textAlign = Paint.Align.CENTER
            paint.color = if (lost) withAlpha(l.color, fade) else if (GroupDashLogic.darkInitials(colour)) 0xFF14171C.toInt() else 0xFFFFFFFF.toInt()
            c.drawText(rider.initials, cx, capBase(cy), paint)
            // From the right: unit, figure, triangle, state mark. What is left is for the nickname.
            var right = l.x + l.w - 0.22f * rowH
            val meters = rider.meters
            if (meters != null) {
                val (figure, unit) = GroupDashLogic.distanceParts(meters)
                reset(); paint.textAlign = Paint.Align.LEFT; paint.typeface = font(ctx, l.numFont); paint.color = withAlpha(l.numColor, fade)
                paint.textSize = 0.46f * rowH
                val base = capBase(cy)
                paint.textSize = 0.46f * rowH * 0.55f
                right -= paint.measureText(unit); c.drawText(unit, right, base, paint)
                right -= 0.08f * rowH
                paint.textSize = 0.46f * rowH
                right -= paint.measureText(figure); c.drawText(figure, right, base, paint)
                if (rider.side != GroupSide.UNKNOWN) {
                    val side = 0.26f * rowH
                    val high = side * 0.866f
                    right -= 0.14f * rowH
                    val up = rider.side == GroupSide.AHEAD
                    reset(); paint.color = withAlpha(if (up) l.aheadColor else l.behindColor, fade)
                    path.rewind()
                    path.moveTo(right - side, if (up) cy + high / 2f else cy - high / 2f)
                    path.lineTo(right, if (up) cy + high / 2f else cy - high / 2f)
                    path.lineTo(right - side / 2f, if (up) cy - high / 2f else cy + high / 2f)
                    path.close(); c.drawPath(path, paint)
                    right -= side
                }
            }
            if (rider.state == GroupMemberState.STOPPED) {
                val high = 0.3f * rowH; val wide = high * 0.26f
                right -= 0.2f * rowH
                reset(); paint.color = withAlpha(l.dim, fade)
                c.drawRoundRect(right - wide, cy - high / 2f, right, cy + high / 2f, wide / 3f, wide / 3f, paint)
                c.drawRoundRect(right - wide * 2.6f, cy - high / 2f, right - wide * 1.6f, cy + high / 2f, wide / 3f, wide / 3f, paint)
                right -= wide * 2.6f
            } else if (lost) {
                val high = 0.34f * rowH
                right -= 0.2f * rowH
                val mx = right - high / 2f
                reset(); paint.color = withAlpha(l.dim, fade); paint.style = Paint.Style.STROKE
                paint.strokeWidth = high * 0.12f; paint.strokeCap = Paint.Cap.ROUND
                val bottom = cy + high / 2f
                for (k in 1..2) {
                    val rr = high * 0.38f * k
                    rect.set(mx - rr, bottom - rr - high * 0.1f, mx + rr, bottom + rr - high * 0.1f)
                    c.drawArc(rect, 225f, 90f, false, paint)
                }
                c.drawLine(mx - high / 2f, cy + high / 2f, mx + high / 2f, cy - high / 2f, paint)
                paint.style = Paint.Style.FILL; c.drawCircle(mx, bottom - high * 0.1f, high * 0.09f, paint)
                right -= high
            }
            // The nickname: smaller down to 70 % when it does not fit, then cut without dots.
            val left = cx + r + 0.22f * rowH
            val room = right - 0.2f * rowH - left
            if (room > 0f) {
                reset(); paint.textAlign = Paint.Align.LEFT; paint.typeface = font(ctx, l.font); paint.color = withAlpha(l.color, fade)
                val full = 0.42f * rowH
                paint.textSize = full
                val wide = paint.measureText(rider.name)
                if (wide > room) paint.textSize = full * maxOf(0.7f, room / wide)
                var name = rider.name
                while (name.isNotEmpty() && paint.measureText(name) > room) name = name.substring(0, name.offsetByCodePoints(name.length, -1))
                c.drawText(name, left, capBase(cy), paint)
            }
        }
    }

    /** The baseline that puts the capitals of the paint's font centred on [cy]. */
    private fun capBase(cy: Float): Float {
        paint.getTextBounds("H", 0, 1, bounds)
        return cy + bounds.height() / 2f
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
        DashFonts.typeface(ctx, name)?.let { return@getOrPut it }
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
        val step = DashPack.tickStep(max, l.every)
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
