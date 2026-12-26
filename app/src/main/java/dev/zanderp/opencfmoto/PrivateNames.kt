// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * Names that point at the rider or at whoever is around: the bike's Wi-Fi and the name given to it, Bluetooth devices,
 * the neighbours' Wi-Fi Direct ones, contacts and places. The anonymous report never carries them (PRIVACY.md), and
 * 76 of 201 crash reports did, in the end of the log that goes with a crash (25 Dec 2026).
 */
internal object PrivateNames {
    private const val MASK = "***"

    /** Lines of the radios and of the buttons: what they put between quotes is a network or somebody's device. */
    private val radio = Regex("""\[(?:P2P|WARMUP|WATCH|WIFI|BT-TRIG|PKE|PKE-unlock|OBD|BLE|BLENET|BTNET|DISC|REMOTE|BTN)]""")
    /** Between single or double quotes; the apostrophe of "the bike's" or of "Ana's phone" is not one of them. */
    private val quoted = Regex("""(?<![\p{L}\p{N}])'(?:[^'\n]|'(?=\p{L})){1,80}'(?!\p{L})|"[^"\n]{1,80}"""")
    /** Names those lines write without quotes, each with what goes before and after it. */
    private val bare = listOf(
        Regex("""(\[BT-TRIG] (?:trigger device )?)(?!\?)(\S.*?)( \((?:\*\*|[0-9A-Fa-f]{2}):)"""),
        Regex("""(\[(?:BLENET|BTNET)] (?:GATT to|dash) )(\S.*?)( (?:\*\*|[0-9A-Fa-f]{2}):)"""),
        Regex("""(\[BLE] .*? name=)(.+?)( rssi=| — )"""),
        Regex("""(\[MIC] .*?headset mic \()([^)\n]+)(\))"""),
        Regex("""(\[MIC] actual input: )(.+?)( \(type )"""),
        Regex("""(\[WEAR-UPD] (?:sending|sent) \d+ KB to )(.+?)( in \d+s|$)"""),
    )

    fun mask(text: String, names: Collection<String>): String {
        var s = text.lineSequence().joinToString("\n") { line ->
            var l = if (radio.containsMatchIn(line)) quoted.replace(line) { it.value.take(1) + MASK + it.value.take(1) } else line
            for (r in bare) l = r.replace(l) { it.groupValues[1] + MASK + it.groupValues[3] }
            l
        }
        // Whole words only: a rider called Ana must not cut every "Analytics" in the stack.
        for (n in names.map { it.trim() }.filter { it.length >= 3 }.distinct().sortedByDescending { it.length })
            s = Regex("""(?<![\p{L}\p{N}])""" + Regex.escape(n) + """(?![\p{L}\p{N}])""").replace(s, MASK)
        return s
    }

    /** What this phone knows by name: bikes, Bluetooth devices, the rider in a group, contacts and saved places. */
    fun known(ctx: Context): List<String> {
        val out = ArrayList<String?>()
        fun add(what: () -> List<String?>) { try { out += what() } catch (_: Exception) {} }
        add { BikeMemory.devices(ctx).flatMap { b -> listOf(b.name, b.qr?.ssid, b.qr?.name, b.qr?.sn) } }
        add { listOf(AppSettings.btTriggerName(ctx), ObdAdapterStore.name(ctx), GroupRide.savedName(ctx)) }
        add { CrashDetector.contacts(ctx).flatMap { listOf(it.name, it.number) } }
        add { (0 until SavedPlaces.COUNT).flatMap { listOf(SavedPlaces.name(ctx, it), SavedPlaces.query(ctx, it), ArrivalNotice.contact(ctx, it)?.name, ArrivalNotice.contact(ctx, it)?.number) } }
        return out.filterNotNull().filter { it.isNotBlank() }
    }

    /** A place, a street or a file in the log that the rider shares by hand: only how long it is. */
    fun letters(name: String?): String = "${name?.length ?: 0} letters"

    /** A neighbour's phone or TV seen over Wi-Fi Direct: enough to tell one from another. */
    fun other(name: String?): String = if (name.isNullOrBlank()) "" else name.take(3) + "… (${name.length})"
}
