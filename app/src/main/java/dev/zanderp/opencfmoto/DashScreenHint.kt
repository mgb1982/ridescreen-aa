// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * "(screen 3 on the 125X)", in the texts that ask for the dash's mirroring screen, helps only the 125X. A rider of any
 * other bike gets the text without it. It is an aside in brackets in every language, so it is simply taken out.
 */
internal object DashScreenHint {
    private val aside = Regex("""\s?[(（][^()（）]*125X[^()（）]*[)）]""")

    fun text(ctx: Context, res: Int): String = fit(ctx.getString(res), BikeMemory.lastQr(ctx)?.modelId)

    /** With no model known (a bike added by hand) the aside stays. */
    fun fit(text: String, model: String?): String =
        if (model.isNullOrBlank() || model.trim() == PxcHandshake.ZONTES_CHANNEL) text else aside.replace(text, "")
}
