// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent

/**
 * Pair a Bluetooth gamepad / ring / keypad and treat its keys as handlebar gestures.
 * AVRCP remotes already reach [MediaButtonBridge] via MediaSession. This path is HID
 * (D-pad / BUTTON_A) captured from a focused activity.
 */
object RemotePad {
    private const val PREFS = "opencfmoto_remote_pad"
    private const val KEY_ON = "remote_pad_on"
    private const val KEY_MAP = "remote_pad_map"

    @Volatile var teachListener: ((KeyEvent) -> Boolean)? = null

    /**
     * A key that stands for Select (Enter, OK, BUTTON_A…) tells a tap from a hold, like the OK button on
     * the handlebar: a tap is Select (sent on release), a hold of [HOLD_MS] is "Select (hold)" — Home by
     * default — so a keyboard or a 5-key remote can always get back to Android Auto's app list.
     */
    private const val HOLD_MS = 600L
    private val main = Handler(Looper.getMainLooper())
    private var holdKey = 0
    private var holdFired = false
    private const val DOUBLE_TAP_MS = 450L
    private var lastMediaOkTap = 0L
    private val holdRunnable = Runnable {
        holdFired = true
        LogBus.log("[PAD] ${KeyEvent.keyCodeToString(holdKey)} held → ${ButtonGesture.SELECT_LONG.label}")
        MediaButtonBridge.injectGesture(ButtonGesture.SELECT_LONG)
    }

    fun enabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_ON, true)

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ON, on).apply()
    }

    /** Consume a HID key if it should stand in for a handlebar press. */
    fun consume(ctx: Context, event: KeyEvent): Boolean {
        teachListener?.let { if (it(event)) return true }
        val down = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        if (!enabled(ctx)) return false
        if (!ButtonMode.isControlAa(ctx)) return false
        if (!isExternalPad(event)) return false
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        if (event.repeatCount > 0 && event.action == KeyEvent.ACTION_DOWN) return true
        // A taught key wins, even for the arrows; untaught arrows stay plain D-pad moves.
        val custom = loadMap(ctx)[event.keyCode]
        val action = if (custom == null) keyboardAction(event) ?: dpadAction(event.keyCode) ?: mediaRemoteAction(event) else null
        val gesture = custom ?: if (action == null) defaultGesture(event.keyCode) ?: mediaRemoteGesture(event) else null
        if (action == null && gesture == null) return false
        if (gesture == ButtonGesture.SELECT_PRESS) {
            if (down) {
                main.removeCallbacks(holdRunnable)
                holdKey = event.keyCode
                holdFired = false
                main.postDelayed(holdRunnable, HOLD_MS)
            } else if (event.action == KeyEvent.ACTION_UP && event.keyCode == holdKey) {
                main.removeCallbacks(holdRunnable)
                holdKey = 0
                // Media remotes (BT009) send DOWN+UP at once however long the key is held, so a
                // hold can't reach Home: a quick second tap of their OK key does instead.
                val doubleTap = custom == null && mediaRemoteGesture(event) != null &&
                    event.eventTime - lastMediaOkTap < DOUBLE_TAP_MS
                lastMediaOkTap = if (doubleTap) 0L else event.eventTime
                if (!holdFired && doubleTap) {
                    LogBus.log("[PAD] ${KeyEvent.keyCodeToString(event.keyCode)} double tap → ${ButtonGesture.SELECT_LONG.label}")
                    MediaButtonBridge.injectGesture(ButtonGesture.SELECT_LONG)
                } else if (!holdFired) {
                    LogBus.log("[PAD] ${KeyEvent.keyCodeToString(event.keyCode)} → ${gesture.label}" +
                        if (MediaButtonBridge.instance == null) " (but the button bridge is not running!)" else "")
                    MediaButtonBridge.injectGesture(gesture)
                }
            }
            return true
        }
        if (down) {
            LogBus.log("[PAD] ${KeyEvent.keyCodeToString(event.keyCode)} → ${action?.label ?: gesture?.label}" +
                if (MediaButtonBridge.instance == null) " (but the button bridge is not running!)" else "")
            if (action != null) MediaButtonBridge.injectAction(action)
            else if (gesture != null) MediaButtonBridge.injectGesture(gesture)
        }
        return true
    }

    fun gestureFor(ctx: Context, keyCode: Int): ButtonGesture? {
        val custom = loadMap(ctx)[keyCode]
        if (custom != null) return custom
        return defaultGesture(keyCode)
    }

    fun teach(ctx: Context, keyCode: Int, gesture: ButtonGesture) {
        val map = loadMap(ctx).toMutableMap()
        map[keyCode] = gesture
        saveMap(ctx, map)
    }

    fun clearMap(ctx: Context) {
        prefs(ctx).edit().remove(KEY_MAP).apply()
    }

    /**
     * On a typing keyboard ▲/▼ turn the knob instead: in Android Auto's rotary model the knob steps
     * through items (app icons, list rows) one by one, while the D-pad only jumps between screen
     * areas. ◀/▶ stay D-pad. Gamepads and remotes keep plain D-pad arrows.
     */
    private fun keyboardAction(event: KeyEvent): ButtonAction? {
        if (!isTypingKeyboard(event)) return null
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> ButtonAction.KNOB_BACK
            KeyEvent.KEYCODE_DPAD_DOWN -> ButtonAction.KNOB_FORWARD
            else -> null
        }
    }

    /**
     * Cheap 5-key handlebar remotes (e.g. "BT009") are HID keyboards that only send media keys:
     * Vol+ / Next / Vol− / Prev around Play/Pause. During a session Vol± turn the knob (item by item,
     * like a keyboard's ▲/▼), Prev/Next are D-pad ◀/▶ and Play/Pause is Select (tap) / Home (double tap).
     */
    private fun mediaRemoteAction(event: KeyEvent): ButtonAction? {
        if (isTypingKeyboard(event)) return null
        return when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> ButtonAction.KNOB_BACK
            KeyEvent.KEYCODE_VOLUME_DOWN -> ButtonAction.KNOB_FORWARD
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> ButtonAction.DPAD_LEFT
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> ButtonAction.DPAD_RIGHT
            else -> null
        }
    }

    private fun mediaRemoteGesture(event: KeyEvent): ButtonGesture? {
        if (isTypingKeyboard(event)) return null
        return when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK -> ButtonGesture.SELECT_PRESS
            else -> null
        }
    }

    private fun isTypingKeyboard(event: KeyEvent): Boolean {
        val dev = event.device ?: return false
        if (dev.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC) return false
        val src = event.source
        return src and InputDevice.SOURCE_GAMEPAD != InputDevice.SOURCE_GAMEPAD &&
            src and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK
    }

    fun dpadAction(keyCode: Int): ButtonAction? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> ButtonAction.DPAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> ButtonAction.DPAD_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> ButtonAction.DPAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> ButtonAction.DPAD_RIGHT
        else -> null
    }

    fun defaultGesture(keyCode: Int): ButtonGesture? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1,
        KeyEvent.KEYCODE_BUTTON_THUMBL -> ButtonGesture.NAV_BACK
        KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_BUTTON_THUMBR -> ButtonGesture.NAV_FWD
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_BUTTON_A,
        KeyEvent.KEYCODE_BUTTON_START,
        KeyEvent.KEYCODE_ENTER -> ButtonGesture.SELECT_PRESS
        KeyEvent.KEYCODE_BUTTON_B,
        KeyEvent.KEYCODE_ESCAPE,
        KeyEvent.KEYCODE_BACK -> ButtonGesture.SELECT_DOUBLE
        KeyEvent.KEYCODE_BUTTON_X,
        KeyEvent.KEYCODE_HOME -> ButtonGesture.SELECT_LONG
        else -> null
    }

    fun isExternalPad(event: KeyEvent): Boolean {
        val dev = event.device ?: return false
        if (dev.isVirtual) return false
        val src = event.source
        return src and InputDevice.SOURCE_GAMEPAD != 0 ||
            src and InputDevice.SOURCE_DPAD != 0 ||
            src and InputDevice.SOURCE_JOYSTICK != 0 ||
            (src and InputDevice.SOURCE_KEYBOARD != 0 && !dev.isVirtual)
    }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun loadMap(ctx: Context): Map<Int, ButtonGesture> {
        val raw = prefs(ctx).getString(KEY_MAP, null) ?: return emptyMap()
        val out = mutableMapOf<Int, ButtonGesture>()
        raw.split(';').forEach { part ->
            val bits = part.split('=')
            if (bits.size != 2) return@forEach
            val code = bits[0].toIntOrNull() ?: return@forEach
            val g = ButtonGesture.entries.firstOrNull { it.id == bits[1] } ?: return@forEach
            out[code] = g
        }
        return out
    }

    private fun saveMap(ctx: Context, map: Map<Int, ButtonGesture>) {
        val raw = map.entries.joinToString(";") { "${it.key}=${it.value.id}" }
        prefs(ctx).edit().putString(KEY_MAP, raw).apply()
    }
}
