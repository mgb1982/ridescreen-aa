// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class MoveRulesTest {
    @Test fun `with both copies only the Play one stands back, and only from connecting by itself`() {
        assertTrue(MoveRules.standsBack("play", otherInstalled = true, byItself = true))
        assertFalse(MoveRules.standsBack("play", otherInstalled = true, byItself = false))
        assertFalse(MoveRules.standsBack("play", otherInstalled = false, byItself = true))
        assertFalse(MoveRules.standsBack("github", otherInstalled = true, byItself = true))
    }

    @get:Rule val tmp = TemporaryFolder()

    private val outside = MoveRules.OUTSIDE
    private val roots = listOf("shared_prefs", "files", "databases", "app_webview/Default/Local Storage")

    @Test fun `only the Google Play copy gets the data`() {
        fun may(caller: String?, installer: String?, signed: Set<String> = setOf("aa"), certs: Set<String> = emptySet(), test: Boolean = false) =
            MoveRules.mayReceive(caller, installer, signed, certs, test)
        assertTrue(may("app.ridescreen", "com.android.vending"))
        assertFalse(may("app.ridescreen", null))
        assertFalse(may("app.ridescreen", "com.android.chrome"))
        assertFalse(may("com.example.other", "com.android.vending"))
        assertFalse(may(null, "com.android.vending"))
        assertTrue(may("app.ridescreen", "com.android.vending", certs = setOf("aa", "bb")))
        assertFalse(may("app.ridescreen", "com.android.vending", certs = setOf("bb")))
        // A test build can be tried with a copy installed by hand, but never with another app.
        assertTrue(may("app.ridescreen", null, test = true))
        assertFalse(may("com.example.other", "com.android.vending", test = true))
    }

    @Test fun `the paths of one copy become the paths of the other`() {
        val here = "/data/user/0/app.ridescreen"
        assertEquals("$here/files/bike_photos/1.jpg", MoveRules.rebase("/data/user/0/$outside/files/bike_photos/1.jpg", here))
        assertEquals("$here/files/a", MoveRules.rebase("/data/data/$outside/files/a", here))
        assertEquals("$here/files/a", MoveRules.rebase("/data/user/10/$outside/files/a", here))
        // As Android's JSON writes a slash inside a setting.
        val json = """[{"photo":"\/data\/user\/0\/$outside\/files\/bike_photos\/1.jpg"}]"""
        val moved = MoveRules.rebase(json, here)
        assertEquals("""[{"photo":"\/data\/user\/0\/app.ridescreen\/files\/bike_photos\/1.jpg"}]""", moved)
        // Anything else stays: the name alone, a longer name, another folder.
        for (t in listOf(outside, "/data/user/0/$outside.escucha/files/a", "/sdcard/Android/data/$outside/files/a", "data/user/0"))
            assertEquals(t, MoveRules.rebase(t, here))
    }

    @Test fun `the permissions of the other copy are asked for once, except what this one cannot use`() {
        val n = MoveRules.noteOf(JSONObject("""{"appVersion":"3.2","overlay":true,"sms":true,"granted":["android.permission.CAMERA",
            "android.permission.SEND_SMS","android.permission.ACCESS_FINE_LOCATION","android.permission.ACCESS_BACKGROUND_LOCATION","evil; drop"]}"""))
        val declared = setOf("android.permission.CAMERA", "android.permission.ACCESS_FINE_LOCATION", MoveRules.BACKGROUND_LOCATION)
        assertEquals(listOf("android.permission.ACCESS_FINE_LOCATION"), MoveRules.toAsk(n, declared) { it.endsWith("CAMERA") })
        assertEquals(n, MoveRules.noteFrom(n.toJson()))
        assertNull(MoveRules.noteFrom(null)); assertNull(MoveRules.noteFrom("")); assertNull(MoveRules.noteFrom("{cut"))
        assertEquals(emptyList<String>(), MoveRules.noteFrom("{}")!!.granted)
    }

    @Test fun `room is needed for everything and some more`() {
        assertFalse(MoveRules.enoughRoom(1_000_000_000, 900_000_000))
        assertTrue(MoveRules.enoughRoom(1_200_000_000, 900_000_000))
    }

    private fun put(d: File, name: String, text: String) = File(d, name).apply { parentFile!!.mkdirs(); writeText(text) }

    /** The other copy's folder with one of each: settings with a bike's photo, a trip, a database, the editor's page. */
    private fun other(): File = tmp.newFolder("old").also { d ->
        put(d, "shared_prefs/opencfmoto_bike.xml", """<map><string name="devices">[{&quot;raw&quot;:&quot;WIFI&quot;,&quot;photo&quot;:&quot;\/data\/user\/0\/$outside\/files\/bike_photos\/1.jpg&quot;}]</string></map>""")
        put(d, "files/bike_photos/1.jpg", "/data/user/0/$outside/ is only text in a picture")
        put(d, "files/trips/a.json", "{\"a\":1}").setLastModified(1_700_000_000_000L)
        put(d, "databases/pois.db", "db")
        put(d, "app_webview/Default/Local Storage/leveldb/000003.log", "draft")
        put(d, "app_webview/Default/Cookies", "no")
        put(d, "cache/x", "no")
    }

    private fun zip(d: File) = ByteArrayOutputStream().also { FullBackup.write(d, it, JSONObject().put("format", "ridescreen.fullbackup").put("appVersion", "3.2"), roots, endMark = true) }.toByteArray()

    @Test fun `everything arrives and the bike keeps its photo`() {
        val data = tmp.newFolder("app.ridescreen")
        put(data, "shared_prefs/opencfmoto_bike.xml", "<map/>")
        var seen = ""
        val files = FullBackup.stage(zip(other()).inputStream(), data, whole = true, onManifest = { seen = it.getString("appVersion") }, note = { "move_in.json" to "{}" })
        assertEquals(5, files); assertEquals("3.2", seen)
        assertEquals("nothing changes until the restart", "<map/>", File(data, "shared_prefs/opencfmoto_bike.xml").readText())
        FullBackup.applyPending(data)
        val prefs = File(data, "shared_prefs/opencfmoto_bike.xml").readText()
        assertFalse(prefs.contains(outside))
        assertTrue(prefs, prefs.contains(data.path.replace("/", "\\/") + "\\/files\\/bike_photos\\/1.jpg"))
        assertTrue("pictures are not touched", File(data, "files/bike_photos/1.jpg").readText().contains(outside))
        assertEquals("{\"a\":1}", File(data, "files/trips/a.json").readText())
        assertEquals(1_700_000_000_000L, File(data, "files/trips/a.json").lastModified())
        assertEquals("draft", File(data, "app_webview/Default/Local Storage/leveldb/000003.log").readText())
        assertFalse(File(data, "app_webview/Default/Cookies").exists()); assertFalse(File(data, "cache").exists())
        assertEquals("{}", File(data, "files/move_in.json").readText())
        assertFalse(File(data, "restore_new").exists())
    }

    @Test fun `cut short or refused, nothing changes`() {
        val whole = zip(other())
        val data = tmp.newFolder("app.ridescreen")
        fun fails(b: ByteArray, onManifest: (JSONObject) -> Unit = {}) {
            assertTrue(runCatching { FullBackup.stage(b.inputStream(), data, whole = true, onManifest = onManifest) }.isFailure)
            FullBackup.applyPending(data)
            assertEquals(emptyList<File>(), data.listFiles()!!.toList())
        }
        // Up to the last entry: what comes after it is only the zip's own index, and by then everything has arrived.
        val end = String(whole, Charsets.ISO_8859_1).indexOf("end.json")
        for (part in listOf(0.2, 0.5, 0.8, 1.0)) fails(whole.copyOf((end * part).toInt()))
        fails(whole) { throw IOException("no room") }
        // The other copy died between two files: a readable zip without its last entry.
        val d = other2(); val out = ByteArrayOutputStream()
        FullBackup.write(d, out, JSONObject(), roots, endMark = false)
        fails(out.toByteArray())
    }

    private fun other2(): File = tmp.newFolder("old2").also { put(it, "files/trips/a.json", "{}") }
}
