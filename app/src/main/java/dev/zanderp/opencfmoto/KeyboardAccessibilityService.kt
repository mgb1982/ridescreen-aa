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

    /**
     * Android Auto opens a new projection display at session start and on every AA app switch, and
     * the display it opens becomes the top-focused one: keys then go there and skip the
     * accessibility filter. Hand the focus back to the phone's display shortly after.
     */
    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = maybeReclaim("display $displayId added")
        override fun onDisplayChanged(displayId: Int) {}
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
        LogBus.log("[PAD] keyboard accessibility service on")
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displays)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.device?.isExternal != true) return false
        if (RemotePad.teachListener == null && MediaButtonBridge.instance == null) return false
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
