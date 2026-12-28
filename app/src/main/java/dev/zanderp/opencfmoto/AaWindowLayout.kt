// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Where the Android Auto window sits inside the custom dashboard (pure, unit tested).
 * Shared by the compositor (draws Android Auto there) and the renderer (leaves it empty and lays the
 * data out in the column beside it), so both always agree. Top-left origin, pixels of the bike canvas.
 */
object AaWindowLayout {
    /** Share of the canvas width the window takes (left side); the data column gets the rest. */
    const val WINDOW_SHARE = 0.64f
    /** Share of the height it takes on a portrait dash. */
    const val TALL_WINDOW_SHARE = 0.62f

    class Box(val x: Int, val y: Int, val w: Int, val h: Int)

    fun margin(h: Int): Int = maxOf(4, h / 60)

    // What the dash really shows of the canvas: it lays its own speed/fuel strip over the bottom (and a
    // higher one right of VIS_RIGHT_STEP_X). DashboardRenderer defines these for its 800x416 design space;
    // here they are mapped to the real canvas the same way the other designs are (scaled, centred).
    private const val DESIGN_W = 800f
    private const val DESIGN_H = 416f

    private fun scale(canvasW: Int, canvasH: Int) = minOf(canvasW / DESIGN_W, canvasH / DESIGN_H)

    /** Lowest visible canvas row in the left and centre part of the dash. A portrait dash lays no strip over the picture. */
    fun visibleBottom(canvasW: Int, canvasH: Int): Int {
        if (TallLayout.isTall(canvasW, canvasH)) return canvasH
        val k = scale(canvasW, canvasH)
        val dy = (canvasH - DESIGN_H * k) / 2f
        return minOf(canvasH.toFloat(), dy + DashboardRenderer.VIS_BOTTOM * k).toInt()
    }

    /** Lowest visible row right of [visibleStepX], where the dash's strip steps up. */
    fun visibleBottomRight(canvasW: Int, canvasH: Int): Int {
        if (TallLayout.isTall(canvasW, canvasH)) return canvasH
        val k = scale(canvasW, canvasH)
        val dy = (canvasH - DESIGN_H * k) / 2f
        return minOf(canvasH.toFloat(), dy + DashboardRenderer.VIS_BOTTOM_RIGHT * k).toInt()
    }

    fun visibleStepX(canvasW: Int, canvasH: Int): Int {
        val k = scale(canvasW, canvasH)
        val dx = (canvasW - DESIGN_W * k) / 2f
        return (dx + DashboardRenderer.VIS_RIGHT_STEP_X * k).toInt()
    }

    /**
     * The Android Auto window, left side. It ends above the dash's own bottom strip: before, it ran the
     * full canvas height, so the picture was centred in a box that reached under the strip, sat low with
     * a dead band on top and had its bottom row hidden (tester photos, 22 Nov 2026).
     * 3.2 · on a portrait dash it goes on top, over the whole width, with the data under it.
     */
    fun window(canvasW: Int, canvasH: Int): Box {
        val m = margin(canvasH)
        if (TallLayout.isTall(canvasW, canvasH))
            return Box(m, m, maxOf(1, canvasW - 2 * m), maxOf(1, (canvasH * TALL_WINDOW_SHARE).toInt() - m))
        val w = (canvasW * WINDOW_SHARE).toInt() - m
        return Box(m, m, maxOf(1, w - m), maxOf(1, visibleBottom(canvasW, canvasH) - 2 * m))
    }

    /**
     * 2.6.1 · an imported design ([DashPack.Layer.Screen]) says where Android Auto goes, in the 800x416 design space.
     * Set by [DashboardMode.aaWindow] while such a design is in use; null = the built-in window ([window]).
     */
    class PackScreen(
        val x: Float, val y: Float, val w: Float, val h: Float, val cover: Boolean,
        /** The space of the design: [DashPack.Pack.w] and [DashPack.Pack.h]. */
        val spaceW: Float = DashPack.W, val spaceH: Float = DashPack.H,
    )
    @Volatile var packScreen: PackScreen? = null

    /** A rectangle of the design space on the real canvas: scaled and centred exactly like the design itself. */
    fun fromDesign(s: PackScreen, canvasW: Int, canvasH: Int): Box {
        val k = minOf(canvasW / s.spaceW, canvasH / s.spaceH)
        val dx = (canvasW - s.spaceW * k) / 2f
        val dy = (canvasH - s.spaceH * k) / 2f
        val x0 = Math.round(dx + s.x * k).coerceIn(0, maxOf(0, canvasW - 1))
        val y0 = Math.round(dy + s.y * k).coerceIn(0, maxOf(0, canvasH - 1))
        val x1 = Math.round(dx + (s.x + s.w) * k).coerceIn(x0 + 1, maxOf(x0 + 1, canvasW))
        val y1 = Math.round(dy + (s.y + s.h) * k).coerceIn(y0 + 1, maxOf(y0 + 1, canvasH))
        return Box(x0, y0, x1 - x0, y1 - y0)
    }

    /** The design in use is the group's: on a portrait dash it has its own layout ([TallGroup]). Set by [DashboardMode.aaWindow]. */
    @Volatile var group = false

    /** The map on the whole dash ([DashboardMode.Design.MAP]). Set by [DashboardMode.aaWindow]. */
    @Volatile var whole = false

    /** Where Android Auto goes right now: the whole dash, the imported design's rectangle, or the built-in window. */
    fun active(canvasW: Int, canvasH: Int): Box = when {
        whole -> Box(0, 0, canvasW, canvasH)
        group && packScreen != null && TallLayout.isTall(canvasW, canvasH) -> TallGroup.window(canvasW, canvasH)
        else -> packScreen?.let { fromDesign(it, canvasW, canvasH) } ?: window(canvasW, canvasH)
    }

    /** Pixels of [box] the dash's own strip covers at the bottom: left and centre, and in its right corner. */
    class Cover(val left: Int, val right: Int)
    fun cover(box: Box, canvasW: Int, canvasH: Int): Cover {
        val bottom = box.y + box.h
        val left = maxOf(0, bottom - visibleBottom(canvasW, canvasH))
        val right = if (box.x + box.w > visibleStepX(canvasW, canvasH)) maxOf(0, bottom - visibleBottomRight(canvasW, canvasH)) else left
        return Cover(left, right)
    }

    /** The data column to the right of the window (under it on a portrait dash); its lower edge clears the strip's raised part too. */
    fun column(canvasW: Int, canvasH: Int): Box {
        val m = margin(canvasH)
        val win = window(canvasW, canvasH)
        if (TallLayout.isTall(canvasW, canvasH)) {
            val top = win.y + win.h + 2 * m
            return Box(m, top, win.w, maxOf(1, canvasH - m - top))
        }
        val x = win.x + win.w + 2 * m
        val w = maxOf(1, canvasW - m - x)
        val bottom = if (x + w > visibleStepX(canvasW, canvasH)) visibleBottomRight(canvasW, canvasH)
            else visibleBottom(canvasW, canvasH)
        return Box(x, m, w, maxOf(1, bottom - 2 * m))
    }

    /**
     * Aspect-fit a [srcW]×[srcH] picture inside [box] (letterbox, nothing cropped), centred.
     * Android Auto draws its own layout for the whole frame, so cropping could cut off the guidance card.
     */
    fun fit(box: Box, srcW: Int, srcH: Int): Box {
        if (srcW <= 0 || srcH <= 0) return box
        val s = minOf(box.w.toFloat() / srcW, box.h.toFloat() / srcH)
        val w = maxOf(1, (srcW * s).toInt())
        val h = maxOf(1, (srcH * s).toInt())
        return Box(box.x + (box.w - w) / 2, box.y + (box.h - h) / 2, w, h)
    }

    /**
     * Share (percent) of the Android Auto picture hidden at the bottom of the window, where Android Auto
     * draws its shortcut bar. At full screen the 125X's own strip covers that part; in the window nothing
     * does, so the picture is zoomed and cut. Set from the dashboard settings ([DashboardMode]); 0 = off.
     */
    @Volatile var bottomCropPct: Int = DEFAULT_BOTTOM_CROP_PCT
    const val DEFAULT_BOTTOM_CROP_PCT = 25
    const val MAX_BOTTOM_CROP_PCT = 40

    /** Most of the width (percent, both sides together) that zooming may cut to fill the window's height. */
    const val MAX_SIDE_CROP_PCT = 10

    /** [clip] is the visible part, [draw] is the whole Android Auto picture (it overflows [clip]). */
    class Placement(val clip: Box, val draw: Box)

    /**
     * Zoom the [frameW]x[frameH] Android Auto picture into [win]: the bottom [cropPct]% is cut off, and the
     * rest is enlarged to fill the window's height as far as [MAX_SIDE_CROP_PCT] of the width may be cut,
     * otherwise it is simply fitted (nothing cropped sideways, so the guidance card stays whole).
     * With [cropPct] 0 and no side crop it is the plain [fit].
     */
    fun placeZoomed(win: Box, frameW: Int, frameH: Int, cropPct: Int, maxSideCropPct: Int = MAX_SIDE_CROP_PCT): Placement {
        if (frameW <= 0 || frameH <= 0) return Placement(win, win)
        val c = cropPct.coerceIn(0, MAX_BOTTOM_CROP_PCT)
        val side = maxSideCropPct.coerceIn(0, 40)
        val keepH = frameH * (100 - c) / 100.0
        val sFit = minOf(win.w / frameW.toDouble(), win.h / keepH)
        val sCover = maxOf(win.w / frameW.toDouble(), win.h / keepH)
        val s = minOf(sCover, sFit / (1.0 - side / 100.0))
        val drawW = maxOf(1, Math.round(frameW * s).toInt())
        val drawH = maxOf(1, Math.round(frameH * s).toInt())
        val clipW = minOf(win.w, drawW)
        val clipH = minOf(win.h, maxOf(1, Math.round(keepH * s).toInt()))
        val clip = Box(win.x + (win.w - clipW) / 2, win.y + (win.h - clipH) / 2, clipW, clipH)
        // centred sideways, top-aligned: the cut is at the bottom
        return Placement(clip, Box(clip.x + (clipW - drawW) / 2, clip.y, drawW, drawH))
    }

    /**
     * Fill [win] completely with the [frameW]x[frameH] picture (minus the bottom [cropPct]%): what does not fit is cut,
     * evenly on both sides or top and bottom of the kept part. For a small rectangle in an imported design, where the
     * fitted picture would be too small to read.
     */
    fun placeCover(win: Box, frameW: Int, frameH: Int, cropPct: Int): Placement {
        if (frameW <= 0 || frameH <= 0) return Placement(win, win)
        val c = cropPct.coerceIn(0, MAX_BOTTOM_CROP_PCT)
        val keepH = frameH * (100 - c) / 100.0
        val s = maxOf(win.w / frameW.toDouble(), win.h / keepH)
        val drawW = maxOf(1, Math.round(frameW * s).toInt())
        val drawH = maxOf(1, Math.round(frameH * s).toInt())
        val keptH = maxOf(1, Math.round(keepH * s).toInt())
        return Placement(win, Box(win.x + (win.w - drawW) / 2, win.y - (keptH - win.h) / 2, drawW, drawH))
    }

    /** A touch at ([x],[y]) on the canvas to a pixel of the [srcW]x[srcH] source; null outside the visible clip. */
    fun windowToSource(p: Placement, srcW: Int, srcH: Int, x: Int, y: Int): Pair<Int, Int>? {
        val c = p.clip
        if (x < c.x || y < c.y || x >= c.x + c.w || y >= c.y + c.h) return null
        val d = p.draw
        val sx = ((x - d.x).toLong() * srcW / d.w).toInt().coerceIn(0, srcW - 1)
        val sy = ((y - d.y).toLong() * srcH / d.h).toInt().coerceIn(0, srcH - 1)
        return sx to sy
    }
}
