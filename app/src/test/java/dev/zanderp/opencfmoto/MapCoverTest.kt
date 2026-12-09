// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapCoverTest {
    @Test fun onTheDesignPictureItIsTheMeasuredStrip() {
        assertEquals(90, MapCover.bottomPx(416))        // visible down to y = 326
        assertEquals(132, MapCover.bottomRightPx(416))  // visible down to y = 284 on the right
    }

    @Test fun scalesWithThePictureAndRoundsUp() {
        assertEquals(180, MapCover.bottomPx(832))
        assertEquals(104, MapCover.bottomPx(480))       // 103.8 rounded up: never a pixel short
        assertTrue(MapCover.bottomRightPx(480) > MapCover.bottomPx(480))
    }

    @Test fun nothingWithoutAPicture() {
        assertEquals(0, MapCover.bottomPx(0))
        assertEquals(0, MapCover.bottomRightPx(-1))
    }
}
