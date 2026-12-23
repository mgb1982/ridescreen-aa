// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale
import kotlin.math.abs

/** Decisions of the Home screen ([MainActivity]) with no Android views, so they run in unit tests. */

/** The "Android Auto / map" access of Home's quick row: what Connect puts on the dash. */
internal object ConnectModeTile {
    /** The choice is for the next Connect: while linking or projecting it cannot be changed (same rule as the Bike tab). */
    fun locked(phase: Phase): Boolean = phase.busy || phase == Phase.STREAMING || phase == Phase.MIRRORING

    /** The mode after a tap, or null when it is locked. */
    fun tap(current: ConnectMode, phase: Phase): ConnectMode? = when {
        locked(phase) -> null
        current == ConnectMode.MAP -> ConnectMode.ANDROID_AUTO
        else -> ConnectMode.MAP
    }
}

/**
 * One finger on the dash preview. It only becomes a horizontal swipe once it moved more than [slop] and clearly
 * sideways; until then the page can still take it to scroll, and it can still end as a tap.
 */
internal class SwipeGesture(private val slop: Float, private val min: Float) {
    private var downX = 0f
    private var downY = 0f
    private var decided = false
    var horizontal = false
        private set

    fun down(x: Float, y: Float) { downX = x; downY = y; decided = false; horizontal = false }

    /** Returns true at the move that turns it into a horizontal swipe (once per gesture). */
    fun move(x: Float, y: Float): Boolean {
        if (decided) return false
        val ax = abs(x - downX)
        val ay = abs(y - downY)
        if (ax > slop && ax > ay * 1.2f) { decided = true; horizontal = true; return true }
        if (ay > slop) decided = true   // vertical: the page's
        return false
    }

    fun dx(x: Float): Float = x - downX

    /** 1 = next (to the left), -1 = previous, 0 = not a swipe. */
    fun up(x: Float, y: Float): Int {
        val dx = x - downX
        return if (!horizontal || !DashStyleRows.isSwipe(dx, y - downY, min)) 0 else if (dx < 0) 1 else -1
    }
}

/**
 * Work where only the last request matters (the dash preview while swiping fast): one worker at a time, a request
 * that is still waiting is replaced by the newer one, and a finished result is only good if nothing newer was asked.
 */
internal class NewestJob<T> {
    class Job<T>(val serial: Long, val value: T)

    private var serial = 0L
    private var waiting: Job<T>? = null
    private var busy = false

    /** True when the caller has to start the worker, which calls [take] until it gives null. */
    @Synchronized fun offer(value: T): Boolean {
        waiting = Job(++serial, value)
        if (busy) return false
        busy = true
        return true
    }

    @Synchronized fun take(): Job<T>? {
        val job = waiting
        waiting = null
        if (job == null) busy = false
        return job
    }

    @Synchronized fun isLatest(job: Job<T>): Boolean = job.serial == serial
}

/** "Fa 4 hores" → "fa 4 hores" when it goes inside a sentence ("Aparcada %1$s"). */
internal object InSentence {
    /** From a week on Android gives a date instead of "… ago": a month's capital ("December 12") must stay. */
    private const val RELATIVE_UNTIL_MS = 7 * 24 * 3600_000L

    /** [template] with its %1$s still in: when the time comes first in the sentence, it keeps its capital. */
    fun relativeTime(text: String, template: String, ageMs: Long, locale: Locale): String {
        if (text.isEmpty() || template.trimStart().startsWith("%") || ageMs >= RELATIVE_UNTIL_MS) return text
        return text.substring(0, 1).lowercase(locale) + text.substring(1)
    }
}

/** «Nearby devices»: having explained why (our own dialog) is not the same as having asked Android. */
internal object NearbyAsk {
    /** [legacy] is the single flag used until 3.1: it was set by the explanation too, so it only proves that one. */
    fun shouldExplain(explained: Boolean, legacy: Boolean, systemAsked: Boolean): Boolean = !explained && !legacy && !systemAsked

    /**
     * Android's own dialog can still come up: never asked, or it says it would explain again. If it was refused for
     * good elsewhere, that one request comes back refused at once and the app's settings are offered then.
     */
    fun canAskSystem(systemAsked: Boolean, rationale: Boolean): Boolean = !systemAsked || rationale
}
