// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.io.File

/**
 * The last GPX tracks parsed, by file + modification time + size. The screen of the dash builds itself in the
 * thread of the map (the main one) and used to parse the whole file there; the route screen has already parsed it
 * in the background by then, so the dash takes it from here and parses only when it is not (or no longer) the same file.
 */
internal object GpxTrackCache {
    private const val KEEP = 3
    private val tracks = LinkedHashMap<String, GpxTrack>()

    internal fun key(path: String, lastModified: Long, length: Long): String = "$path|$lastModified|$length"

    private fun keyOf(f: File): String = key(f.absolutePath, f.lastModified(), f.length())

    /** Remember [track] as the parse of [file] as it is now. */
    fun put(file: File, track: GpxTrack) {
        val k = keyOf(file)
        synchronized(tracks) {
            tracks.remove(k)
            tracks[k] = track
            while (tracks.size > KEEP) tracks.remove(tracks.keys.first())
        }
    }

    /** The parsed [file]: from here when it is the same file, otherwise parsed (and kept). Throws like [GpxParser.parse]. */
    fun get(file: File): GpxTrack {
        val k = keyOf(file)
        synchronized(tracks) { tracks[k]?.let { return it } }
        return GpxParser.parse(file).also { put(file, it) }
    }
}
