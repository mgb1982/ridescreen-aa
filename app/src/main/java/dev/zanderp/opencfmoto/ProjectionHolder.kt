package dev.zanderp.opencfmoto

import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.view.Surface

/**
 * Holds the active MediaProjection (full-screen capture) for the video pipeline to pick up.
 * Null = "render our own Presentation" mode; non-null = "mirror the whole device screen".
 *
 * Its virtual display lives here and not in the pipeline (3.2): Android 14+ allows one per consent, and the pipeline is
 * made again each time the bike's Wi-Fi comes back. The second one used to be refused and the dash stayed black until
 * the rider gave the permission again.
 */
object ProjectionHolder {
    @Volatile var projection: MediaProjection? = null
        set(value) {
            if (value !== field) releaseDisplay()
            field = value
        }

    private var display: VirtualDisplay? = null
    private var output: Surface? = null

    /** Size of the last capture (null until there is one): a pipeline made again starts from it. */
    @Volatile var captureSize: Pair<Int, Int>? = null

    private var watched: MediaProjection? = null

    /**
     * Tells [onEnded] (once, on the main thread) that Android ended [p] and not us: the rider did it from the system's
     * notice, or the phone was locked (Android 15+ ends it then). Also while no pipeline is up, waiting for the bike.
     */
    fun watchEnd(p: MediaProjection, main: Handler, onEnded: () -> Unit) {
        if (watched === p) return
        watched = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (projection !== p) return   // ended by us: the holder is cleared first
                projection = null
                onEnded()
            }
        }, main)
    }

    /** Shows the capture on [surface], with the display there is or else with the one [create] makes. */
    @Synchronized
    fun attach(surface: Surface, w: Int, h: Int, density: Int, create: () -> VirtualDisplay?): VirtualDisplay? {
        val d = display
        captureSize = w to h
        output = surface
        if (d != null) {
            d.resize(w, h, density)
            d.surface = surface
            return d
        }
        return create().also { display = it }
    }

    /** The pipeline that was drawing on [surface] ends. Does nothing if another one has taken over by then. */
    @Synchronized
    fun detach(surface: Surface?) {
        if (surface == null || output !== surface) return
        output = null
        try { display?.surface = null } catch (_: Exception) {}
    }

    @Synchronized
    private fun releaseDisplay() {
        try { display?.release() } catch (_: Exception) {}
        display = null
        output = null
        captureSize = null
    }
}
