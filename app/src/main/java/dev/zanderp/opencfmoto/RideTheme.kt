// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The colours of the app, which follow the rider's bike: a body paint (it only tints the dark backgrounds) and a
 * detail colour (light, with dark text on it). Two closed lists, so that every pair reads well; a free colour picker
 * could not promise that. Same ids and values as the iPhone app (its RideTheme.swift), so a backup or a screenshot
 * means the same on both.
 */
enum class RideBody(
    val id: String, val ground: Int, val surface: Int, val surfaceHigh: Int, val outline: Int, val glow: Int, val swatch: Int,
    val style: Int, val nameRes: Int,
) {
    GREEN("green", 0x1A231D, 0x243028, 0x2D3B31, 0x3D4F42, 0x2A3A30, 0x3F5A47, R.style.ThemeOverlay_Rs_Body_Green, R.string.theme_body_green),
    BLACK("black", 0x141414, 0x1F1F1F, 0x2A2A2A, 0x3A3A3A, 0x262626, 0x1F1F1F, R.style.ThemeOverlay_Rs_Body_Black, R.string.theme_body_black),
    BLUE("blue", 0x111A24, 0x1A2633, 0x223141, 0x33475C, 0x1E2D3D, 0x27425F, R.style.ThemeOverlay_Rs_Body_Blue, R.string.theme_body_blue),
    GREY("grey", 0x1C1D1F, 0x27292C, 0x313437, 0x44484D, 0x2D3033, 0x5A5F66, R.style.ThemeOverlay_Rs_Body_Grey, R.string.theme_body_grey),
    BURGUNDY("burgundy", 0x221518, 0x2E1D21, 0x3A262B, 0x523840, 0x372228, 0x6A2A36, R.style.ThemeOverlay_Rs_Body_Burgundy, R.string.theme_body_burgundy),
    ;
    companion object { fun of(id: String?): RideBody = entries.firstOrNull { it.id == id } ?: GREEN }
}

enum class RideAccent(
    val id: String, val color: Int, val dark: Int, val on: Int, val danger: Int, val style: Int, val nameRes: Int,
) {
    GOLD("gold", 0xD1A955, 0xA9873E, 0x18211A, 0xFF6B5E, R.style.ThemeOverlay_Rs_Accent_Gold, R.string.theme_accent_gold),
    /** With red details an error would look like the accent: danger is amber here. */
    RED("red", 0xFF6257, 0xCC4E45, 0x1A0A08, 0xFFB020, R.style.ThemeOverlay_Rs_Accent_Red, R.string.theme_accent_red),
    ORANGE("orange", 0xFF8A3D, 0xCC6C2E, 0x1E1206, 0xFF6B5E, R.style.ThemeOverlay_Rs_Accent_Orange, R.string.theme_accent_orange),
    LIME("lime", 0xB6E04C, 0x8FB23A, 0x141A08, 0xFF6B5E, R.style.ThemeOverlay_Rs_Accent_Lime, R.string.theme_accent_lime),
    SILVER("silver", 0xC9D3DC, 0x9FA9B2, 0x111A24, 0xFF6B5E, R.style.ThemeOverlay_Rs_Accent_Silver, R.string.theme_accent_silver),
    ;
    companion object { fun of(id: String?): RideAccent = entries.firstOrNull { it.id == id } ?: GOLD }
}

data class RideTheme(val body: RideBody, val accent: RideAccent) {
    companion object {
        val standard = RideTheme(RideBody.GREEN, RideAccent.GOLD)
        /** The ready-made pairs, in the order the picker shows them. */
        val presets = listOf(
            standard,
            RideTheme(RideBody.BLACK, RideAccent.RED),
            RideTheme(RideBody.BLUE, RideAccent.SILVER),
            RideTheme(RideBody.GREY, RideAccent.ORANGE),
            RideTheme(RideBody.BLACK, RideAccent.LIME),
            RideTheme(RideBody.BURGUNDY, RideAccent.GOLD),
        )
        const val TEXT = 0xF1F4EC
        const val SECONDARY = 0xAEBAAA

        /** WCAG contrast of two 0xRRGGBB colours, 1..21. */
        fun contrast(a: Int, b: Int): Double {
            val la = luminance(a); val lb = luminance(b)
            return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
        }

        private fun luminance(rgb: Int): Double {
            fun ch(v: Int): Double { val c = (v and 0xFF) / 255.0; return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * ch(rgb shr 16) + 0.7152 * ch(rgb shr 8) + 0.0722 * ch(rgb)
        }
    }
}

/** The detail colour as the bike's dash would draw it ("use it on the dash too": not wired yet on Android). */
object DashThemeLink {
    const val DAY_GROUND = 0xF5F5F0
    const val DAY_CONTRAST = 3.0

    /** At night the colour as it is; by day its dark variant, shaded until a gauge drawn with it reads on the light dash. */
    fun accentRgb(accent: RideAccent, dark: Boolean): Int {
        if (dark) return accent.color
        var rgb = accent.dark
        var steps = 0
        while (RideTheme.contrast(rgb, DAY_GROUND) < DAY_CONTRAST && steps < 16) { rgb = shade(rgb, 0.92); steps++ }
        return rgb
    }

    private fun shade(rgb: Int, f: Double): Int {
        fun ch(shift: Int) = (((rgb shr shift) and 0xFF) * f).roundToInt().coerceIn(0, 255)
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** What is kept: two ids. An unknown or missing one falls back to the standard part of that key alone. */
object RideThemeStore {
    private const val PREFS = "ui_theme"
    const val KEY_BODY = "ui.theme.body"
    const val KEY_ACCENT = "ui.theme.accent"

    @Volatile var current: RideTheme = RideTheme.standard
        private set
    /** Grows with every change: a screen created with an older one is created again. */
    @Volatile var revision = 0
        private set

    fun read(body: String?, accent: String?) = RideTheme(RideBody.of(body), RideAccent.of(accent))

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        current = read(p.getString(KEY_BODY, null), p.getString(KEY_ACCENT, null))
    }

    /** Returns false (and changes nothing) when it is the theme already in use. */
    fun apply(ctx: Context, theme: RideTheme): Boolean {
        if (theme == current) return false
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_BODY, theme.body.id).putString(KEY_ACCENT, theme.accent.id).apply()
        current = theme
        revision++
        return true
    }

    /** Which [revision] each screen was created with. */
    private val applied = java.util.WeakHashMap<Activity, Int>()

    /**
     * Home holds the steps of a connect that is under way (the delayed Android Auto trigger, the permission or Wi‑Fi
     * answer it waits for): created again then, they would be lost. Once projecting nothing of the link is its own
     * (see [BikeLink]), so it can be created again like any other screen.
     */
    internal fun mayRecreate(isHome: Boolean, phase: Phase): Boolean = !(isHome && phase.busy)

    /** Creates [activity] again if its colours are old. Home also asks when a connect ends (MainActivity.renderStatus). */
    fun recreateIfOld(activity: Activity) {
        if ((applied[activity] ?: revision) == revision) return
        if (!mayRecreate(activity is MainActivity, ConnectionState.phase)) return
        applied[activity] = revision   // asked once: the old screen is still here for a moment
        activity.recreate()
    }

    /**
     * Every screen gets the two overlays before it is created, and is created again when it comes back to the front
     * with an older theme. Translucent hosts and the screens of other themes take the overlays too: they only set
     * the colour attributes.
     */
    fun install(app: Application) {
        load(app)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                overlay(activity, current)
                applied[activity] = revision
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
                lightIcons(activity)
                // A screen that stays through a turn of the phone gets the phone's own icon colours back from enableEdgeToEdge().
                (activity as? ComponentActivity)?.addOnConfigurationChangedListener {
                    activity.window.decorView.post { lightIcons(activity) }
                }
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) = recreateIfOld(activity)
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) { applied.remove(activity) }
        })
    }

    /**
     * The clock and icons of the system bars, light: every background of ours is dark, whatever the phone's own mode.
     * enableEdgeToEdge() follows the phone, so in light mode they came out black on dark green. A screen that lets the
     * one behind show through keeps that one's.
     */
    internal fun lightIcons(activity: Activity) {
        if (!activity.javaClass.name.startsWith("dev.zanderp.opencfmoto.")) return
        val a = activity.theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
        val translucent = try { a.getBoolean(0, false) } finally { a.recycle() }
        if (translucent) return
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    /** Puts the colours of [theme] on [ctx]'s theme (a screen, or a preview wrapped in its own context). */
    fun overlay(ctx: Context, theme: RideTheme) {
        ctx.theme.applyStyle(theme.body.style, true)
        ctx.theme.applyStyle(theme.accent.style, true)
    }
}

/** A colour of colors.xml as the theme of [ctx] has it; a context without the theme (a widget) gets the standard one. */
object RideColors {
    private val attrOf = mapOf(
        R.color.bg to R.attr.rsGround, R.color.surface to R.attr.rsSurface, R.color.surface_high to R.attr.rsSurfaceHigh,
        R.color.outline to R.attr.rsOutline, R.color.brand_orange to R.attr.rsAccent, R.color.brand_gold to R.attr.rsAccent,
        R.color.brand_orange_dark to R.attr.rsAccentDark, R.color.on_brand to R.attr.rsOnAccent, R.color.status_error to R.attr.rsDanger,
    )

    fun of(ctx: Context, colorRes: Int): Int {
        val attr = attrOf[colorRes] ?: return ctx.getColor(colorRes)
        val v = TypedValue()
        return if (ctx.theme.resolveAttribute(attr, v, true) && v.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) v.data
        else ctx.getColor(colorRes)
    }
}
