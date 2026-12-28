// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.ControlWidget.Companion.Dp
import dev.zanderp.opencfmoto.ControlWidget.Companion.drawSizes
import org.junit.Assert.assertEquals
import org.junit.Test

/** The widget is drawn at the size it has on an upright phone, and at the one it has lying down. */
class ControlWidgetSizeTest {
    @Test fun `upright is narrow and tall, lying down wide and short`() =
        assertEquals(Dp(360f, 225f) to Dp(640f, 140f), drawSizes(360, 140, 640, 225))

    @Test fun `a launcher that gives one size gets one`() =
        assertEquals(Dp(300f, 150f) to Dp(300f, 150f), drawSizes(300, 150, 0, 0))

    @Test fun `a launcher that says nothing`() =
        assertEquals(Dp(300f, 120f) to Dp(300f, 120f), drawSizes(0, 0, 0, 0))
}
