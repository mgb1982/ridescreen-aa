// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test

class MirrorPictureTest {
    @Test fun anUprightPhoneOnAWideDashIsShownWhole() {
        assertEquals(ScreenFit.FIT, MirrorPicture.fit(ScreenFit.FILL, 1080, 2400, 1024, 464))
        assertEquals(ScreenFit.FIT, MirrorPicture.fit(ScreenFit.FILL, 2400, 1080, 480, 736))
    }

    @Test fun theRidersChoiceStaysOtherwise() {
        assertEquals(ScreenFit.FILL, MirrorPicture.fit(ScreenFit.FILL, 2400, 1080, 1024, 464))
        assertEquals(ScreenFit.STRETCH, MirrorPicture.fit(ScreenFit.STRETCH, 1080, 2400, 1024, 464))
        assertEquals(ScreenFit.FIT, MirrorPicture.fit(ScreenFit.FIT, 1080, 2400, 1024, 464))
    }

    @Test fun aPipelineMadeAgainStartsFromTheRightSize() {
        assertEquals(1080 to 2400, MirrorPicture.startSize(null, 1080 to 2400))
        // The whole screen, turned while the bike was away.
        assertEquals(1080 to 2400, MirrorPicture.startSize(2400 to 1080, 1080 to 2400))
        // A single app keeps its own size.
        assertEquals(1080 to 2100, MirrorPicture.startSize(1080 to 2100, 1080 to 2400))
        assertEquals(1080 to 2398, MirrorPicture.startSize(null, 1081 to 2399))
    }
}
