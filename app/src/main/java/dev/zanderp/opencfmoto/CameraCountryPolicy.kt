// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The last country the geocoder gave, with where and when it was asked (`resolvedAt`: epoch seconds). */
data class KnownCountry(
    /** ISO 3166-1 alpha-2 code ("ES", "FR"...). */
    val code: String,
    val latitude: Double,
    val longitude: Double,
    val resolvedAt: Double,
)

/**
 * Speed-camera warnings are legally restricted in some countries: the pure decision of whether they may be
 * shown at a position. Fails closed: with no known country, or one resolved far away, they stay hidden.
 */
object CameraCountryPolicy {
    val restrictedCodes: Set<String> = setOf("FR", "DE", "CH")
    /** A known country says nothing about positions farther than this from where it was resolved (m). */
    const val validWithinMeters = 50_000.0
    /** Ask again after moving this far (m)... */
    const val requeryMeters = 3_000.0
    /** ...and not sooner than this after the last request (s). */
    const val minRequestSeconds = 60.0

    fun camerasAllowed(known: KnownCountry?, latitude: Double, longitude: Double): Boolean {
        if (known == null || known.code.isEmpty() ||
            distanceMeters(known.latitude, known.longitude, latitude, longitude) > validWithinMeters
        ) return false
        return known.code.uppercase(Locale.ROOT) !in restrictedCodes
    }

    /** Seconds to wait after the `failures`-th failed request in a row (60 s doubling, 15 min cap). */
    fun retryDelay(failures: Int): Double =
        min(900.0, minRequestSeconds * 2.0.pow(min(10, maxOf(0, failures - 1)).toDouble()))

    /** Great-circle distance (m). */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val rad = Math.PI / 180
        val dLat = (lat2 - lat1) * rad
        val dLon = (lon2 - lon1) * rad
        val a = sin(dLat / 2) * sin(dLat / 2) + cos(lat1 * rad) * cos(lat2 * rad) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * 6_371_000 * asin(min(1.0, sqrt(a)))
    }
}

/**
 * The last known country plus the throttle of the geocoder requests: one at a time, the first fix, then only
 * after moving and waiting, with a backoff after failures. Times are seconds (see [SafetyClock]).
 * Persistence (UserDefaults in Swift) is not ported: the caller stores [KnownCountry] where it wants.
 */
class CameraCountryState(known: KnownCountry? = null) {
    var known: KnownCountry? = known
        private set
    var inFlight = false
        private set
    private var lastRequestAt: Double? = null
    /** Where the last successful request of this run was made (null until one works). */
    private var answeredAt: Pair<Double, Double>? = null
    private var failures = 0
    private var nextAttempt = Double.NEGATIVE_INFINITY

    fun camerasAllowed(latitude: Double, longitude: Double): Boolean =
        CameraCountryPolicy.camerasAllowed(known, latitude, longitude)

    /** True when the caller must ask the geocoder now; the request then counts as in flight. */
    fun beginRequest(latitude: Double, longitude: Double, now: Double): Boolean {
        if (inFlight || now < nextAttempt) return false
        val answered = answeredAt
        val last = lastRequestAt
        if (failures == 0 && answered != null && last != null) {
            if (now - last < CameraCountryPolicy.minRequestSeconds) return false
            if (CameraCountryPolicy.distanceMeters(answered.first, answered.second, latitude, longitude) <=
                CameraCountryPolicy.requeryMeters
            ) return false
        }
        inFlight = true
        lastRequestAt = now
        return true
    }

    /** The answer for the position asked about. No code (error, open sea) is a failure: what was known stays. */
    fun finishRequest(code: String?, latitude: Double, longitude: Double, now: Double) {
        inFlight = false
        if (code.isNullOrEmpty()) {
            failures += 1
            nextAttempt = now + CameraCountryPolicy.retryDelay(failures)
            return
        }
        failures = 0
        nextAttempt = Double.NEGATIVE_INFINITY
        answeredAt = Pair(latitude, longitude)
        known = KnownCountry(code.uppercase(Locale.ROOT), latitude, longitude, now)
    }

    companion object {
        const val defaultsKey = "safety.country.last"
    }
}
