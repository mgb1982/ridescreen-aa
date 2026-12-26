// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.text.TextPaint
import android.util.TypedValue
import android.widget.TextView
import androidx.core.view.doOnLayout

/** The option buttons that share a row (style Widget.OpenCfMoto.Segment): a word wider than its button is drawn smaller, not cut in two. */
internal fun TextView.fitWords() = doOnLayout {
    val full = resources.getDimension(R.dimen.btn_segment_text)
    val measure = TextPaint(paint).apply { textSize = full }
    val longest = text.split(' ', '\n').maxOf { measure.measureText(it) }
    val size = FitWords.size(full, longest, (width - compoundPaddingLeft - compoundPaddingRight).toFloat(), full * FitWords.SMALLEST)
    if (size != textSize) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
}

internal object FitWords {
    /** Never below this part of the usual size: past it, two lines read better. */
    const val SMALLEST = 0.75f

    /** Pure: the size at which the longest word, [longest] wide at [full], fits in [room]. */
    fun size(full: Float, longest: Float, room: Float, smallest: Float): Float =
        if (longest <= room || longest <= 0f) full else maxOf(smallest, full * room / longest)
}
