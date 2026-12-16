package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.InputStream

class RoadNetworkReaderTest {
    private fun read(json: String, max: Int = 1_000_000) =
        RoadNetworkReader.read(json.byteInputStream(), max) { if (it == "primary") 2 else 6 }

    private fun edges(n: RoadNetworkReader.Network) =
        n.edgeFrom.indices.map { Triple(n.edgeFrom[it], n.edgeTo[it], n.edgeClass[it].toInt()) }.toSet()

    private val nodes = """{"type":"node","id":30,"lat":41.2,"lon":2.0},
        {"type":"node","id":10,"lat":41.0,"lon":2.0},
        {"type":"node","id":20,"lat":41.1,"lon":2.0}"""

    @Test fun waysBeforeNodesBothDirections() {
        val n = read("""{"version":0.6,"osm3s":{"a":[1]},"elements":[
            {"type":"way","id":1,"nodes":[10,20,30],"tags":{"highway":"primary","lanes":"2"}},$nodes]}""")
        assertEquals(3, n.nodeCount)
        assertEquals(41.0, n.lat[0], 0.0); assertEquals(41.2, n.lat[2], 0.0)
        assertEquals(setOf(Triple(0, 1, 2), Triple(1, 0, 2), Triple(1, 2, 2), Triple(2, 1, 2)), edges(n))
        assertEquals(11_119f, n.edgeDist[0], 5f)
    }

    @Test fun onewayForwardAndReverse() {
        fun way(v: String) = read("""{"elements":[$nodes,
            {"type":"way","id":1,"nodes":[10,20],"tags":{"oneway":"$v","highway":"residential"}}]}""")
        assertEquals(setOf(Triple(0, 1, 6)), edges(way("yes")))
        assertEquals(setOf(Triple(1, 0, 6)), edges(way("-1")))
        assertEquals(2, edges(way("no")).size)
    }

    @Test fun missingNodesRepeatedNodesAndOtherWaysAreLeftOut() {
        val n = read("""{"elements":[
            {"type":"way","id":1,"nodes":[10,30],"tags":{"building":"yes"}},
            {"type":"way","id":2,"nodes":[10,99,20,20,30],"tags":{"highway":"primary"}},
            {"type":"node","id":10,"lat":41.0,"lon":2.0},$nodes]}""")
        assertEquals(3, n.nodeCount)
        assertEquals(setOf(Triple(1, 2, 2), Triple(2, 1, 2)), edges(n))
    }

    @Test fun badAnswersAreAnIoError() {
        assertThrows(IOException::class.java) { read("""{"remark":"timeout"}""") }
        assertThrows(IOException::class.java) { read("""{"elements":[{"type":"node","id":1""") }
        assertThrows(IOException::class.java) { read("""{"elements":{"a":1}}""") }
        assertThrows(IOException::class.java) { read("""{"elements":[$nodes]}""", max = 40) }
    }

    /** About 60 MB of answer, made up on the fly and never held whole. */
    @Test fun aBigAreaFitsInMemory() {
        val count = 600_000
        val parts = sequence {
            yield("{\"elements\":[")
            for (w in 0 until count / 10) {
                val refs = (w * 10..w * 10 + 10).joinToString(",") { "${it + 5_000_000_000L}" }
                yield("{\"type\":\"way\",\"id\":$w,\"nodes\":[$refs],\"tags\":{\"highway\":\"primary\"}},")
            }
            for (i in 0..count) {
                yield("{\"type\":\"node\",\"id\":${i + 5_000_000_000L},\"lat\":${41 + i * 1e-6},\"lon\":2.0}")
                if (i < count) yield(",")
            }
            yield("]}")
        }.iterator()
        val input = object : InputStream() {
            private var cur = ByteArray(0); private var at = 0
            private fun fill(): Boolean {
                while (at == cur.size) { if (!parts.hasNext()) return false; cur = parts.next().toByteArray(); at = 0 }
                return true
            }
            override fun read(): Int = if (fill()) cur[at++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!fill()) return -1
                val n = minOf(len, cur.size - at)
                cur.copyInto(b, off, at, at + n); at += n
                return n
            }
        }
        val n = RoadNetworkReader.read(input, Int.MAX_VALUE) { 2 }
        assertEquals(count + 1, n.nodeCount)
        assertEquals(2 * count, n.edgeFrom.size)
    }
}
