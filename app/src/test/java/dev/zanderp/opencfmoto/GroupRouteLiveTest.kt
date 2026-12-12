package dev.zanderp.opencfmoto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * End to end against the TEST Worker, with this app's own code building and reading the route. Runs only when
 * RS_GROUP_TEST_URL is set (the developer's PC); never in CI, and never against a host that is not a test one.
 */
class GroupRouteLiveTest {
    private val base: String? = System.getenv("RS_GROUP_TEST_URL")?.trimEnd('/')

    private fun post(path: String, body: String, token: String? = null): Pair<Int, JSONObject> {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.setRequestProperty("content-type", "application/json")
        c.setRequestProperty("x-rs-proto", "1")
        c.setRequestProperty("user-agent", "rs-android-route-test/1")
        if (token != null) c.setRequestProperty("authorization", "Bearer $token")
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val status = c.responseCode
        val text = (if (status in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "{}"
        return status to (runCatching { JSONObject(text) }.getOrNull() ?: JSONObject())
    }

    private fun roundTrip(file: File) {
        val track = GpxParser.parse(file)
        val nav = GpxNav(track)
        val route = GroupRouteLogic.build(track, nav)!!
        val sent = GroupRouteLogic.toJson(route).toString()

        val (s1, created) = post("/v2/grp", """{"display":"Sim Android"}""")
        assertEquals("create: $created", 200, s1)
        val code = created.getString("code").replace("-", "")
        val creator = created.getString("token")
        try {
            val (s2, joined) = post("/v2/grp/$code/join", """{"display":"Sim Dos"}""")
            assertEquals("join: $joined", 200, s2)
            val member = joined.getString("token")

            val (s3, before) = post("/v2/grp/$code/pos", "{}", member)
            assertEquals(200, s3)
            assertTrue("the server says it can share routes", before.optJSONArray("caps").toString().contains("rt"))
            assertTrue(before.has("rt") && before.isNull("rt"))

            // Only the creator may set it.
            assertEquals(403, post("/v2/grp/$code/route", sent, member).first)

            val (s4, set) = post("/v2/grp/$code/route", sent, creator)
            assertEquals("route: $set (${file.name}, ${sent.toByteArray().size} bytes)", 200, s4)
            val rt = set.getString("rt")
            assertEquals(route.line.size, set.getInt("points"))
            assertEquals(route.stops.size, set.getInt("stops"))

            // The other rider learns of it from /pos and fetches it: the very route that was built here.
            assertEquals(rt, post("/v2/grp/$code/pos", "{}", member).second.getString("rt"))
            val (s5, got) = post("/v2/grp/$code/route-get", "{}", member)
            assertEquals(200, s5)
            assertEquals(rt, got.getString("rt"))
            val back = GroupRouteLogic.parse(got.toString())
            assertNotNull("what the server gives back is a route this app accepts", back)
            assertEquals(route, back)
            assertEquals(sent, GroupRouteLogic.toJson(back!!).toString())

            // The same route again changes nothing.
            val (s6, again) = post("/v2/grp/$code/route", sent, creator)
            assertEquals(200, s6)
            assertEquals(rt, again.getString("rt"))
            println("${file.name}: rt=$rt points=${route.line.size} stops=${route.stops.size} bytes=${sent.toByteArray().size}")
        } finally {
            post("/v2/grp/$code/end", "{}", creator)
        }
    }

    @Test fun theCommonFilesGoThroughTheTestServerAndComeBackTheSame() {
        assumeTrue(base != null)
        assertTrue("a test host only", base!!.contains("-test."))
        val dir = File("D:/Claude/gpx-prueba-comun")
        for (name in listOf("comun-01.gpx", "comun-02.gpx", "comun-03.gpx")) {
            val f = File(dir, name)
            assumeTrue(f.exists())
            roundTrip(f)
        }
    }
}
