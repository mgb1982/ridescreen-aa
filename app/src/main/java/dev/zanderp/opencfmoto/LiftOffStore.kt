// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * The welcome's films of the last places the bike set off from, so that at home it falls at once and without internet.
 * In the app's own cache, on this phone only: Android empties it when it needs room, and it never goes in a backup.
 */
internal class LiftOffStore(private val dir: File, private val at: LiftOffPlan.Spot, private val now: Long = System.currentTimeMillis()) {
    constructor(ctx: Context, at: LiftOffPlan.Spot) : this(File(ctx.applicationContext.cacheDir, "liftoff"), at)

    private fun files() = dir.listFiles { f -> f.name.endsWith(".film") }.orEmpty().sortedByDescending { it.lastModified() }

    /** The pictures for [film], or null. */
    fun load(film: LiftOffFilm): Array<ByteArray>? = load(film.w, film.h, film.fps, film.cams.size)

    fun load(w: Int, h: Int, fps: Int, n: Int): Array<ByteArray>? {
        for (f in files()) DataInputStream(f.inputStream().buffered(1 shl 16)).use { d ->
            if (d.readInt() != FORMAT || d.readInt() != w || d.readInt() != h || d.readInt() != fps || d.readInt() != n) return@use
            val there = LiftOffPlan.Spot(d.readDouble(), d.readDouble())
            if (LiftOffPlan.metres(there, at) > NEAR_M || now - d.readLong() > OLD_MS) return@use
            val out = Array(n) { ByteArray(d.readInt().also { size -> require(size in 1..2_000_000) }).also(d::readFully) }
            f.setLastModified(now)
            return out
        }
        return null
    }

    fun save(film: LiftOffFilm, shots: Array<ByteArray?>) = save(film.w, film.h, film.fps, shots)

    fun save(w: Int, h: Int, fps: Int, shots: Array<ByteArray?>) {
        if (shots.any { it == null }) return
        dir.mkdirs()
        val part = File(dir, "part")
        DataOutputStream(part.outputStream().buffered(1 shl 16)).use { d ->
            for (v in intArrayOf(FORMAT, w, h, fps, shots.size)) d.writeInt(v)
            d.writeDouble(at.lat); d.writeDouble(at.lon); d.writeLong(now)
            for (s in shots) { d.writeInt(s!!.size); d.write(s) }
        }
        part.renameTo(File(dir, "$now.film"))
        for (f in files().drop(PLACES)) f.delete()
    }

    private companion object {
        /** Goes up when the film's look or its camera changes. */
        const val FORMAT = 0x4C4F0002
        const val PLACES = 4
        const val NEAR_M = 80.0
        /** Streets change, slowly. */
        const val OLD_MS = 90L * 86_400_000
    }
}
