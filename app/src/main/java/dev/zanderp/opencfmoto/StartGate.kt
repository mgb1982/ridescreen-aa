// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

/**
 * Android closes the whole app if a service asked for with startForegroundService() is stopped before it has gone
 * foreground (ForegroundServiceDidNotStartInTimeException, 16 phones with 2.2.1 to 2.6.1). It also happens to a service
 * that was already running, if one more start is on its way when it is stopped. So a stop that finds a start on its way
 * waits for it: the service goes foreground and leaves at once. The last thing asked for wins.
 */
internal class StartGate {
    private var onTheWay = 0
    private var askedAt = 0L
    private var stopAsked = false

    /** Just before startForegroundService(). A start also forgets the stop that was waiting. */
    @Synchronized fun starting(now: Long) { onTheWay++; askedAt = now; stopAsked = false }

    /** startForegroundService() threw: nothing is coming. */
    @Synchronized fun startFailed() { if (onTheWay > 0) onTheWay-- }

    /** @return true if the service can be stopped now; false if it will stop by itself as soon as it is up. */
    @Synchronized fun mayStop(now: Long): Boolean {
        if (onTheWay > 0 && now - askedAt > MAX_WAIT_MS) onTheWay = 0   // it never came: do not hold a Stop for ever
        if (onTheWay == 0) return true
        stopAsked = true
        return false
    }

    /** One of those starts reached the service, already foreground. @return true if it has to stop right now. */
    @Synchronized fun arrived(): Boolean {
        if (onTheWay > 0) onTheWay--
        if (onTheWay > 0 || !stopAsked) return false
        stopAsked = false
        return true
    }

    companion object {
        /** Android itself gives a service 10 s at most to go foreground. */
        const val MAX_WAIT_MS = 10_000L
        /** In the intent of the starts that are counted (the notification's own buttons are not). */
        const val EXTRA_COUNTED = "counted_start"
    }
}
