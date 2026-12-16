// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Reads an Overpass road answer piece by piece into plain arrays. Held whole (text, then JSON
 * objects) a 50 km area did not fit in the 256 MB an app gets. Pure: no Android classes.
 */
internal object RoadNetworkReader {
    class Network(
        val lat: DoubleArray,
        val lon: DoubleArray,
        val edgeFrom: IntArray,
        val edgeTo: IntArray,
        val edgeDist: FloatArray,
        val edgeClass: ByteArray,
    ) {
        val nodeCount: Int get() = lat.size
    }

    private const val BOTH = 0
    private const val FORWARD = 1
    private const val BACKWARD = 2

    /** Throws [IOException] if the answer is over [maxBytes], cut short, or has no elements. */
    fun read(input: InputStream, maxBytes: Int, classOf: (String) -> Int): Network {
        val ids = Longs(); val lats = Doubles(); val lons = Doubles()
        val refs = Longs()                                   // node ids of every way, one after another
        val wayEnd = Ints(); val wayClass = Ints(); val wayDir = Ints()
        var elements = false
        try {
            JsonReader(Capped(input, maxBytes).reader(Charsets.UTF_8)).let { r ->
                r.beginObject()
                while (r.hasNext()) {
                    if (r.nextName() != "elements") { r.skipValue(); continue }
                    elements = true
                    r.beginArray()
                    while (r.hasNext()) element(r, ids, lats, lons, refs, wayEnd, wayClass, wayDir, classOf)
                    r.endArray()
                }
                r.endObject()
            }
        } catch (e: IllegalStateException) {                 // gson: a value of another type than expected
            throw IOException("Unexpected Overpass response", e)
        } catch (e: NumberFormatException) {
            throw IOException("Unexpected Overpass response", e)
        }
        if (!elements) throw IOException("Empty Overpass response")

        // A node's index is its place among the sorted ids: no id → index map of objects.
        val sorted = ids.toArray().also { it.sort() }
        var n = 0
        for (k in sorted.indices) if (k == 0 || sorted[k] != sorted[k - 1]) sorted[n++] = sorted[k]
        val lat = DoubleArray(n); val lon = DoubleArray(n)
        for (k in 0 until ids.size) {
            val at = sorted.binarySearch(ids[k], 0, n)
            lat[at] = lats[k]; lon[at] = lons[k]
        }

        val from = Ints(); val to = Ints(); val dist = Floats(); val cls = Ints()
        var first = 0
        for (w in 0 until wayEnd.size) {
            val end = wayEnd[w]
            var a = if (first < end) sorted.binarySearch(refs[first], 0, n) else -1
            for (k in first + 1 until end) {
                val b = sorted.binarySearch(refs[k], 0, n)
                if (a >= 0 && b >= 0 && a != b) {
                    val d = OfflineRoadGraph.haversineM(lat[a], lon[a], lat[b], lon[b]).toFloat()
                    if (wayDir[w] != BACKWARD) { from.add(a); to.add(b); dist.add(d); cls.add(wayClass[w]) }
                    if (wayDir[w] != FORWARD) { from.add(b); to.add(a); dist.add(d); cls.add(wayClass[w]) }
                }
                a = b
            }
            first = end
        }
        return Network(
            lat, lon, from.toArray(), to.toArray(), dist.toArray(),
            ByteArray(cls.size) { cls[it].toByte() },
        )
    }

    private fun element(
        r: JsonReader, ids: Longs, lats: Doubles, lons: Doubles,
        refs: Longs, wayEnd: Ints, wayClass: Ints, wayDir: Ints, classOf: (String) -> Int,
    ) {
        var type = ""; var id = 0L; var lat = Double.NaN; var lon = Double.NaN
        var highway = ""; var oneway = ""
        val refStart = refs.size
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "type" -> type = r.nextString()
            "id" -> id = r.nextLong()
            "lat" -> lat = r.nextDouble()
            "lon" -> lon = r.nextDouble()
            "nodes" -> {
                r.beginArray()
                while (r.hasNext()) refs.add(r.nextLong())
                r.endArray()
            }
            "tags" -> {
                r.beginObject()
                while (r.hasNext()) {
                    val tag = r.nextName()
                    when {
                        r.peek() != JsonToken.STRING -> r.skipValue()
                        tag == "highway" -> highway = r.nextString()
                        tag == "oneway" -> oneway = r.nextString().lowercase()
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
            else -> r.skipValue()
        }
        r.endObject()
        when {
            type == "node" && !lat.isNaN() && !lon.isNaN() -> { ids.add(id); lats.add(lat); lons.add(lon) }
            type == "way" && highway.isNotEmpty() -> {
                wayEnd.add(refs.size)
                wayClass.add(classOf(highway))
                wayDir.add(
                    when (oneway) {
                        "yes", "true", "1" -> FORWARD
                        "-1", "reverse" -> BACKWARD
                        else -> BOTH
                    },
                )
            }
            else -> refs.size = refStart                     // not a road: forget its nodes
        }
    }

    /** Fails instead of reading on past [left] bytes. */
    private class Capped(input: InputStream, private var left: Int) : FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count(it) }

        private fun count(n: Int) {
            left -= n
            if (left < 0) throw IOException("Response too large")
        }
    }

    // Growable arrays of plain numbers: lists of boxed ones take four to six times the memory.
    private class Longs {
        private var a = LongArray(1024); var size = 0
        fun add(v: Long) { if (size == a.size) a = a.copyOf(size + size / 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
        fun toArray() = a.copyOf(size)
    }

    private class Doubles {
        private var a = DoubleArray(1024); var size = 0
        fun add(v: Double) { if (size == a.size) a = a.copyOf(size + size / 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
    }

    private class Ints {
        private var a = IntArray(1024); var size = 0
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size + size / 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
        fun toArray() = a.copyOf(size)
    }

    private class Floats {
        private var a = FloatArray(1024); var size = 0
        fun add(v: Float) { if (size == a.size) a = a.copyOf(size + size / 2); a[size++] = v }
        fun toArray() = a.copyOf(size)
    }
}
