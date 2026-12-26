// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadUnitServerTest {
    @Test fun from17dot4OnlyTheServerAnswers() {
        for (v in listOf("17.4.664414-release", "17.4", "17.10.1", "18.0.1", "20.1")) assertTrue(v, HeadUnitServer.isOnlyWay(v))
    }

    @Test fun beforeIt_orUnknown_theOldCallsStillCount() {
        for (v in listOf("17.3.99", "17.0", "16.9.661604-release", "9.8", "", "beta", "17", null)) assertFalse("$v", HeadUnitServer.isOnlyWay(v))
    }
}
