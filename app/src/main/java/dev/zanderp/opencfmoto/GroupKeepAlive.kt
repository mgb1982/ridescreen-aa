// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Group rides with the screen off: who keeps the posting loop of [GroupRide] alive, and how often the GPS is asked.
 * Pure Kotlin, no Android classes.
 *
 * There is one posting loop, in [GroupRide]; nothing else sends. What changes is what keeps the process and the GPS
 * going: the app on screen, the bike session (its own foreground service) or the group's own foreground service
 * ([GroupRideService]). Android only lets a location service start while the app is visible, so:
 *  - the group service starts when a group is active, the app is visible and the location permission is granted;
 *  - once started it stays until the group is over on this phone, **also during a bike session**: the session can end
 *    with the phone in a pocket, where the service could not be started again;
 *  - it is never started from the background (after a reboot or a kill the group resumes when the app is opened).
 */
object GroupKeepAlive {
    /** GPS interval while riding (and until the rider has been still for [RELAX_AFTER_MS]). */
    const val GPS_MOVING_MS = 5_000L
    /** GPS interval once still: a stopped rider posts every 30 s and a fix must be under 45 s old, so 15 s is plenty. */
    const val GPS_STILL_MS = 15_000L
    /** Still for this long before the GPS is relaxed. */
    const val RELAX_AFTER_MS = 120_000L

    enum class ServiceAction { NONE, START, STOP }

    /** What to do with the group's foreground service now. */
    fun serviceAction(groupActive: Boolean, serviceRunning: Boolean, appVisible: Boolean, hasLocationPermission: Boolean): ServiceAction =
        when {
            !groupActive -> if (serviceRunning) ServiceAction.STOP else ServiceAction.NONE
            serviceRunning -> ServiceAction.NONE
            appVisible && hasLocationPermission -> ServiceAction.START
            else -> ServiceAction.NONE
        }

    /** Whether the loop may post: something keeps the process and the GPS alive. */
    fun mayPost(appVisible: Boolean, bikeSession: Boolean, serviceRunning: Boolean): Boolean =
        appVisible || bikeSession || serviceRunning

    /** How often to ask the GPS: [stillForMs] is how long the rider has not been moving (0 while moving). */
    fun gpsIntervalMs(moving: Boolean, stillForMs: Long): Long =
        if (moving || stillForMs < RELAX_AFTER_MS) GPS_MOVING_MS else GPS_STILL_MS

    /** A GPS fix this recent is not replaced by a network one (ms). */
    const val GPS_KEEPS_MS = 20_000L

    /**
     * Whether a new fix replaces the one held. The GPS is the good one; the network position (Wi-Fi, cell towers) is
     * the fallback for when the GPS has gone quiet: indoors, a garage, the phone in a bag.
     */
    fun takesFix(newIsGps: Boolean, oldIsGps: Boolean, oldAgeMs: Long): Boolean =
        newIsGps || !oldIsGps || oldAgeMs > GPS_KEEPS_MS
}
