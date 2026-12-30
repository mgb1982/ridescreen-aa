// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject

/**
 * Moving from the copy installed outside Google Play (GitHub, ridescreen.app) to the one from Google Play. They are two
 * apps for Android, so the second cannot update the first: it asks it for everything ([MoveInActivity] here,
 * MoveOutActivity in the GitHub build), on the same phone and with the rider's yes. Pure parts (JVM tests).
 */
object MoveRules {
    /** The two copies. */
    const val OUTSIDE = "dev.zanderp.opencfmoto"
    const val PLAY = "app.ridescreen"
    /** What the Google Play copy asks the other one; only builds that can hand everything over answer to it. */
    const val ACTION = "dev.zanderp.opencfmoto.MOVE_TO_PLAY"
    const val PLAY_STORE = "com.android.vending"

    /**
     * With both copies on the phone they grab the same ports, bike and OBD adapter (dash without picture), so the
     * Google Play one does not connect [byItself]. What the rider asks for, and getting it back after a drop, goes on.
     */
    fun standsBack(store: String, otherInstalled: Boolean, byItself: Boolean): Boolean =
        byItself && store == "play" && otherInstalled

    /** Room left on the phone besides what is brought over. */
    const val SPARE_BYTES = 200L * 1024 * 1024

    /**
     * Who may be given everything (it includes the bike's Wi-Fi password and the keyless code): the Google Play copy,
     * installed by Google Play and, once [certs] says how it is signed, signed that way. A test build of this app
     * ([testBuild]) also accepts one installed by hand, or it could never be tried.
     */
    fun mayReceive(caller: String?, installer: String?, signedWith: Set<String>, certs: Set<String>, testBuild: Boolean): Boolean =
        caller == PLAY && (testBuild || installer == PLAY_STORE) && (testBuild || certs.isEmpty() || signedWith.any { it in certs })

    fun enoughRoom(freeBytes: Long, neededBytes: Long): Boolean = freeBytes >= neededBytes + SPARE_BYTES

    private val FOLDER = Regex("""(\\?/)data\\?/(?:data|user\\?/\d+)\\?/(?:dev\.zanderp\.opencfmoto|io\.github\.mgb1982\.ridescreen|app\.ridescreen)(?=\\?/)""")

    /** [text] with every full path into a copy's folder pointing to [dataDir] instead (also as JSON writes it, "\/"). */
    fun rebase(text: String, dataDir: String): String = FOLDER.replace(text) { m ->
        if (m.groupValues[1].length > 1) dataDir.replace("/", "\\/") else dataDir
    }

    /** What the other copy had allowed and Android does not hand over, kept until the rider has given it again. */
    data class Note(val fromVersion: String, val granted: List<String>, val overlay: Boolean, val sms: Boolean) {
        fun toJson(): String = JSONObject().put("from", fromVersion).put("granted", JSONArray(granted))
            .put("overlay", overlay).put("sms", sms).toString()
    }

    fun noteOf(manifest: JSONObject): Note {
        val a = manifest.optJSONArray("granted") ?: JSONArray()
        val granted = (0 until a.length()).mapNotNull { a.opt(it) as? String }.filter { it.startsWith("android.permission.") }
        return Note(manifest.optString("appVersion", manifest.optString("from")), granted, manifest.optBoolean("overlay"), manifest.optBoolean("sms"))
    }

    fun noteFrom(text: String?): Note? = try { if (text.isNullOrBlank()) null else noteOf(JSONObject(text)) } catch (_: Exception) { null }

    const val BACKGROUND_LOCATION = "android.permission.ACCESS_BACKGROUND_LOCATION"

    /**
     * The permissions to ask for in one go: what the other copy had, this build also uses ([declared]) and is not granted
     * yet. "All the time" location is asked apart, as Android demands.
     */
    fun toAsk(note: Note, declared: Set<String>, granted: (String) -> Boolean): List<String> =
        note.granted.filter { it in declared && it != BACKGROUND_LOCATION && !granted(it) }.distinct()
}
