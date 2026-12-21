// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

/** Brand colours of the watch app (dark UI, gold for action and brand, red for alerts). */
object WatchColors {
    val Gold = Color(0xFFD1A955)
    val Red = Color(0xFFE5484D)
    val Amber = Color(0xFFFFB300)
    val Green = Color(0xFF66BB6A)
    val Text = Color.White
    /** Secondary text: white at 60 %. */
    val Secondary = Color(0x99FFFFFF)
    val Pill = Color(0x1FFFFFFF)
    val PillText = Color(0xFFF1F4EC)
    val Black = Color.Black
}

/** Dark Material 3 for Wear OS with the brand gold as the primary colour. */
@Composable
fun WatchTheme(content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    MaterialTheme(
        colorScheme = base.copy(
            primary = WatchColors.Gold,
            onPrimary = Color.Black,
            primaryContainer = Color(0xFF3A3020),
            onPrimaryContainer = WatchColors.Gold,
            background = Color.Black,
            onBackground = Color.White,
            onSurface = Color.White,
            onSurfaceVariant = WatchColors.Secondary,
            surfaceContainer = Color(0xFF1A1D1B),
            surfaceContainerLow = Color(0xFF1A1D1B),
            surfaceContainerHigh = Color(0xFF242826),
            error = WatchColors.Red,
            onError = Color.White,
        ),
        content = content,
    )
}

/** Big numbers: heavy system font with tabular (equal-width) figures. */
val NumberFont = FontFamily.SansSerif
val TabularStyle = TextStyle(fontFeatureSettings = "tnum")

@Composable
fun Num(text: String, size: Int, color: Color = WatchColors.Text, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontFamily = NumberFont,
        fontWeight = FontWeight.Black,
        fontSize = size.sp,
        lineHeight = (size * 1.05f).sp,
        maxLines = 1,
        textAlign = TextAlign.Center,
        style = TabularStyle,
    )
}

/** Small rounded chip (12 dp corners) used for the secondary numbers. */
@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier, bold: Boolean = false) {
    Box(
        modifier = modifier
            .background(WatchColors.Pill, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 13.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
            style = TabularStyle,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}
