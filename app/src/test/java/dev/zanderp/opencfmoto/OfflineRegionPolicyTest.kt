// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineRegionPolicyTest {
    @Test
    fun stall_onlyAfterTheTimeoutWithoutProgress() {
        assertFalse(OfflineRegionPolicy.isStalled(now = 100_000, lastProgressAt = 50_000))
        assertTrue(OfflineRegionPolicy.isStalled(now = 170_000, lastProgressAt = 50_000))
    }

    @Test
    fun orphan_onlyOursUnregisteredAndNotInFlight() {
        val reg = setOf("Madrid")
        val flight = setOf("Lisboa")
        assertTrue(OfflineRegionPolicy.isOrphanName(true, "Roto", reg, flight))
        assertFalse(OfflineRegionPolicy.isOrphanName(true, "Madrid", reg, flight)) // registered
        assertFalse(OfflineRegionPolicy.isOrphanName(true, "Lisboa", reg, flight)) // downloading now
        assertFalse(OfflineRegionPolicy.isOrphanName(false, "Roto", reg, flight)) // not ours
    }
}
