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
internal class LiftOffFilm(private val ctx: Context, val w: Int, val h: Int, private val style: String, val cams: List<LiftOffPlan.Cam>, val fps: Int = LiftOffPlan.FPS, private val store: LiftOffStore? = null) {
    /** The welcome's: first every other picture, enough to be seen, and then the ones between. */
    private val order: IntArray = LiftOffPlan.order(cams.size, store != null)
    /** How many make a film that can be seen. */
    val enough: Int = if (store != null) (cams.size + 1) / 2 else cams.size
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
        val s = store
        if (s == null) { film(); return }
        // The one made here another day will do.
        pack.execute {
            val old = try { s.load(this) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            if (old != null) {
                for (i in shots.indices) shots[i] = old[i]
                startedAt = SystemClock.elapsedRealtime()
                done = cams.size
                LogBus.log("[LIFTOFF] film of ${cams.size} pictures kept from before")
            } else main.post { if (!cancelled) film() }
        }
    }

    private fun film() {
        AppHttp.ensureCellularUplink()
        try {
            org.maplibre.android.MapLibre.getInstance(ctx.applicationContext)
            try { org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(AppHttp.mapLibreOkHttpClient()) } catch (_: Exception) {}
            startedAt = SystemClock.elapsedRealtime()
            snapper = MapSnapshotter(ctx.applicationContext, MapSnapshotter.Options(w, h).withPixelRatio(1f).withLogo(false).withAttribution(false)
                .withStyleBuilder(org.maplibre.android.maps.Style.Builder().fromJson(style)).withCameraPosition(position(cams[order[0]])))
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
            val to = store
            if (to != null) pack.execute { try { to.save(this, shots) } catch (e: Exception) { LogBus.log("[LIFTOFF] film not kept: $e") } }
            return
        }
        try {
            s.setCameraPosition(position(cams[order[i]]))
            s.start({ shot ->
                if (cancelled) return@start
                val bmp = shot.bitmap
                pack.execute {
                    try {
                        val out = ByteArrayOutputStream(64 * 1024)
                        bmp.compress(Bitmap.CompressFormat.JPEG, 86, out)
                        shots[order[i]] = out.toByteArray()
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

    /** The last few taken out of their boxes. */
    private val open = LinkedHashMap<Int, Bitmap>()

    /** Which picture there is at [i] or, the latest, before it; -1 when there is none at all. */
    fun before(i: Int): Int { var k = minOf(i, cams.size - 1); while (k >= 0 && shots[k] == null) k--; return k }

    @Synchronized fun picture(k: Int): Bitmap? {
        open[k]?.let { return it }
        val data = shots.getOrNull(k) ?: return null
        val b = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return null
        while (open.size >= 3) open.remove(open.keys.first())
        open[k] = b
        return b
    }
}
