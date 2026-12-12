// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Optional (GitHub build only): reads keys from an EXTERNAL keyboard / remote even when RideScreen
 * has no window focus. Without it, Android hands the keyboard to whichever window is focused —
 * often Android Auto's own projection display — and taught keys never reach [RemotePad].
 *
 * Only acts while the button bridge runs (a dash session) or while a key is being taught; every
 * other key, and every key from the phone itself, passes through untouched.
 */
class KeyboardAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastReclaim = 0L

    // ── Keep the phone asleep ────────────────────────────────────────────────────────────────────
    // Android wakes the screen for every external-keyboard key before any app sees the key, and it
    // can't be stopped without root. In a pocket, a lit screen means stray touches. So: if the screen
    // was off when a remote key came in, act on the dash as usual, then lock the phone again.
    // A screen the rider turned on themselves (power button, unlock) is left alone.

    // Screen state comes from the phone display's own state (DisplayListener), not from the
    // SCREEN_OFF / SCREEN_ON broadcasts: on the Fold those arrive seconds late, often after the
    // remote key has already woken the screen again.

    /** True from the moment the phone's display goes dark (off / AOD) until the rider wakes it. */
    private var asleep = false
    private var lastExternalKey = 0L
    private var lastDisplayOn: Boolean? = null
    private val relock = Runnable {
        if (!asleep || MediaButtonBridge.instance == null) return@Runnable
        val ok = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        LogBus.log(if (ok) "[PAD] remote key woke the phone — locked it again" else "[PAD] couldn't lock the phone again")
    }

    private fun phoneDisplayOn(): Boolean =
        getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON

    private fun onPhoneDisplayChanged() {
        val on = phoneDisplayOn()
        if (on == lastDisplayOn) return
        lastDisplayOn = on
        if (MediaButtonBridge.instance != null) LogBus.log("[PAD] phone screen ${if (on) "on" else "off"}")
        if (!on) {
            asleep = true
            handler.removeCallbacks(relock)
            return
        }
        // Lit again. A wake with no external key around it was the rider's own: stop re-locking.
        val at = SystemClock.elapsedRealtime()
        handler.postDelayed({
            if (lastDisplayOn == true && kotlin.math.abs(lastExternalKey - at) > KEY_WAKE_WINDOW_MS) {
                if (asleep) LogBus.log("[PAD] screen on by the rider — no re-lock")
                asleep = false
            }
        }, KEY_WAKE_WINDOW_MS)
    }

    /**
     * Android Auto opens a new projection display at session start and on every AA app switch, and
     * the display it opens becomes the top-focused one: keys then go there and skip the
     * accessibility filter. Hand the focus back to the phone's display shortly after.
     */
    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = maybeReclaim("display $displayId added")
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) onPhoneDisplayChanged()
        }
        override fun onDisplayRemoved(displayId: Int) {}
    }

    private fun maybeReclaim(why: String) {
        if (MediaButtonBridge.instance == null) return
        handler.postDelayed({
            val now = SystemClock.elapsedRealtime()
            if (MediaButtonBridge.instance == null || now - lastReclaim < 1500) return@postDelayed
            lastReclaim = now
            try {
                startActivity(
                    Intent(this, FocusTrampolineActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION,
                    ),
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle(),
                )
                LogBus.log("[PAD] keyboard focus back to the phone ($why)")
            } catch (e: Exception) {
                LogBus.log("[PAD] couldn't take the keyboard focus back: $e")
            }
        }, 800)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(displays, handler)
        lastDisplayOn = phoneDisplayOn()
        asleep = lastDisplayOn == false
        LogBus.log("[PAD] keyboard accessibility service on (screen ${if (asleep) "off" else "on"})")
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displays)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.device?.isExternal != true) return false
        if (RemotePad.teachListener == null && MediaButtonBridge.instance == null) return false
        lastExternalKey = SystemClock.elapsedRealtime()
        if (asleep && MediaButtonBridge.instance != null) {
            // Wait for the last key of a burst (and its UP) before locking.
            handler.removeCallbacks(relock)
            handler.postDelayed(relock, RELOCK_DELAY_MS)
        }
        return try {
            RemotePad.consume(this, event)
        } catch (e: Exception) {
            LogBus.log("[PAD] accessibility key error: $e")
            false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        private const val RELOCK_DELAY_MS = 700L
        private const val KEY_WAKE_WINDOW_MS = 1500L

        /** True when this build declares the service (GitHub flavour). */
        fun available(ctx: Context): Boolean =
            ctx.packageManager.queryIntentServices(
                Intent("android.accessibilityservice.AccessibilityService").setPackage(ctx.packageName), 0,
            ).isNotEmpty()

        fun enabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, KeyboardAccessibilityService::class.java).flattenToString()
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { it.equals(me, ignoreCase = true) }
        }

        fun openSettings(ctx: Context) {
            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
