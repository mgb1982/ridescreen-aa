// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test

class FitWordsTest {
    @Test fun aWordThatFitsKeepsItsSize() {
        assertEquals(34f, FitWords.size(34f, 180f, 180f, 25f), 0f)
        assertEquals(34f, FitWords.size(34f, 0f, 180f, 25f), 0f)
    }

    @Test fun aLongerOneShrinksJustEnough() = assertEquals(30.6f, FitWords.size(34f, 200f, 180f, 25f), 0.01f)

    @Test fun butNotUntilItCannotBeRead() = assertEquals(25f, FitWords.size(34f, 400f, 180f, 25f), 0f)
}
