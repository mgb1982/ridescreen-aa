// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * What the main thread was doing when Android declared the app "not responding". Android keeps a dump of every
 * thread; only the main one is read here, and only its code lines (class, method, file and line number): nothing of
 * the rider is in them. Without it a report says which screen it was, never why (two reports of 23 Dec 2026).
 */
internal object AnrTrace {
    private const val MAX_FRAMES = 14
    /** The dump is long (all threads); the main thread comes among the first. */
    private const val MAX_LINES = 20_000
    private const val APP = "dev.zanderp.opencfmoto."

    /** [where]: the first line of our own code (or the top one); [stack]: the lines to send, top first. */
    data class Main(val where: String, val stack: List<String>)

    fun mainThread(lines: Sequence<String>): Main? {
        var inside = false
        val frames = ArrayList<String>()
        for (raw in lines.take(MAX_LINES)) {
            val line = raw.trim()
            if (!inside) {
                inside = line.startsWith("\"main\"")
                continue
            }
            if (line.isEmpty() || line.startsWith("\"")) break   // the next thread
            when {
                line.startsWith("at ") -> frames += line
                // Who holds the lock it waits for: the thread number is enough, the address says nothing.
                line.startsWith("- waiting to lock") || line.startsWith("- waiting on") ->
                    frames += line.replace(Regex("<[^>]*>"), "<>")
            }
        }
        if (frames.isEmpty()) return null
        val calls = frames.filter { it.startsWith("at ") }
        val own = calls.firstOrNull { it.startsWith("at $APP") }
        val where = (own ?: calls.firstOrNull() ?: frames.first()).removePrefix("at ").removePrefix(APP)
        // The top of the stack, and then our own lines further down: the path that led there.
        val top = frames.take(MAX_FRAMES / 2)
        val rest = frames.drop(top.size).filter { it.startsWith("at $APP") }.take(MAX_FRAMES - top.size)
        return Main(where.take(90), top + rest)
    }

    /** Android's sentence without the window's address, which changes every time and split one fault into several. */
    fun plain(description: String): String =
        description.replace(Regex("""\b(?=[0-9a-f]*\d)[0-9a-f]{6,16}\b"""), "#").replace(Regex(" {2,}"), " ").trim()

    /** The text to report. The place goes in the first line: the server groups the faults by it. */
    fun report(head: String, description: String, main: Main?): String = buildString {
        append(head)
        if (main != null) append(" · at ").append(main.where)
        append('\n').append(plain(description))
        main?.stack?.forEach { append('\n').append(it) }
    }
}
