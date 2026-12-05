// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/**
 * Diagnostic only, no behaviour change. 368G green screen when the phone screen turns off: there are no
 * logs of it yet, so on every screen off / on / unlock this writes one [GREEN] snapshot, then again
 * after [GreenDiagFormat.FOLLOW_UPS_MS]: screen state, wake and Wi-Fi locks, the encoder side
 * (pause/resume, keyframe asked / encoded / served) and the Android Auto decoder.
 * Lives while a [VideoPipeline] runs (registered in start, removed in stop).
 */
object ScreenDiag {
    /** Locks of the streaming service, set by AndroidAutoService while it runs. */
    @Volatile var locks: (() -> String)? = null
    /** The Android Auto decoder's state, set by AaReceiver while it runs. */
    @Volatile var decoder: (() -> String)? = null

    private val main = Handler(Looper.getMainLooper())
    private var receiver: BroadcastReceiver? = null
    private var pipeline: java.lang.ref.WeakReference<VideoPipeline>? = null
    private var appCtx: Context? = null

    fun attach(ctx: Context, vp: VideoPipeline) = main.post {
        pipeline = java.lang.ref.WeakReference(vp)
        if (receiver != null) return@post
        val app = ctx.applicationContext
        appCtx = app
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val what = when (i.action) {
                    Intent.ACTION_SCREEN_OFF -> "off"
                    Intent.ACTION_SCREEN_ON -> "on"
                    Intent.ACTION_USER_PRESENT -> "unlocked"
                    else -> return
                }
                main.removeCallbacksAndMessages(TOKEN)
                snapshot("screen $what")
                for (d in GreenDiagFormat.FOLLOW_UPS_MS) {
                    main.postAtTime({ snapshot("screen $what +${d / 1000}s") }, TOKEN, SystemClock.uptimeMillis() + d)
                }
            }
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            // System broadcasts: no export flag needed, but API 33+ wants one on dynamic receivers.
            if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(r, f)
            receiver = r
        } catch (e: Exception) {
            LogBus.log("[GREEN] screen receiver failed: $e")
        }
    }

    fun detach(vp: VideoPipeline) = main.post {
        if (pipeline?.get() !== vp) return@post
        pipeline = null
        main.removeCallbacksAndMessages(TOKEN)
        receiver?.let { r -> try { appCtx?.unregisterReceiver(r) } catch (_: Exception) {} }
        receiver = null
    }

    private val TOKEN = Any()

    private fun snapshot(why: String) {
        try {
            val ctx = appCtx
            val pm = ctx?.getSystemService(PowerManager::class.java)
            val interactive = try { pm?.isInteractive } catch (_: Exception) { null }
            val idle = try { pm?.isDeviceIdleMode } catch (_: Exception) { null }
            val vp = pipeline?.get()
            LogBus.log(
                "[GREEN] $why · interactive=$interactive doze=$idle" +
                    " · locks: ${locks?.invoke() ?: "no AA service"} mirrorWake=${ProjectionService.keepScreenDiag()}" +
                    " · enc: ${vp?.greenDiag() ?: "no pipeline"}" +
                    " · dec: ${decoder?.invoke() ?: "no AA decoder"}",
            )
        } catch (e: Exception) {
            LogBus.log("[GREEN] snapshot failed: $e")
        }
    }
}
