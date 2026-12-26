// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.DependencyPrompt.Action.GRANT_PERMISSIONS
import dev.zanderp.opencfmoto.DependencyPrompt.Action.INSTALL_ANDROID_AUTO
import dev.zanderp.opencfmoto.DependencyPrompt.Action.INSTALL_PLAY_SERVICES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of Google's apps stand in the way of Connect: all of them for Android Auto, none for the RideScreen map. */
class GoogleAppsTest {

    @Test fun theMapAsksForNothingFromGoogle() {
        for (aa in listOf(true, false)) for (gms in listOf(true, false)) {
            assertEquals(emptyList<DependencyPrompt.Action>(), GoogleApps.missing(needsAndroidAuto = false, androidAuto = aa, playServices = gms))
        }
    }

    @Test fun androidAutoStillAsksForBoth() {
        assertEquals(emptyList<DependencyPrompt.Action>(), GoogleApps.missing(true, androidAuto = true, playServices = true))
        assertEquals(listOf(INSTALL_ANDROID_AUTO), GoogleApps.missing(true, androidAuto = false, playServices = true))
        assertEquals(listOf(INSTALL_PLAY_SERVICES), GoogleApps.missing(true, androidAuto = true, playServices = false))
        assertEquals(listOf(INSTALL_ANDROID_AUTO, INSTALL_PLAY_SERVICES), GoogleApps.missing(true, androidAuto = false, playServices = false))
    }

    @Test fun theMapIsOfferedOnlyWhenAndroidAutoIsTheProblem() {
        assertTrue(GoogleApps.mapIsAnOption(listOf(INSTALL_ANDROID_AUTO, GRANT_PERMISSIONS)))
        assertTrue(GoogleApps.mapIsAnOption(listOf(INSTALL_PLAY_SERVICES)))
        assertFalse(GoogleApps.mapIsAnOption(listOf(GRANT_PERMISSIONS)))
        assertFalse(GoogleApps.mapIsAnOption(emptyList()))
    }

    @Test fun withNoAndroidAutoAndNoShopThereIsNothingToChoose() {
        assertTrue(GoogleApps.onlyTheMap(androidAuto = false, playStore = false))
        assertFalse("it can still be installed", GoogleApps.onlyTheMap(androidAuto = false, playStore = true))
        assertFalse("installed by hand", GoogleApps.onlyTheMap(androidAuto = true, playStore = false))
    }

    @Test fun theMapIsTheMainButtonOnlyWithoutPlayServices() {
        assertTrue(GoogleApps.mapFirst(listOf(INSTALL_ANDROID_AUTO, INSTALL_PLAY_SERVICES)))
        assertFalse(GoogleApps.mapFirst(listOf(INSTALL_ANDROID_AUTO)))
    }
}
