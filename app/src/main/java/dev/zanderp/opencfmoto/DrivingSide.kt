// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.SystemClock
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Which side of the road people drive on where the phone is: a U-turn goes round by the right where they drive on the left,
 * and so does a roundabout. From the country of the mobile network (no permission, no data), then the SIM's, then the phone's.
 * Only for what the route itself does not tell.
 */
object DrivingSide {
    /** ISO codes of the countries and territories that drive on the left. */
    private val LEFT = (
        "AG AI AU BB BD BM BN BS BT BW CC CK CX CY DM FJ FK GB GD GG GY HK ID IE IM IN JE JM JP KE KI KN KY LC LK LS MO MS MT MU MV " +
            "MW MY MZ NA NF NP NR NU NZ PG PK PN SB SC SG SH SR SZ TC TH TK TL TO TT TV TZ UG VC VG VI WS ZA ZM ZW"
        ).split(' ').toSet()

    private const val EVERY_MS = 5 * 60_000L

    @Volatile private var left = false
    @Volatile private var readAt = 0L

    fun leftIn(country: String?): Boolean = country?.trim()?.uppercase(Locale.ROOT) in LEFT

    /** Read again every few minutes: a ride can cross a border. */
    fun isLeft(ctx: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (readAt != 0L && now - readAt < EVERY_MS) return left
        readAt = now
        val country = try {
            (ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.let { it.networkCountryIso.orEmpty().ifBlank { it.simCountryIso.orEmpty() } }
        } catch (_: Exception) { null }
        left = leftIn(country?.ifBlank { null } ?: Locale.getDefault().country)
        return left
    }
}
