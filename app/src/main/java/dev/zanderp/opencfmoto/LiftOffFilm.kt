// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.snapshotter.MapSnapshotter

/**
 * The filmed part of "Lift-off": every picture is drawn by MapLibre beforehand and kept as a JPEG in memory. A live map
 * diving from space to a street would show grey squares while its tiles come; this way it never does, and it is the same
 * over Android Auto, where there is no map of ours to move. Main thread, except [frame].
 */
internal class LiftOffFilm(private val ctx: Context, val w: Int, val h: Int, private val style: String, val cams: List<LiftOffPlan.Cam>) {
    private val shots = arrayOfNulls<ByteArray>(cams.size)
    private var snapper: MapSnapshotter? = null
    private val pack = Executors.newSingleThreadExecutor { r -> Thread(r, "liftoff-film").apply { isDaemon = true } }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var startedAt = 0L
    @Volatile var done = 0
        private set
    @Volatile var failed = false
        private set
    @Volatile var cancelled = false
        private set
    /** Milliseconds each picture has taken so far. */
    val pace: Double get() = if (done == 0) 1000.0 else (SystemClock.elapsedRealtime() - startedAt).toDouble() / done

    fun start() {
        AppHttp.ensureCellularUplink()
        try {
            org.maplibre.android.MapLibre.getInstance(ctx.applicationContext)
            try { org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(AppHttp.mapLibreOkHttpClient()) } catch (_: Exception) {}
            startedAt = SystemClock.elapsedRealtime()
            snapper = MapSnapshotter(ctx.applicationContext, MapSnapshotter.Options(w, h).withPixelRatio(1f).withLogo(false).withAttribution(false)
                .withStyleBuilder(org.maplibre.android.maps.Style.Builder().fromJson(style)).withCameraPosition(position(cams[0])))
            shoot(0)
        } catch (e: Exception) { fail(e.toString()) }
    }

    private fun position(c: LiftOffPlan.Cam): CameraPosition =
        CameraPosition.Builder().target(LatLng(c.lat, c.lon)).zoom(c.zoom).bearing(c.bearing).tilt(c.tilt).build()

    private fun shoot(i: Int) {
        val s = snapper ?: return
        if (cancelled) return
        if (i >= cams.size) {
            LogBus.log("[LIFTOFF] film of ${cams.size} pictures ready, ${pace.toInt()} ms each, ${shots.sumOf { it?.size ?: 0 } / 1024} KB")
            snapper = null
            return
        }
        try {
            s.setCameraPosition(position(cams[i]))
            s.start({ shot ->
                if (cancelled) return@start
                val bmp = shot.bitmap
                pack.execute {
                    try {
                        val out = ByteArrayOutputStream(64 * 1024)
                        bmp.compress(Bitmap.CompressFormat.JPEG, 86, out)
                        shots[i] = out.toByteArray()
                        done = i + 1
                    } catch (e: Throwable) { failed = true }
                }
                main.post { shoot(i + 1) }   // it only counts as finished once this call returns
            }, { why -> fail(why) })
        } catch (e: Exception) { fail(e.toString()) }
    }

    private fun fail(why: String) {
        if (cancelled || failed) return
        failed = true
        LogBus.log("[LIFTOFF] no film after $done pictures: ${why.take(120)}")
        cancel()
    }

    fun cancel() {
        cancelled = true
        try { snapper?.cancel() } catch (_: Exception) {}
        snapper = null
        pack.shutdown()
    }

    // ---- playing: the dash and the phone ask for about the same picture at about the same time

    private var heldAt = -1
    private var held: Bitmap? = null

    /** The picture [i], or the latest one there is before it; null when there is none at all. Any thread. */
    @Synchronized fun frame(i: Int): Bitmap? {
        var k = minOf(i, cams.size - 1, done - 1)
        while (k >= 0 && shots[k] == null) k--
        if (k < 0) return null
        if (k == heldAt) return held
        val data = shots[k] ?: return held
        val b = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return held
        heldAt = k
        held = b
        return b
    }
}
