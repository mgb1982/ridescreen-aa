// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.text.Normalizer
import java.util.Locale

/**
 * The design gallery: our own catalogue of dash packs, published on ridescreen.app, read and ordered. No I/O here
 * ([DashGalleryStore] does it), so the rules are unit tested. They are the iPhone app's: only https on ridescreen.app
 * under /dashpacks/, unreadable entries dropped one by one, entries in a newer design format hidden.
 */
object DashGallery {
    const val INDEX_URL = "https://ridescreen.app/dashpacks/index.json"
    private const val HOST = "ridescreen.app"
    private const val FOLDER = "/dashpacks/"
    /** The newest catalogue version this app reads; a bigger one means "update the app". */
    const val SUPPORTED_VERSION = 1
    const val MAX_INDEX_BYTES = 2L * 1024 * 1024
    const val MAX_PREVIEW_BYTES = 3L * 1024 * 1024
    private const val HALF_DONE_MS = 60L * 60 * 1000

    /**
     * Which saved pictures go: the ones used longest ago once all of them pass [max] bytes, and downloads left half done.
     * Each date is read once: showing a picture renews its date, and sorting by dates that change meanwhile closed the
     * app ("Comparison method violates its general contract", 3.1, 28 Dec 2026). A download under way is not left half done.
     */
    fun <T> picturesToDelete(files: List<T>, name: (T) -> String, bytes: (T) -> Long, usedAt: (T) -> Long, now: Long, max: Long): List<T> {
        val (half, whole) = files.map { it to usedAt(it) }.partition { name(it.first).endsWith(".tmp") }
        var total = 0L
        return half.filter { now - it.second > HALF_DONE_MS }.map { it.first } +
            whole.sortedByDescending { it.second }.map { it.first }.filter { total += bytes(it); total > max }
    }
    /** "Just arrived": as many designs as on the web. */
    const val NEWEST = 12
    /** A design carries the "New" badge this many days. */
    const val NEW_DAYS = 7

    class Group(val id: String, val names: Map<String, String>)

    /** One file of the catalogue, its id, size, hash and addresses already checked. */
    class Item(
        val id: String,
        val version: Int,
        val names: Map<String, String>,
        val descriptions: Map<String, String>,
        val author: String,
        val fileUrl: String,
        val size: Long,
        val sha256: String,
        val previewUrl: String,
        val hasMap: Boolean,
        val group: String?,
        /** AAAA-MM-DD, or "" when the catalogue doesn't say. */
        val added: String,
        val versionOf: String?,
        /** The same design (same id) with its labels in English. */
        val english: Item?,
        val isEnglish: Boolean = false,
    )

    /** What the rider sees as one design: the main one first, then its other versions. */
    class Card(val versions: List<Item>) {
        val main: Item get() = versions[0]
        val id: String get() = main.id
        val hasMap: Boolean get() = versions.any { it.hasMap }
    }

    class Catalogue(val groups: List<Group>, val cards: List<Card>, private val popularIds: List<String>, val hiddenByFormat: Int) {
        private val cardOf: Map<String, Card> = HashMap<String, Card>().apply {
            for (c in cards) for (v in c.versions) put(v.id, c)
        }

        fun card(id: String): Card? = cardOf[id]
        val popular: List<Card> get() = popularIds.mapNotNull { cardOf[it] }.distinct()
        /** Newest first; on the same day, the order of the catalogue. */
        val newest: List<Card> get() = cards.filter { it.main.added.isNotEmpty() }.sortedByDescending { it.main.added }.take(NEWEST)
        fun inGroup(id: String): List<Card> = cards.filter { it.main.group == id }

        /**
         * Every word of [query] in a name (any language), the author or the group's name; accents and case don't matter.
         * The ones with it in the name come first: "neon" gives Neon Garage before the rest of the neon theme.
         */
        fun search(query: String, withMap: Boolean, group: String? = null): List<Card> {
            val words = plain(query).split(' ').filter { it.isNotEmpty() }
            val groupNames = groups.associate { it.id to it.names.values.joinToString(" ") }
            return cards.filter { c ->
                (!withMap || c.hasMap) && (group == null || c.main.group == group) && (words.isEmpty() || run {
                    val all = plain(c.versions.joinToString(" ") { it.names.values.joinToString(" ") + " " + it.author } + " " + groupNames[c.main.group].orEmpty())
                    words.all { it in all }
                })
            }.sortedBy { c ->
                if (words.isEmpty()) return@sortedBy 0
                val names = plain(c.versions.joinToString(" ") { it.names.values.joinToString(" ") })
                if (words.all { it in names }) 0 else 1
            }
        }
    }

    sealed class Parsed {
        class Ok(val catalogue: Catalogue) : Parsed()
        object TooNew : Parsed()
        object Invalid : Parsed()
    }

    fun parse(text: String): Parsed {
        val root = try { JSONObject(text) } catch (_: Exception) { return Parsed.Invalid }
        val version = root.optInt("version", 0)
        if (version < 1) return Parsed.Invalid
        if (version > SUPPORTED_VERSION) return Parsed.TooNew
        val packs = root.optJSONArray("packs") ?: return Parsed.Invalid
        val seen = HashSet<String>()
        val items = ArrayList<Item>()
        var hidden = 0
        for (i in 0 until packs.length()) {
            val o = packs.optJSONObject(i) ?: continue
            val format = if (o.has("format")) o.opt("format") as? Int ?: continue else 1
            if (format > DashPack.FORMAT_MAX) { hidden++; continue }
            if (format < 1 || !forAndroid(o)) continue
            val item = item(o, o) ?: continue
            if (seen.add(item.id)) items += item
        }
        val groups = (root.optJSONArray("groups") ?: JSONArray()).objects()
            .mapNotNull { g -> g.optString("id").takeIf { it.isNotEmpty() }?.let { Group(it, texts(g, "name")) } }
        val popular = root.optJSONArray("popular") ?: JSONArray()
        return Parsed.Ok(Catalogue(groups, cards(items), (0 until popular.length()).map { popular.optString(it) }, hidden))
    }

    /** [o] has the file's own data; [pack] the design it belongs to (the English one only brings its file). */
    private fun item(o: JSONObject, pack: JSONObject): Item? {
        val id = pack.optString("id")
        val version = o.optInt("version", 0)
        val size = o.optLong("size", 0)
        val sha = o.optString("sha256").lowercase(Locale.ROOT)
        val file = o.optString("file")
        if (!DashPack.isValidId(id) || version < 1 || size <= 0 || size > DashPack.MAX_ZIP_BYTES || !SHA.matches(sha)) return null
        if (!file.endsWith("." + DashPack.FILE_EXT)) return null
        val fileUrl = resolve(file) ?: return null
        val previewUrl = resolve(o.optString("preview")) ?: return null
        val english = if (o === pack) o.optJSONObject("variants")?.optJSONObject("en")?.let { item(it, pack) } else null
        return Item(
            id = id, version = version, names = texts(pack, "name"), descriptions = texts(pack, "description"),
            author = pack.optString("author"), fileUrl = fileUrl, size = size, sha256 = sha, previewUrl = previewUrl,
            hasMap = pack.optBoolean("hasMap", false), group = pack.optString("group").ifEmpty { null },
            added = pack.optString("added").takeIf { DATE.matches(it) }.orEmpty(),
            versionOf = pack.optString("versionOf").ifEmpty { null }, english = english, isEnglish = o !== pack,
        )
    }

    /** A version whose main design isn't listed stands on its own. */
    private fun cards(items: List<Item>): List<Card> {
        val ids = items.filter { it.versionOf == null || it.versionOf == it.id }.map { it.id }.toSet()
        val others = items.filter { it.id !in ids && it.versionOf in ids }.groupBy { it.versionOf }
        return items.filter { it.id in ids || it.versionOf !in ids }.map { Card(listOf(it) + others[it.id].orEmpty()) }
    }

    private fun forAndroid(o: JSONObject): Boolean {
        val p = o.optJSONArray("platforms") ?: return true
        return (0 until p.length()).any { p.optString(it).equals("android", ignoreCase = true) }
    }

    private val SHA = Regex("[0-9a-f]{64}")
    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

    private fun texts(o: JSONObject, key: String): Map<String, String> {
        val t = o.optJSONObject(key) ?: return emptyMap()
        return t.keys().asSequence().associateWith { t.optString(it) }.filterValues { it.isNotBlank() }
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    /** The rider's language, then English, then Spanish, then whatever there is. */
    fun text(texts: Map<String, String>, lang: String): String? =
        texts[lang] ?: texts["en"] ?: texts["es"] ?: texts.values.firstOrNull()

    private fun plain(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT).trim()
    private val MARKS = Regex("\\p{Mn}+")

    fun isNew(added: String, today: java.time.LocalDate): Boolean = try {
        added.isNotEmpty() && java.time.LocalDate.parse(added).plusDays(NEW_DAYS.toLong()).isAfter(today)
    } catch (_: Exception) { false }

    // ── addresses ───────────────────────────────────────────────────────────────────────────

    /** Our own site, over https, under /dashpacks/, with nothing odd in the address. Redirects are checked with it too. */
    fun isConfined(url: String): Boolean {
        val low = url.lowercase(Locale.ROOT)
        if ('\\' in url || "%2f" in low || "%5c" in low || "%2e" in low) return false
        val u = try { URI(url) } catch (_: Exception) { return false }
        if (!u.scheme.equals("https", ignoreCase = true) || !u.host.equals(HOST, ignoreCase = true) || u.port != -1) return false
        if (u.rawUserInfo != null || u.rawQuery != null || u.rawFragment != null) return false
        val path = u.rawPath ?: return false
        return path.startsWith(FOLDER) && path.split('/').none { it == "." || it == ".." }
    }

    /** A path of the catalogue against its own address; null when the result leaves the site or the folder. */
    fun resolve(reference: String, base: String = INDEX_URL): String? {
        if (reference.isEmpty()) return null
        return try { URI(base).resolve(reference).toString() } catch (_: Exception) { null }?.takeIf { isConfined(it) }
    }

    private val COUNTED = Regex("[a-z0-9-]{1,40}")

    /**
     * The name an installed design is counted by: its file's, so its Spanish and English labels are told apart, as in the
     * web's own count. Null: not a name the server takes.
     */
    fun countId(fileUrl: String): String? =
        fileUrl.substringAfterLast('/').removeSuffix("." + DashPack.FILE_EXT).takeIf { COUNTED.matches(it) }

    // ── what is on the phone ────────────────────────────────────────────────────────────────

    enum class State { ABSENT, INSTALLED, UPDATE }

    /**
     * [installedVersion]: the version of the design with this id on the phone, null when there is none.
     * [installedSha]: the catalogue file it came from, null when it came another way (a chat, the editor).
     * [otherLabels]: the same design with its labels in the other language; both files have the same id, so with that
     * one on the phone this one can still be put in its place.
     */
    fun state(item: Item, otherLabels: Item?, installedVersion: Int?, installedSha: String?): State = when {
        installedVersion == null -> State.ABSENT
        installedSha == item.sha256 -> State.INSTALLED
        installedSha != null && installedSha == otherLabels?.sha256 -> State.ABSENT
        item.version > installedVersion -> State.UPDATE
        else -> State.INSTALLED
    }
}
