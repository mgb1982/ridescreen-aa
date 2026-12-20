// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import androidx.core.content.res.ResourcesCompat

/**
 * The fonts a dash pack can name since 3.1, same ids as the iPhone app and the web editor. Several are variable
 * fonts: [Spec.variations] fixes their axes (weight; Doto ships as a static round-dot Black instance) when the Typeface is built.
 * Glyphs a font lacks (Greek, Cyrillic, Thai...) fall back to Archivo, not to empty boxes.
 */
object DashFonts {
    class Spec(val id: String, val res: Int, val variations: String? = null)

    /** In the order the docs list them. */
    val SPECS: List<Spec> = listOf(
        Spec("dseg7-classic-bold", R.font.dseg7_classic_bold),
        Spec("dseg7-classic-bold-italic", R.font.dseg7_classic_bold_italic),
        Spec("dseg14-classic-bold", R.font.dseg14_classic_bold),
        Spec("doto-black", R.font.doto_black),
        Spec("vt323", R.font.vt323),
        Spec("press-start-2p", R.font.press_start_2p),
        Spec("share-tech-mono", R.font.share_tech_mono),
        Spec("caveat-bold", R.font.caveat_bold, "'wght' 700"),
        Spec("cabin-sketch-bold", R.font.cabin_sketch_bold),
        Spec("permanent-marker", R.font.permanent_marker),
        Spec("pacifico", R.font.pacifico),
        Spec("bebas-neue", R.font.bebas_neue),
        Spec("oswald-bold", R.font.oswald_bold, "'wght' 700"),
        Spec("big-shoulders-stencil-black", R.font.big_shoulders_stencil_black, "'wght' 900, 'opsz' 72"),
        Spec("orbitron-black", R.font.orbitron_black, "'wght' 900"),
        Spec("russo-one", R.font.russo_one),
        Spec("bangers", R.font.bangers),
        Spec("playfair-display-black", R.font.playfair_display_black, "'wght' 900"),
        Spec("abril-fatface", R.font.abril_fatface),
        Spec("cinzel-bold", R.font.cinzel_bold, "'wght' 700"),
        Spec("eb-garamond-bold", R.font.eb_garamond_bold, "'wght' 700"),
        Spec("courier-prime-bold", R.font.courier_prime_bold),
        Spec("special-elite", R.font.special_elite),
        Spec("limelight", R.font.limelight),
        Spec("rye", R.font.rye),
        Spec("unifrakturmaguntia", R.font.unifrakturmaguntia),
    )


    private val byId = SPECS.associateBy { it.id }

    /** A Typeface for [id] with Archivo as the fallback for missing glyphs; null if [id] is not one of ours. */
    fun typeface(ctx: Context, id: String): Typeface? {
        val spec = byId[id] ?: return null
        return try {
            val main = Font.Builder(ctx.resources, spec.res).apply { spec.variations?.let { setFontVariationSettings(it) } }.build()
            val backup = Font.Builder(ctx.resources, R.font.archivo_extrabold).build()
            Typeface.CustomFallbackBuilder(FontFamily.Builder(main).build())
                .addCustomFallback(FontFamily.Builder(backup).build())
                .setSystemFallback("sans-serif")
                .build()
        } catch (_: Exception) {
            try { ResourcesCompat.getFont(ctx, spec.res) } catch (_: Exception) { null }
        }
    }
}
