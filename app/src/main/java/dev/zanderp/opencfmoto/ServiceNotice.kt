// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * What the ongoing notice of [AndroidAutoService] says (pure, JVM-testable). The same service keeps Android Auto and the own
 * map alive, and until 3.2 it said "Android Auto" for both.
 */
internal enum class ServiceNotice {
    ANDROID_AUTO, MAP_CONNECTING, MAP, MAP_PAUSED, TAP_FOR_TRIP;

    companion object {
        /**
         * @param map the own map, with no Android Auto running
         * @param paused the bike has been gone for minutes and the map waits for it
         * @param onDash the map's picture is up
         * @param noGps Android has not given this service the location: one tap on the notice gets it, or the trip is lost
         */
        fun of(map: Boolean, paused: Boolean, onDash: Boolean, noGps: Boolean): ServiceNotice = when {
            map && paused -> MAP_PAUSED
            noGps -> TAP_FOR_TRIP
            !map -> ANDROID_AUTO
            onDash -> MAP
            else -> MAP_CONNECTING
        }
    }
}
