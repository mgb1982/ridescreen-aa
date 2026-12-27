// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure logic of group rides (protocol: the Worker's docs/GROUP-RIDES.md, routes under /v2/grp). No Android classes, so
 * the JVM tests run it: codes, names, request bodies, answer decoding, the client state for every HTTP answer, cadence
 * and back-off, clock skew, distances, what each screen shows. [GroupRide] does the network and the location.
 * The iPhone client has the same rules (GroupRideLogic.swift); colours and palette are shared so a rider looks the same
 * on both.
 */
object GroupRideConfig {
    /** Value of the X-RS-Proto header; the server speaks 1 (min 1, max 1). */
    const val PROTO = 1
    /** The 31 symbols of a code: A-Z without I, L, O and 2-9. */
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    const val CODE_LENGTH = 8
    const val MAX_NAME_CHARS = 12
    const val MAX_CODE_POINTS_PER_CLUSTER = 12
    const val DEFAULT_NAME = "Rider"

    const val MOVING_GAP_MS = 10_000L        // post every 10 s while moving
    const val STOPPED_GAP_MS = 30_000L       // every 30 s when stopped (the server marks lost after 45 s)
    const val MIN_GAP_MS = 3_000L            // never faster than the server's 3 s
    const val BACKOFF_MAX_MS = 60_000L
    /** Without network the next try costs the server nothing: out of a tunnel the others must see me before "lost" (45 s). */
    const val OFFLINE_MAX_MS = 20_000L
    /** No good answer for this long: what is known of the others is old (the server calls a rider lost after the same time). */
    const val SILENT_AFTER_MS = 45_000L
    const val DEFAULT_WAIT_MS = 60_000L      // 429 without retryMs
    const val UPGRADE_WAIT_MS = 600_000L     // 426: nothing changes until the app is updated
    const val MOVING_FROM_KMH = 2            // below this the server counts the rider as stopped
    /** A fix older than this is not sent: the post goes out without a position (the rider still sees the others). */
    const val MAX_FIX_AGE_MS = 45_000L

    const val MAX_DASH_MARKS = 6
    /** A rider `lost` for longer than this is not drawn on the dash. */
    const val DASH_MAX_LOST_AGE_S = 600
    /** Under this distance nobody is "ahead" or "behind". */
    const val NEAR_METERS = 30.0

    /** Colours of the riders (0xRRGGBB), the same 12 as the iPhone app. The initials are white. */
    val PALETTE: IntArray = intArrayOf(
        0xE4572E, 0xD98E00, 0x4FA83D, 0x1FA394, 0x2E86DE, 0x6C5CE7,
        0xB05FD0, 0xE84393, 0xC0392B, 0x0097C4, 0x9A6B4F, 0x7E9A00,
    )
}

data class GroupLimits(
    val riders: Int = 12,
    val maxHours: Int = 12,
    val codeLength: Int = 8,
    val nameChars: Int = 12,
    val posMinGapMs: Int = 3000,
    val stoppedAfterMs: Int = 60000,
    val lostAfterMs: Int = 45000,
)

/** What the app keeps about the group it is in (private storage, see [GroupRide]). */
data class GroupSession(
    val code: String,           // 8 characters, no dash
    val riderId: String,
    val token: String,
    val expiresAtMs: Long,
    val display: String,
    /** Id of the current creator as the last answer said; null until one carries it. */
    val creator: String? = null,
    /** True on the device that created the group: the fallback while no answer carries `creator`. */
    val createdHere: Boolean = false,
    /** The rider accepted the consent text for this group: nothing is sent before. */
    val consented: Boolean = true,
    /** Riders this rider chose to hide in this group ([GroupRideLogic.maskHidden]). Goes with the group. */
    val hidden: Set<String> = emptySet(),
)

data class GroupCreated(
    val code: String,
    val riderId: String,
    val token: String,
    val expiresAtMs: Long,
    val creator: String?,
    val limits: GroupLimits,
)

data class GroupJoined(val riderId: String, val token: String, val expiresAtMs: Long, val creator: String?)

enum class GroupMemberState { MOVING, STOPPED, LOST, LEFT }

data class GroupMember(
    val id: String,
    val name: String,
    val lat: Double?,
    val lon: Double?,
    val speedKmh: Int?,
    val heading: Int?,
    val tsMs: Long?,
    val state: GroupMemberState,
    /** Revision of the rider's photo on the server, or null without one (or on a server without photos). */
    val avatarRev: String? = null,
) {
    val hasPosition: Boolean get() = lat != null && lon != null
}

data class GroupPosResponse(
    val members: List<GroupMember>,
    val you: String,
    val expiresAtMs: Long?,
    val serverTsMs: Long?,
    val throttled: Boolean,
    /** Id of the group's current creator (null from a server that does not send it). */
    val creator: String?,
    /** What the server can do beyond the first protocol ("me", "av"); empty on one that says nothing. */
    val caps: Set<String> = emptySet(),
    /** The answer carried "rt": false from a server without shared routes, and then [rt] says nothing. */
    val rtPresent: Boolean = false,
    /** Revision of the group's shared route; null (with [rtPresent]) when the group has none. */
    val rt: String? = null,
    /** 3.2 · The live quick messages ("mq"); empty from a server without them. */
    val mq: List<GroupMsg> = emptyList(),
)

/** The `{error, retryMs, serverTs}` of an error answer. */
data class GroupErrorInfo(val code: String? = null, val retryMs: Long? = null, val serverTsMs: Long? = null)

enum class GroupCall { CREATE, JOIN, POS, LEAVE, END, ME, AV, ROUTE, ROUTE_CLEAR, ROUTE_GET, MSG }

/** 3.2 · A quick message of the group (docs/GROUP-RIDES.md, "Quick messages"): fuel / wait / stop / help / ok. */
data class GroupMsg(val id: String, val from: String, val k: String, val tMs: Long, val lat: Double? = null, val lon: Double? = null, val name: String? = null)

/** What the client does after an answer (contract, "What to do per answer"). */
sealed class GroupOutcome {
    object Ok : GroupOutcome()
    /** join: 400 bad_code or 404 unknown_group (unknown, ended or expired). */
    object WrongCode : GroupOutcome()
    /** 404 unknown_group / 410 ended on a call that needs a member: the group is over. */
    object GroupOver : GroupOutcome()
    /** join: 409 full. */
    object Full : GroupOutcome()
    /** 401: this device is no longer a member. Forget the token. */
    object NotMember : GroupOutcome()
    /** end: 403 not_creator. */
    object NotCreator : GroupOutcome()
    /** 426: the app (or the server) is too old. */
    object UpgradeRequired : GroupOutcome()
    /** 429 with a wait. */
    data class Wait(val ms: Long) : GroupOutcome()
    /** create: 429 rate_limited or busy: try again later. */
    object Busy : GroupOutcome()
    /** pos: 400 bad_pos / bad_json: a bug; drop that fix and do not loop. */
    object DropFix : GroupOutcome()
    /** pos: 400 bad_ts: re-sync the clock from this serverTs and retry once. */
    data class Resync(val serverTsMs: Long) : GroupOutcome()
    /** 413, bad_proto and other 400s: a bug of the app; never retried in a loop. */
    object Bug : GroupOutcome()
    /** 5xx, 503, no network, an unknown code: keep the token, back off. */
    object Backoff : GroupOutcome()
}

/** What the screen says about the last problem. */
enum class GroupIssue { NOT_REACHABLE, FULL, WRONG_CODE, ENDED, REMOVED, UPDATE_NEEDED, BUSY, WAITING, NOT_CREATOR }

enum class GroupRelation { NEAR, AHEAD, BEHIND, UNKNOWN }

enum class GroupAgeUnit { NOW, SECONDS, MINUTES, HOURS }

data class GroupAge(val unit: GroupAgeUnit, val value: Int)

/** One rider as the phone shows it. */
data class GroupMemberInfo(
    val member: GroupMember,
    val isYou: Boolean,
    val initials: String,
    val colourIndex: Int,
    val distanceMeters: Double?,
    val bearingDegrees: Double?,
    val relation: GroupRelation,
    val ageSeconds: Int?,
) {
    val id: String get() = member.id
}

/** What the dash draws for one rider. */
data class GroupMark(
    val id: String,
    val initials: String,
    val colourIndex: Int,
    val latitude: Double,
    val longitude: Double,
    val distanceMeters: Double,
    val ageSeconds: Int,
    val state: GroupMemberState,
) {
    val colour: Int get() = colourOf(colourIndex)
    val lost: Boolean get() = state == GroupMemberState.LOST

    companion object {
        /** ARGB, opaque. */
        fun colourOf(index: Int): Int = 0xFF000000.toInt() or GroupRideConfig.PALETTE[Math.floorMod(index, GroupRideConfig.PALETTE.size)]
    }
}

data class GroupDashMarks(val marks: List<GroupMark>, val more: Int)

object GroupRideLogic {
    // ---------------------------------------------------------------- codes

    /** "abcd efgh", "K7QM-3WXD", "k7qm3wxd" -> "K7QM3WXD". null when it is not a code (length, ASCII, alphabet). */
    fun normalizeCode(raw: String?): String? {
        if (raw == null || raw.length > 32) return null
        val out = StringBuilder()
        for (ch in raw) {
            val c = ch.code
            // ASCII only (the server rejects anything else: "ß".uppercase() would fold to "SS").
            if (c !in 0x20..0x7E && c != 0x09) return null
            if (ch == ' ' || ch == '-' || ch == '\t') continue
            val up = ch.uppercaseChar()
            if (GroupRideConfig.ALPHABET.indexOf(up) < 0) return null
            out.append(up)
        }
        return if (out.length == GroupRideConfig.CODE_LENGTH) out.toString() else null
    }

    /** "K7QM3WXD" -> "K7QM-3WXD". Anything that is not 8 characters is returned as it is. */
    fun displayCode(code: String): String {
        val chars = code.uppercase(Locale.ROOT).filter { it != '-' && it != ' ' }
        if (chars.length != GroupRideConfig.CODE_LENGTH) return code
        return chars.substring(0, 4) + "-" + chars.substring(4)
    }

    /**
     * What the code field shows while the rider types or pastes: only code symbols, upper case, at most 8, a dash after the
     * fourth. A pasted link ending in /g/<code> gives its code, and so does a whole message with the code in it: the
     * invitation as it arrives by chat ("Join my group... Code: K7QM-3WXD (in the app...") used to give the first eight
     * letters of its words, a wrong code that looked right.
     */
    fun formatTyping(raw: String): String {
        if (raw.contains('/')) codeFromScan(raw)?.let { return displayCode(it) }
        if (raw.length > TYPED_MAX) return codeInText(raw)?.let { displayCode(it) } ?: ""
        val kept = StringBuilder()
        for (ch in raw.uppercase(Locale.ROOT)) {
            if (GroupRideConfig.ALPHABET.indexOf(ch) >= 0 && kept.length < GroupRideConfig.CODE_LENGTH) kept.append(ch)
        }
        return if (kept.length <= 4) kept.toString() else kept.substring(0, 4) + "-" + kept.substring(4)
    }

    /** Nobody types this much into the code field: it was pasted. */
    private const val TYPED_MAX = 20

    /** The first code written as the app writes it (four, a dash, four) in a longer text; null without one. */
    fun codeInText(text: String): String? {
        val t = text.uppercase(Locale.ROOT)
        fun symbol(i: Int) = i in t.indices && GroupRideConfig.ALPHABET.indexOf(t[i]) >= 0
        fun wordAt(i: Int) = i in t.indices && t[i].isLetterOrDigit()
        for (i in 4 until t.length - 4) {
            if (t[i] != '-' || wordAt(i - 5) || wordAt(i + 5)) continue
            if ((1..4).all { symbol(i - it) && symbol(i + it) }) return t.substring(i - 4, i) + t.substring(i + 1, i + 5)
        }
        return null
    }

    /** A scanned QR: the bare code ("K7QM-3WXD") or a link whose path ends in /g/<code>. null for anything else. */
    fun codeFromScan(payload: String?): String? {
        val text = payload?.trim() ?: return null
        if (text.isEmpty() || text.length > 300) return null
        normalizeCode(text)?.let { return it }
        val at = text.lastIndexOf("/g/")
        if (at < 0) return null
        var rest = text.substring(at + 3)
        val cut = rest.indexOfFirst { it == '?' || it == '#' || it == '/' }
        if (cut >= 0) rest = rest.substring(0, cut)
        return normalizeCode(rest)
    }

    // ---------------------------------------------------------------- names

    // The server's STRIP: controls, lone surrogates, private use, soft hyphen, Arabic letter mark, Mongolian vowel separator,
    // zero-width space, bidi marks and isolates, line/paragraph separators, word joiner and invisible operators, BOM,
    // interlinear annotation and the tag block. U+200C and U+200D (joiners) are NOT in it: emoji sequences need them.
    //
    // Done by hand on code points, not with regular expressions: java.util.regex is another engine on Android (ICU), where
    // the Unicode character class flag throws, and this object is loaded when the app starts (the JVM tests never saw it).
    private fun isStripped(cp: Int): Boolean =
        cp <= 0x1F || cp in 0x7F..0x9F ||                                                    // controls (Cc)
            cp in 0xD800..0xDFFF ||                                                          // lone surrogates (Cs)
            cp in 0xE000..0xF8FF || cp in 0xF0000..0xFFFFD || cp in 0x100000..0x10FFFD ||    // private use (Co)
            cp == 0x00AD || cp == 0x061C || cp == 0x180E || cp == 0x200B || cp == 0x200E || cp == 0x200F ||
            cp == 0x2028 || cp == 0x2029 || cp in 0x202A..0x202E || cp in 0x2060..0x2069 ||
            cp == 0xFEFF || cp in 0xFFF9..0xFFFB || cp in 0xE0000..0xE007F

    /** The markup characters the server removes: < > & " ' ` and the backslash. */
    private fun isMarkup(cp: Int): Boolean =
        cp == 0x3C || cp == 0x3E || cp == 0x26 || cp == 0x22 || cp == 0x27 || cp == 0x60 || cp == 0x5C

    /** Unicode White_Space, which is what the server's white space class matches. */
    private fun isSpace(cp: Int): Boolean =
        cp in 0x09..0x0D || cp == 0x20 || cp == 0x85 || cp == 0xA0 || cp == 0x1680 || cp in 0x2000..0x200A ||
            cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000

    /** Stripped characters count as a space, markup characters go, and every run of white space becomes one space. */
    private fun stripAndCollapse(text: String): String {
        val out = StringBuilder(text.length)
        var pendingSpace = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                isStripped(cp) || isSpace(cp) -> pendingSpace = true
                isMarkup(cp) -> Unit
                else -> {
                    if (pendingSpace && out.isNotEmpty()) out.append(' ')
                    pendingSpace = false
                    out.appendCodePoint(cp)
                }
            }
        }
        return out.toString()
    }

    private fun isMark(cp: Int): Boolean {
        val t = Character.getType(cp)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.ENCLOSING_MARK.toInt() ||
            t == Character.COMBINING_SPACING_MARK.toInt()
    }

    private fun isRegionalIndicator(cp: Int) = cp in 0x1F1E6..0x1F1FF
    private fun isEmojiModifier(cp: Int) = cp in 0x1F3FB..0x1F3FF
    private fun isJamoTrailing(cp: Int) = cp in 0x1160..0x11FF || cp in 0xD7B0..0xD7FF

    /** Grapheme clusters (an approximation of Intl.Segmenter: marks, emoji sequences with joiners and modifiers, flags, jamo). */
    internal fun clusters(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        val n = text.length
        while (i < n) {
            val start = i
            val first = text.codePointAt(i)
            i += Character.charCount(first)
            if (isRegionalIndicator(first) && i < n && isRegionalIndicator(text.codePointAt(i))) {
                i += Character.charCount(text.codePointAt(i))
            }
            while (i < n) {
                val cp = text.codePointAt(i)
                val len = Character.charCount(cp)
                if (isMark(cp) || isEmojiModifier(cp) || cp == 0x200C || isJamoTrailing(cp)) {
                    i += len
                } else if (cp == 0x200D) {
                    i += len
                    if (i < n) i += Character.charCount(text.codePointAt(i))   // the joined character belongs to the cluster
                } else break
            }
            out.add(text.substring(start, i))
        }
        return out
    }

    /**
     * The contract's display-name rule, as the server applies it: NFC, control / bidi / zero-width / soft-hyphen / tag /
     * private-use characters become a space, the markup characters `< > & " ' ``` and backslash are removed, runs of
     * spaces collapse, trimmed, at most 12 grapheme clusters (a cluster keeps at most 12 code points), empty becomes "Rider".
     */
    fun cleanDisplay(raw: String?): String {
        var t = (raw ?: "").let { if (it.length > 200) it.substring(0, 200) else it }
        t = try { Normalizer.normalize(t, Normalizer.Form.NFC) } catch (_: Exception) { t }
        t = stripAndCollapse(t).trim()
        val capped = clusters(t).take(GroupRideConfig.MAX_NAME_CHARS).joinToString("") { g ->
            if (g.codePointCount(0, g.length) > GroupRideConfig.MAX_CODE_POINTS_PER_CLUSTER) {
                g.substring(0, g.offsetByCodePoints(0, GroupRideConfig.MAX_CODE_POINTS_PER_CLUSTER))
            } else g
        }.trim()
        return capped.ifEmpty { GroupRideConfig.DEFAULT_NAME }
    }

    private fun isEmojiCluster(cluster: String): Boolean {
        if (cluster.isEmpty()) return false
        val cp = cluster.codePointAt(0)
        if (cp < 0x80) return false
        if (cp in 0x1F000..0x1FAFF) return true
        if (cp in 0x2600..0x27BF || cp in 0x2B00..0x2BFF || cp in 0x2300..0x23FF) return true
        // A symbol made an emoji by the presentation selector (such as the heart or the star).
        return cluster.contains('️') && !Character.isLetterOrDigit(cp)
    }

    private fun isLetterCluster(cluster: String) = cluster.isNotEmpty() && Character.isLetterOrDigit(cluster.codePointAt(0))

    /**
     * 1 or 2 letters for the dot: the first and the last word's first letters ("Ana Ruiz" -> "AR"); one word gives its first
     * two letters ("Manel" -> "MA"); a name that starts with an emoji gives that emoji alone. "?" when nothing is readable.
     */
    fun initials(name: String?): String {
        val words = cleanDisplay(name).split(' ').filter { it.isNotEmpty() }
        fun lettersOf(word: String): List<String> {
            val out = ArrayList<String>()
            for (g in clusters(word)) {
                if (isEmojiCluster(g)) { out.add(g); break }   // an emoji ends the scan: it is the initial
                if (isLetterCluster(g)) out.add(g)
            }
            return out
        }
        val all = words.map { lettersOf(it) }.filter { it.isNotEmpty() }
        val firstWord = all.firstOrNull() ?: return "?"
        val lead = firstWord.first()
        if (isEmojiCluster(lead)) return lead
        fun up(s: String) = s.uppercase(Locale.ROOT)
        return when {
            all.size >= 2 -> up(lead) + up(all.last().first())
            firstWord.size >= 2 -> up(firstWord[0]) + up(firstWord[1])
            else -> up(lead)
        }.let { r -> clusters(r).take(2).joinToString("") }
    }

    /**
     * The colour of each rider of a group, without repeats while the palette lasts, and never changing once given.
     * [previous] is what this phone has already given in this group (riders who left keep theirs); [present] are
     * the ids of those in the group now, in the server's order (the order of joining). A new rider gets his own
     * colour ([colourIndex]) unless a known rider still present has it, then the next free one going round the
     * palette; with the whole palette taken, his own. Rule shared with the iPhone app (15 Dec 2026: with seven
     * riders two pairs had the same colour).
     */
    fun stickyColours(previous: Map<String, Int>, present: List<String>): Map<String, Int> {
        val size = GroupRideConfig.PALETTE.size
        val out = LinkedHashMap(previous)
        val taken = BooleanArray(size)
        for (id in present) out[id]?.let { taken[Math.floorMod(it, size)] = true }
        for (id in present) {
            if (id in out) continue
            var index = colourIndex(id)
            if (taken.count { it } < size) {
                while (taken[index]) index = (index + 1) % size
                taken[index] = true
            }
            out[id] = index
        }
        return out
    }

    /** Stable colour of a rider: FNV-1a (32 bit) of the UTF-8 id, modulo the palette size. Same as the iPhone app. */
    fun colourIndex(id: String): Int {
        var h = 2_166_136_261L
        for (b in id.toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toLong() and 0xFF)
            h = (h * 16_777_619L) and 0xFFFF_FFFFL
        }
        return (h % GroupRideConfig.PALETTE.size).toInt()
    }

    // ---------------------------------------------------------------- URLs, headers, bodies

    fun url(base: String, call: GroupCall, code: String?): String? {
        val b = base.trim().trimEnd('/')
        if (b.isEmpty()) return null
        if (call == GroupCall.CREATE) return "$b/v2/grp"
        val clean = normalizeCode(code) ?: return null
        val tail = when (call) {
            GroupCall.JOIN -> "/join"
            GroupCall.POS -> "/pos"
            GroupCall.LEAVE -> "/leave"
            GroupCall.END -> "/end"
            GroupCall.ME -> "/me"
            GroupCall.AV -> "/av"
            GroupCall.ROUTE -> "/route"
            GroupCall.ROUTE_CLEAR -> "/route-clear"
            GroupCall.ROUTE_GET -> "/route-get"
            GroupCall.MSG -> "/msg"
            GroupCall.CREATE -> ""
        }
        return "$b/v2/grp/$clean$tail"
    }

    /** Body of create and join: only the display name. */
    fun displayBody(display: String?): JSONObject = JSONObject().put("display", cleanDisplay(display))

    fun isValidCoordinate(lat: Double, lon: Double) =
        lat.isFinite() && lon.isFinite() && abs(lat) <= 90.0 && abs(lon) <= 180.0

    /** Location speed (m/s, negative or NaN = unknown) to km/h, an integer in 0..400. */
    fun speedKmh(mps: Double): Int =
        if (!mps.isFinite() || mps <= 0.0) 0 else min(400, (mps * 3.6).roundToInt())

    /**
     * Body of a post. With a usable fix: lat, lon (5 decimals), spd (km/h, integer 0..400), hdg (0..359, left out when unknown
     * or when the rider is too slow for a reliable course) and ts (device fix time plus the clock skew). Without one: `{}`
     * ("I have no fix, just give me the others").
     */
    fun positionBody(
        lat: Double?, lon: Double?, speedMps: Double, courseDegrees: Double?, fixMs: Long, skewMs: Long,
    ): JSONObject {
        val body = JSONObject()
        if (lat == null || lon == null || !isValidCoordinate(lat, lon)) return body
        body.put("lat", (lat * 100_000).roundToLong() / 100_000.0)
        body.put("lon", (lon * 100_000).roundToLong() / 100_000.0)
        body.put("spd", speedKmh(speedMps))
        body.put("ts", fixMs + skewMs)
        // Under 1 m/s the course of a phone is the last one it knew, not a heading.
        if (courseDegrees != null && courseDegrees.isFinite() && courseDegrees >= 0.0 && speedMps >= 1.0) {
            body.put("hdg", normalizeDegrees(courseDegrees).roundToInt() % 360)
        }
        return body
    }

    // ---------------------------------------------------------------- answers

    private fun parseObject(text: String?): JSONObject? = try {
        if (text.isNullOrBlank()) null else JSONObject(text)
    } catch (_: Exception) { null }

    /** A finite number, or null (strings, booleans, JSON null and anything else are not numbers). */
    private fun number(o: JSONObject, key: String): Double? {
        val v = o.opt(key)
        if (v !is Number) return null
        val d = v.toDouble()
        return if (d.isFinite()) d else null
    }

    private fun long(o: JSONObject, key: String): Long? = number(o, key)?.takeIf { abs(it) < 9e15 }?.toLong()

    private fun string(o: JSONObject, key: String): String? {
        val v = o.opt(key)
        return if (v is String && v.isNotEmpty()) v else null
    }

    fun parseLimits(o: JSONObject?): GroupLimits {
        if (o == null) return GroupLimits()
        val d = GroupLimits()
        fun pick(key: String, current: Int): Int {
            val v = long(o, key)
            return if (v != null && v > 0 && v < 10_000_000) v.toInt() else current
        }
        return GroupLimits(
            riders = pick("riders", d.riders), maxHours = pick("maxHours", d.maxHours),
            codeLength = pick("codeLength", d.codeLength), nameChars = pick("nameChars", d.nameChars),
            posMinGapMs = pick("posMinGapMs", d.posMinGapMs), stoppedAfterMs = pick("stoppedAfterMs", d.stoppedAfterMs),
            lostAfterMs = pick("lostAfterMs", d.lostAfterMs),
        )
    }

    /** `200 {code, riderId, token, expiresAt, creator, limits}`. Unknown fields are ignored. */
    fun parseCreated(text: String?): GroupCreated? {
        val o = parseObject(text) ?: return null
        val code = normalizeCode(string(o, "code")) ?: return null
        val riderId = string(o, "riderId") ?: return null
        val token = string(o, "token") ?: return null
        val expires = long(o, "expiresAt") ?: return null
        return GroupCreated(code, riderId, token, expires, string(o, "creator"), parseLimits(o.optJSONObject("limits")))
    }

    /** `200 {riderId, token, expiresAt, creator}`. */
    fun parseJoined(text: String?): GroupJoined? {
        val o = parseObject(text) ?: return null
        val riderId = string(o, "riderId") ?: return null
        val token = string(o, "token") ?: return null
        val expires = long(o, "expiresAt") ?: return null
        return GroupJoined(riderId, token, expires, string(o, "creator"))
    }

    private fun stateOf(raw: String?): GroupMemberState = when (raw) {
        "moving" -> GroupMemberState.MOVING
        "stopped" -> GroupMemberState.STOPPED
        "left" -> GroupMemberState.LEFT
        else -> GroupMemberState.LOST   // "lost" and anything unknown: no fresh position can be assumed
    }

    /**
     * `200 {members, you, creator, expiresAt, serverTs, throttled?}`. Unknown fields are ignored; position fields may be null
     * (lat and lon count only when both are valid); members are keyed by `id`, the first of a repeated id wins.
     */
    fun parsePos(text: String?): GroupPosResponse? {
        val o = parseObject(text) ?: return null
        val you = string(o, "you") ?: return null
        val list = o.optJSONArray("members") ?: return null
        val members = ArrayList<GroupMember>()
        val seen = HashSet<String>()
        for (i in 0 until list.length()) {
            val m = list.optJSONObject(i) ?: continue
            val id = string(m, "id") ?: continue
            if (!seen.add(id)) continue
            var lat = number(m, "lat")
            var lon = number(m, "lon")
            if (lat == null || lon == null || !isValidCoordinate(lat, lon)) { lat = null; lon = null }
            val name = (m.opt("n") as? String)?.let { cleanDisplay(it) } ?: GroupRideConfig.DEFAULT_NAME
            members.add(
                GroupMember(
                    id = id, name = name, lat = lat, lon = lon,
                    speedKmh = number(m, "spd")?.let { it.roundToInt().coerceIn(0, 400) },
                    heading = number(m, "hdg")?.let { normalizeDegrees(it).roundToInt() % 360 },
                    tsMs = long(m, "ts"), state = stateOf(m.opt("st") as? String),
                    avatarRev = (m.opt("av") as? String)?.takeIf { it.length in 1..16 },
                ),
            )
        }
        return GroupPosResponse(
            members = members, you = you, expiresAtMs = long(o, "expiresAt"), serverTsMs = long(o, "serverTs"),
            throttled = o.opt("throttled") == true, creator = string(o, "creator"),
            caps = o.optJSONArray("caps")?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String }.toSet() } ?: emptySet(),
            rtPresent = o.has("rt"),
            rt = (o.opt("rt") as? String)?.takeIf { it.length in 1..16 },
            mq = parseMq(o.optJSONArray("mq")),
        )
    }

    /** Quick messages of a known kind with an id and a sender; anything else is skipped. */
    fun parseMq(a: org.json.JSONArray?): List<GroupMsg> {
        if (a == null) return emptyList()
        val out = ArrayList<GroupMsg>()
        for (i in 0 until minOf(a.length(), 60)) {
            val m = a.optJSONObject(i) ?: continue
            val id = (m.opt("id") as? String)?.takeIf { it.length in 1..16 } ?: continue
            val from = (m.opt("from") as? String)?.takeIf { it.length in 1..16 } ?: continue
            val k = (m.opt("k") as? String)?.takeIf { it in QUICK_KINDS } ?: continue
            var lat = number(m, "lat"); var lon = number(m, "lon")
            if (lat == null || lon == null || !isValidCoordinate(lat, lon)) { lat = null; lon = null }
            out += GroupMsg(id, from, k, long(m, "t") ?: 0L, lat, lon, (m.opt("n") as? String)?.filter { !it.isISOControl() }?.trim()?.take(40)?.takeIf { it.isNotEmpty() })
        }
        return out
    }

    val QUICK_KINDS = setOf("fuel", "wait", "stop", "help", "ok")

    /** The revision in the answer of route and route-get; null when there is none. */
    fun parseRt(text: String?): String? = (parseObject(text)?.opt("rt") as? String)?.takeIf { it.length in 1..16 }

    fun parseError(text: String?): GroupErrorInfo {
        val o = parseObject(text) ?: return GroupErrorInfo()
        return GroupErrorInfo(code = o.opt("error") as? String, retryMs = long(o, "retryMs"), serverTsMs = long(o, "serverTs"))
    }

    /** What the watch is told about a quick message (agreed with iOS): sent, wait:<s>, offline, nofix, nogroup, failed. */
    fun quickAnswer(status: Int, code: String?, retryMs: Long?): String = when {
        status in 200..299 -> "sent"
        status == 0 -> "offline"
        status == 429 -> "wait:${((retryMs ?: 10_000L) + 999L) / 1000L}"
        code == "no_position" || code == "no_fix" -> "nofix"
        status == 401 || status == 404 || status == 410 -> "nogroup"
        else -> "failed"
    }

    /** Every status and error code of the contract mapped to what the client does. `status` 0 = no answer (network). */
    fun outcome(call: GroupCall, status: Int, body: String?): GroupOutcome {
        if (status in 200..299) return GroupOutcome.Ok
        val info = parseError(body)
        val code = info.code ?: ""
        return when (status) {
            426 -> GroupOutcome.UpgradeRequired
            401 -> GroupOutcome.NotMember
            403 -> if (code == "not_creator" || call == GroupCall.END) GroupOutcome.NotCreator else GroupOutcome.Bug
            // Only the contract's own answer means "the group is over": any other 404 (not_found: a wrong route, a proxy)
            // must not make the rider lose the group.
            404 -> if (code == "unknown_group") (if (call == GroupCall.JOIN) GroupOutcome.WrongCode else GroupOutcome.GroupOver)
            else GroupOutcome.Backoff
            410 -> if (call == GroupCall.JOIN) GroupOutcome.WrongCode else GroupOutcome.GroupOver
            409 -> if (code == "full") GroupOutcome.Full else GroupOutcome.Backoff
            400 -> when (code) {
                "bad_code" -> GroupOutcome.WrongCode
                "bad_pos", "bad_json" -> if (call == GroupCall.POS) GroupOutcome.DropFix else GroupOutcome.Bug
                "bad_ts" -> info.serverTsMs?.let { GroupOutcome.Resync(it) } ?: GroupOutcome.DropFix
                else -> GroupOutcome.Bug
            }
            413 -> GroupOutcome.Bug
            429 -> {
                val ms = info.retryMs
                when {
                    ms != null && ms > 0 -> GroupOutcome.Wait(min(600_000L, max(GroupRideConfig.MIN_GAP_MS, ms)))
                    call == GroupCall.CREATE && (code == "rate_limited" || code == "busy") -> GroupOutcome.Busy
                    else -> GroupOutcome.Wait(GroupRideConfig.DEFAULT_WAIT_MS)
                }
            }
            else -> GroupOutcome.Backoff   // 5xx, 503 unavailable, 0 (no network), anything unknown
        }
    }

    /** What the screen says for an outcome (null when there is nothing to say). */
    fun issue(outcome: GroupOutcome): GroupIssue? = when (outcome) {
        GroupOutcome.Ok, GroupOutcome.DropFix, is GroupOutcome.Resync -> null
        GroupOutcome.WrongCode -> GroupIssue.WRONG_CODE
        GroupOutcome.GroupOver -> GroupIssue.ENDED
        GroupOutcome.Full -> GroupIssue.FULL
        GroupOutcome.NotMember -> GroupIssue.REMOVED
        GroupOutcome.NotCreator -> GroupIssue.NOT_CREATOR
        GroupOutcome.UpgradeRequired -> GroupIssue.UPDATE_NEEDED
        is GroupOutcome.Wait -> GroupIssue.WAITING
        GroupOutcome.Busy -> GroupIssue.BUSY
        GroupOutcome.Bug, GroupOutcome.Backoff -> GroupIssue.NOT_REACHABLE
    }

    /** Outcomes after which the group is gone from this device (the token is forgotten). */
    fun endsMembership(outcome: GroupOutcome, call: GroupCall): Boolean {
        if (call == GroupCall.JOIN || call == GroupCall.CREATE) return false
        return outcome == GroupOutcome.GroupOver || outcome == GroupOutcome.NotMember
    }

    // ---------------------------------------------------------------- cadence

    /** Milliseconds between posts: 10 s while moving, 30 s when stopped (or when nothing is known). */
    fun cadenceMs(moving: Boolean): Long = if (moving) GroupRideConfig.MOVING_GAP_MS else GroupRideConfig.STOPPED_GAP_MS

    fun isMoving(speedKmh: Int?): Boolean = speedKmh != null && speedKmh >= GroupRideConfig.MOVING_FROM_KMH

    /** 10, 20, 40, 60, 60... s after the 1st, 2nd, 3rd... failure in a row; 0 with no failure. */
    fun backoffMs(failures: Int): Long {
        if (failures <= 0) return 0L
        val exponent = min(failures - 1, 3)
        return min(GroupRideConfig.BACKOFF_MAX_MS, (10_000.0 * 2.0.pow(exponent)).toLong())
    }

    /** Wait before the next post. Never under 3 s; with failures never under the back-off; [extraWaitMs] carries a 429's wait. */
    fun nextDelayMs(
        moving: Boolean, failures: Int, extraWaitMs: Long = 0L, offline: Boolean = false,
        /** 0..1, taken off an offline wait (up to a quarter): forty bikes out of the same tunnel do not all call at once. */
        chance: Double = 0.0,
    ): Long {
        val back = backoffMs(failures).let {
            if (offline) (min(it, GroupRideConfig.OFFLINE_MAX_MS) * (1.0 - 0.25 * chance.coerceIn(0.0, 1.0))).toLong() else it
        }
        return max(max(GroupRideConfig.MIN_GAP_MS, cadenceMs(moving)), max(back, extraWaitMs))
    }

    /** The others as they must be shown when this phone has had no answer for a while: nobody is known to be on the move. */
    fun silent(members: List<GroupMember>, you: String): List<GroupMember> = members.map {
        if (it.id != you && (it.state == GroupMemberState.MOVING || it.state == GroupMemberState.STOPPED)) it.copy(state = GroupMemberState.LOST) else it
    }

    /** The fix may be sent when it is not older than 45 s; otherwise the post carries no position. */
    fun fixIsUsable(fixAgeMs: Long): Boolean = fixAgeMs in -5_000L..GroupRideConfig.MAX_FIX_AGE_MS

    // ---------------------------------------------------------------- clock

    /** skew = serverTs - deviceNow. Add it to a device timestamp to get server time. */
    fun skewMs(serverTsMs: Long, deviceNowMs: Long): Long = serverTsMs - deviceNowMs

    /** Seconds since [tsMs] (a server-time stamp) according to the server clock estimated with [skewMs]. */
    fun ageSeconds(tsMs: Long, nowMs: Long, skewMs: Long): Int = max(0L, (nowMs + skewMs - tsMs) / 1000L).toInt()

    fun age(seconds: Int): GroupAge {
        val s = max(0, seconds)
        return when {
            s < 5 -> GroupAge(GroupAgeUnit.NOW, 0)
            s < 60 -> GroupAge(GroupAgeUnit.SECONDS, s)
            s < 3600 -> GroupAge(GroupAgeUnit.MINUTES, s / 60)
            else -> GroupAge(GroupAgeUnit.HOURS, s / 3600)
        }
    }

    // ---------------------------------------------------------------- geometry

    fun normalizeDegrees(degrees: Double): Double {
        var d = degrees % 360.0
        if (d < 0) d += 360.0
        return d
    }

    /** Great-circle distance in metres. */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val rad = Math.PI / 180
        val p1 = lat1 * rad
        val p2 = lat2 * rad
        val dp = (lat2 - lat1) * rad
        val dl = (lon2 - lon1) * rad
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(a), sqrt(max(0.0, 1 - a)))
    }

    /** Initial bearing from the first point to the second, degrees clockwise from north, 0 until 360. */
    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val rad = Math.PI / 180
        val p1 = lat1 * rad
        val p2 = lat2 * rad
        val dl = (lon2 - lon1) * rad
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return normalizeDegrees(atan2(y, x) / rad)
    }

    /** Straight-line "ahead / behind" of a rider relative to my course. Unknown without a course (unless very near). */
    fun relation(bearing: Double, heading: Double?, distance: Double): GroupRelation {
        if (distance < GroupRideConfig.NEAR_METERS) return GroupRelation.NEAR
        if (heading == null || !heading.isFinite()) return GroupRelation.UNKNOWN
        var diff = normalizeDegrees(bearing - heading)
        if (diff > 180) diff -= 360
        return if (abs(diff) <= 90) GroupRelation.AHEAD else GroupRelation.BEHIND
    }

    /** "42 m", "850 m" (to 10 m from 100 m), "1.4 km" from 995 m; imperial gives miles. The decimal separator follows [locale]. */
    fun distanceText(meters: Double, imperial: Boolean = false, locale: Locale = Locale.getDefault()): String {
        val m = max(0.0, meters)
        if (imperial) return FmtCore.distance(m, true, locale, if (m < 16_090.0) 1 else 0)
        if (m < 100) return "${m.roundToInt()} m"
        if (m < 995) return "${(m / 10).roundToInt() * 10} m"
        return FmtCore.distance(m, false, locale, 1)
    }

    // ---------------------------------------------------------------- what each screen shows

    /**
     * The members as the phone lists them, with distance, direction and age from me ([myLat]/[myLon] null without a fix).
     * You first, then the ones with a position nearest first, then the rest by name.
     */
    fun infos(
        members: List<GroupMember>, you: String, myLat: Double?, myLon: Double?, heading: Double?, nowMs: Long, skewMs: Long,
        /** From [stickyColours]; null: each rider's own colour, repeats and all. */
        colours: Map<String, Int>? = null,
    ): List<GroupMemberInfo> {
        val built = members.map { m ->
            var distance: Double? = null
            var bearing: Double? = null
            var relation = GroupRelation.UNKNOWN
            val lat = m.lat
            val lon = m.lon
            if (myLat != null && myLon != null && lat != null && lon != null && m.id != you) {
                val d = distanceMeters(myLat, myLon, lat, lon)
                val b = bearingDegrees(myLat, myLon, lat, lon)
                distance = d; bearing = b
                relation = relation(b, heading, d)
            }
            GroupMemberInfo(
                member = m, isYou = m.id == you, initials = initials(m.name), colourIndex = colours?.get(m.id) ?: colourIndex(m.id),
                distanceMeters = distance, bearingDegrees = bearing, relation = relation,
                ageSeconds = m.tsMs?.let { ageSeconds(it, nowMs, skewMs) },
            )
        }
        fun rank(i: GroupMemberInfo) = when {
            i.isYou -> 0
            i.member.hasPosition && i.member.state != GroupMemberState.LOST -> 1
            i.member.hasPosition -> 2
            else -> 3
        }
        return built.sortedWith { a, b ->
            val ra = rank(a)
            val rb = rank(b)
            when {
                ra != rb -> ra.compareTo(rb)
                a.distanceMeters != null && b.distanceMeters != null && a.distanceMeters != b.distanceMeters ->
                    a.distanceMeters.compareTo(b.distanceMeters)
                a.member.name != b.member.name -> a.member.name.compareTo(b.member.name)
                else -> a.member.id.compareTo(b.member.id)
            }
        }
    }

    /**
     * The marks for the dash: everybody else with a position, nearest first, at most 6; the rest is only counted ("+N").
     * Riders who left, who never had a position, or who have been lost for over ten minutes are not drawn.
     */
    fun dashMarks(infos: List<GroupMemberInfo>): GroupDashMarks {
        val sorted = drawable(infos)
        val marks = sorted.take(GroupRideConfig.MAX_DASH_MARKS).map { markOf(it) }
        return GroupDashMarks(marks, max(0, sorted.size - marks.size))
    }

    /** Every rider that can be drawn (the phone's group map has room for all of them), nearest first. */
    fun allMarks(infos: List<GroupMemberInfo>): List<GroupMark> = drawable(infos).map { markOf(it) }

    private fun drawable(infos: List<GroupMemberInfo>): List<GroupMemberInfo> {
        val usable = infos.filter { i ->
            val lat = i.member.lat
            val lon = i.member.lon
            when {
                i.isYou || i.member.state == GroupMemberState.LEFT || lat == null || lon == null -> false
                !isValidCoordinate(lat, lon) -> false
                i.member.state == GroupMemberState.LOST && (i.ageSeconds ?: 0) > GroupRideConfig.DASH_MAX_LOST_AGE_S -> false
                else -> true
            }
        }
        return usable.sortedWith { a, b ->
            val da = a.distanceMeters ?: Double.MAX_VALUE
            val db = b.distanceMeters ?: Double.MAX_VALUE
            if (da != db) da.compareTo(db) else a.member.id.compareTo(b.member.id)
        }
    }

    private fun markOf(i: GroupMemberInfo) = GroupMark(
        id = i.member.id, initials = i.initials, colourIndex = i.colourIndex, latitude = i.member.lat!!,
        longitude = i.member.lon!!, distanceMeters = i.distanceMeters ?: 0.0, ageSeconds = i.ageSeconds ?: 0,
        state = i.member.state,
    )

    /** Riders that count for "N riders" on a card: everybody the server lists except the ones who left. */
    fun activeCount(members: List<GroupMember>): Int = members.count { it.state != GroupMemberState.LEFT }

    // ---------------------------------------------------------------- time left

    fun remainingSeconds(expiresAtMs: Long, nowMs: Long): Int = max(0L, (expiresAtMs - nowMs) / 1000L).toInt()

    fun isExpired(expiresAtMs: Long, nowMs: Long): Boolean = nowMs >= expiresAtMs

    /** "1:05" (hours:minutes). */
    fun remainingText(seconds: Int): String {
        val s = max(0, seconds)
        return String.format(Locale.ROOT, "%d:%02d", s / 3600, (s % 3600) / 60)
    }

    // ---------------------------------------------------------------- the stored group

    fun sessionToJson(s: GroupSession): String = JSONObject()
        .put("code", s.code).put("riderId", s.riderId).put("token", s.token).put("expiresAt", s.expiresAtMs)
        .put("display", s.display).put("creator", s.creator ?: JSONObject.NULL).put("createdHere", s.createdHere)
        .put("consented", s.consented)
        .apply { if (s.hidden.isNotEmpty()) put("hidden", org.json.JSONArray(s.hidden.sorted())) }
        .toString()

    fun sessionFromJson(text: String?): GroupSession? {
        val o = parseObject(text) ?: return null
        val code = normalizeCode(string(o, "code")) ?: return null
        return GroupSession(
            code = code, riderId = string(o, "riderId") ?: return null, token = string(o, "token") ?: return null,
            expiresAtMs = long(o, "expiresAt") ?: return null, display = cleanDisplay(o.opt("display") as? String),
            creator = string(o, "creator"), createdHere = o.opt("createdHere") == true,
            consented = o.opt("consented") != false,
            hidden = o.optJSONArray("hidden")?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String }.toSet() } ?: emptySet(),
        )
    }

    /** Whether this rider may end the group: `creator` of the last answer equals the rider's id (else: created here). */
    fun isCreator(creator: String?, riderId: String, createdHere: Boolean): Boolean =
        if (creator != null) creator == riderId else createdHere

    // ---------------------------------------------------------------- hide and report a rider

    /** Where the reports of a rider go: the project's published contact, the same as in the privacy policy. */
    const val REPORT_ADDRESS = "hola@ridescreen.app"
    private const val REPORT_SUBJECT = "RideScreen group: report of a rider"

    /**
     * What the screens show of the riders this rider chose to hide: a neutral [name] and no photo. The rest stays, so they
     * are still counted and still on the phone's map. Never applies to me.
     */
    fun maskHidden(members: List<GroupMember>, hidden: Set<String>, you: String, name: String): List<GroupMember> =
        if (hidden.isEmpty()) members
        else members.map { if (it.id != you && it.id in hidden) it.copy(name = name, avatarRev = null) else it }

    /** The mail of a report: nickname, member id and the time, nothing else (never the group's code or a position). */
    fun reportBody(nickname: String, memberId: String, atMs: Long): String {
        val time = java.time.Instant.ofEpochMilli(atMs).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        return "Nickname: $nickname\nMember id: $memberId\nTime (UTC): $time\n"
    }

    /** The same report as plain text, to copy when no app can open the mail: the address, then the text. */
    fun reportText(nickname: String, memberId: String, atMs: Long): String =
        REPORT_ADDRESS + "\n\n" + reportBody(nickname, memberId, atMs)

    fun reportUri(nickname: String, memberId: String, atMs: Long): String {
        fun enc(t: String) = java.net.URLEncoder.encode(t, "UTF-8").replace("+", "%20")
        return "mailto:$REPORT_ADDRESS?subject=${enc(REPORT_SUBJECT)}&body=${enc(reportBody(nickname, memberId, atMs))}"
    }

    // ---------------------------------------------------------------- share text

    /** Short text for the share sheet: the code only, no link. [template] has one %1$s. */
    fun shareText(code: String, template: String): String = String.format(Locale.ROOT, template, displayCode(code))
}
