// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Context
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Earth of "Lift-off", turned pixel by pixel from one flat picture of the world (`raw/liftoff_world`: land in red,
 * lights in green, coasts in blue; from OpenStreetMap data). The sun is where it is right now, so the night side is the real one.
 */
internal class LiftOffGlobe private constructor(private val tex: IntArray, private val side: Int) {
    private var buf = IntArray(0)
    private var bmp: Bitmap? = null

    /** A [bw]×[bh] picture with the globe of [radius] pixels at ([cx],[cy]), seen from over ([lat0],[lon0]); clear outside it. */
    @Synchronized fun draw(bw: Int, bh: Int, cx: Float, cy: Float, radius: Float, lat0: Double, lon0: Double, sunLat: Double, sunLon: Double): Bitmap {
        if (buf.size != bw * bh) { buf = IntArray(bw * bh); bmp = null }
        val s0 = sin(Math.toRadians(lat0)).toFloat(); val c0 = cos(Math.toRadians(lat0)).toFloat()
        val sun = LiftOffPlan.seen(sunLat, sunLon, lat0, lon0)
        val sx = sun.first.toFloat(); val sy = sun.second.toFloat(); val sz = sun.third.toFloat()
        val turn = ((lon0 + 540) % 360 / 360).toFloat()
        val top = side - 1
        // Every row by itself, in as many hands as the phone has: it is drawn while the dash waits.
        val buf = buf
        java.util.stream.IntStream.range(0, bh).parallel().forEach { y ->
            val dy = (cy - y) / radius
            var at = y * bw
            for (x in 0 until bw) {
                val dx = (x - cx) / radius
                val rr = dx * dx + dy * dy
                if (rr >= 1f) { buf[at++] = 0; continue }
                val z = sqrt(1f - rr)
                val sinLat = dy * c0 + z * s0
                val u = turn + atan2(dx, z * c0 - dy * s0) / (2f * PI.toFloat())
                val px = ((u - Math.floor(u.toDouble()).toFloat()) * side).toInt().coerceIn(0, top)
                val py = (ROWS[((sinLat + 1f) * 1023.5f).toInt().coerceIn(0, 2047)] * side).toInt().coerceIn(0, top)
                val t = tex[py * side + px]
                val land = (t ushr 16 and 255) / 255f; val lamp = (t ushr 8 and 255) / 255f; val coast = (t and 255) / 255f
                val day = ((dx * sx + dy * sy + z * sz + 0.10f) / 0.34f).coerceIn(0f, 1f)
                val lit = day * day * (3 - 2 * day)
                val night = 1 - lit
                val edge = 1 - z
                val air = edge * edge * edge
                val face = 0.45f + 0.55f * z
                var r = mix(mix(4f, 11f, land), mix(14f, 74f, land), lit) * face
                var g = mix(mix(12f, 24f, land), mix(62f, 122f, land), lit) * face
                var b = mix(mix(30f, 40f, land), mix(128f, 104f, land), lit) * face
                val glow = lamp * night * (0.35f + 0.65f * z)
                r += 255f * glow; g += 178f * glow; b += 86f * glow
                val line = coast * (0.30f + 0.5f * lit) * z
                r += 60f * line; g += 170f * line; b += 235f * line
                r += 50f * air; g += 150f * air; b += 255f * air
                // The rim is softened over a pixel and a half.
                val a = ((1f - sqrt(rr)) * radius / 1.5f).coerceIn(0f, 1f)
                buf[at++] = ((a * 255).toInt() shl 24) or (cut(r * a) shl 16) or (cut(g * a) shl 8) or cut(b * a)
            }
        }
        val out = bmp ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { bmp = it }
        // The rows are already multiplied by their alpha: a buffer copy keeps them so.
        for (i in buf.indices) { val p = buf[i]; buf[i] = (p and 0xFF00FF00.toInt()) or (p and 0xFF shl 16) or (p ushr 16 and 0xFF) }
        out.copyPixelsFromBuffer(java.nio.IntBuffer.wrap(buf))
        return out
    }

    /** Another one of the same world, to be drawn on by another thread. */
    fun twin() = LiftOffGlobe(tex, side)

    /** Drawn a few times for nobody: the first ones take the phone many times longer, and on the dash they would be leaps. */
    fun warm(bw: Int, bh: Int) {
        val until = android.os.SystemClock.elapsedRealtime() + 1_500
        for (i in 0 until 40) {
            if (android.os.SystemClock.elapsedRealtime() > until) break
            draw(bw, bh, bw / 2f, bh / 2f, bh * (0.3f + i * 0.035f), i * 2.0 - 30, i * 9.0, -20.0, 40.0)
        }
    }

    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun cut(v: Float) = if (v >= 255f) 255 else v.toInt()

    companion object {
        /** Row of the flat world for each sine of the latitude. */
        private val ROWS = FloatArray(2048) { i ->
            val s = (i / 1023.5 - 1).coerceIn(-0.9962, 0.9962)
            (0.5 - ln((1 + s) / (1 - s)) / (4 * PI)).coerceIn(0.0, 1.0).toFloat()
        }

        fun load(ctx: Context): LiftOffGlobe? = try {
            val b = BitmapFactory.decodeResource(ctx.resources, R.raw.liftoff_world, BitmapFactory.Options().apply { inScaled = false })
            val px = IntArray(b.width * b.height)
            b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            val side = b.width
            b.recycle()
            LiftOffGlobe(px, side)
        } catch (e: Exception) { LogBus.log("[LIFTOFF] no globe: $e"); null } catch (_: OutOfMemoryError) { null }
    }
}
