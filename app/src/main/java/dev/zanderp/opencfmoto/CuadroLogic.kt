// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Pure decisions of the "Cuadro" screen ([HudViewActivity]); no Android types so they are unit-tested. */
object CuadroLogic {
    /** Movement allowed between finger down and up for a gesture to still count as a tap. */
    const val TAP_SLOP_DP = 12f

    enum class Mode { ANDROID_AUTO, DASHBOARD, MAP }

    /** Which selector button is lit: the dashboard when the rider wants it, else what is under it ([map]: our own map). */
    fun selectedMode(dashboardWanted: Boolean, map: Boolean = false): Mode = when {
        dashboardWanted -> Mode.DASHBOARD
        map -> Mode.MAP
        else -> Mode.ANDROID_AUTO
    }

    /** Android Auto needs its live pipeline; "Map" is always available. */
    fun modeButtonsEnabled(connected: Boolean): Boolean = connected

    /** The dashboard goes over Android Auto or over our own map, whichever is on the dash. */
    fun dashboardEnabled(connected: Boolean, mapOnDash: Boolean): Boolean = connected || mapOnDash

    /** Without a bike and without a phone map session, the screen shows the dash preview with sample data. */
    fun showOfflinePreview(connected: Boolean, mapPreviewActive: Boolean): Boolean = !connected && !mapPreviewActive

    /** Where a touch gesture goes, decided at finger down and kept until it ends. */
    enum class Target { ANDROID_AUTO, DASHBOARD, LEGACY, NONE }

    /**
     * [hitKnown]: the compositor says the preview mirrors the dash. [onAndroidAuto]: the touch is on the
     * Android Auto window. Unknown mirror: the plain Android Auto mapping (LEGACY).
     */
    fun target(hitKnown: Boolean, onAndroidAuto: Boolean, insideDash: Boolean = true): Target = when {
        !hitKnown -> Target.LEGACY
        onAndroidAuto -> Target.ANDROID_AUTO
        !insideDash -> Target.NONE      // black bars around the picture, or a welcome card: nothing happens
        else -> Target.DASHBOARD
    }

    /** True when the finger stayed within [slopPx] of where it went down. */
    fun isTap(downX: Float, downY: Float, upX: Float, upY: Float, slopPx: Float): Boolean {
        val dx = upX - downX
        val dy = upY - downY
        return dx * dx + dy * dy <= slopPx * slopPx
    }
}
