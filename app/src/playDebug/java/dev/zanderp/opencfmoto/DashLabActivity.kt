// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.app.Presentation
import android.graphics.Bitmap
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.widget.TextView
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

/**
 * The bike's dash without a bike, in the test copy only. It starts the same [VideoPipeline] the bike would get
 * (800×416, encoder included), takes its frames like a dash does, feeds made-up GPS fixes along a square and saves
 * pictures of what is on the dash. Run from a PC:
 * `am start -n app.ridescreen/dev.zanderp.opencfmoto.DashLabActivity --es run "map,dash,group"`.
 */
class DashLabActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var view: TextView
    private val out by lazy { File(filesDir, "lab").apply { deleteRecursively(); mkdirs() } }
    private var vp: VideoPipeline? = null
    @Volatile private var pulling = false
    private var dashW = 800
    private var dashH = 416
    private var lat = 41.3851
    private var lon = 2.1734
    private var course = 90f
    private var speed = 12f
    private val shotThread = HandlerThread("lab-shots").apply { start() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TextView(this).apply { textSize = 15f; setPadding(40, 160, 40, 40) }
        setContentView(view)
        val plan = intent.getStringExtra("run") ?: "map"
        Thread({ try { for (s in plan.split(",")) run(s.trim()) } catch (e: Throwable) { say("FALLO $e"); LogBus.log("[LAB] ${android.util.Log.getStackTraceString(e)}") } finally { down(); say("FIN") } }, "lab").start()
    }

    private fun say(s: String) { LogBus.log("[LAB] $s"); main.post { view.append("$s\n") } }
    private fun ui(block: () -> Unit) {
        val done = java.util.concurrent.CountDownLatch(1)
        main.post { try { block() } finally { done.countDown() } }
        done.await()
    }

    private fun up() {
        if (vp != null) return
        ui {
            val r = GroupRide.sharedRoute
            if (onRoute != null && r != null) GpxSession.prepareShared(r, GroupRide.sharedRev, r.name ?: "lab") else GpxSession.prepareFreeRide()
            vp = VideoPipeline(applicationContext, dashW, dashH, LogBus::log).also { it.start() }
        }
        pulling = true
        Thread({ var n = 0; val t0 = SystemClock.elapsedRealtime(); vp?.onBikeDataStart(); while (pulling) { if (vp?.pollFrame(700) != null) n++ }; say("fotogramas servidos: $n en ${(SystemClock.elapsedRealtime() - t0) / 1000} s") }, "lab-dash").start()
        Thread.sleep(2500)
    }

    private fun down() {
        pulling = false
        val p = vp ?: return
        vp = null
        ui { p.stop(); DashboardMode.reset() }
        Thread.sleep(1200)
    }

    /** Rides [seconds] at [speed] on [course], a fix every 800 ms, as the phone's GPS gives them. */
    /** follow: along the group's route at 10 m/s since a moment (epoch seconds) and a point (metres): in step with the PC's riders. */
    private var onRoute: Pair<Double, Double>? = null
    private fun followRoute() {
        val (t0, base) = onRoute ?: return
        val r = GroupRide.sharedRoute ?: return
        val d = base + 10.0 * (System.currentTimeMillis() / 1000.0 - t0)
        val i = r.m.indexOfFirst { it > d }.takeIf { it > 0 } ?: return
        val a = r.line[i - 1]; val b = r.line[i]
        val k = (d - r.m[i - 1]) / (r.m[i] - r.m[i - 1])
        lat = (a.first + (b.first - a.first) * k) / 1e5; lon = (a.second + (b.second - a.second) * k) / 1e5
        course = ((Math.toDegrees(Math.atan2((b.second - a.second) * cos(Math.toRadians(lat)), (b.first - a.first).toDouble())) + 360) % 360).toFloat()
        speed = 10f
    }

    private fun ride(seconds: Double, newCourse: Float = course, newSpeed: Float = speed) {
        course = newCourse; speed = newSpeed
        val end = SystemClock.elapsedRealtime() + (seconds * 1000).toLong()
        while (SystemClock.elapsedRealtime() < end) {
            val m = speed * 0.8
            lat += m * cos(Math.toRadians(course.toDouble())) / 111_320.0
            lon += m * sin(Math.toRadians(course.toDouble())) / (111_320.0 * cos(Math.toRadians(lat)))
            followRoute()
            val l = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = lat; longitude = lon; accuracy = 4f; this.speed = this@DashLabActivity.speed
                if (this@DashLabActivity.speed > 0.5f) bearing = course
                time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            }
            main.post { muteRealGps(); feed(l) }
            Thread.sleep(800)
        }
    }

    private val hub = LocationHub::class.java
    private fun regs(): Map<*, *> = hub.getDeclaredField("regs").apply { isAccessible = true }.get(LocationHub) as Map<*, *>
    private fun muteRealGps() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        for (r in regs().values) {
            val l = r!!.javaClass.getDeclaredField("listener").apply { isAccessible = true }.get(r) as LocationListener
            try { lm.removeUpdates(l) } catch (_: Exception) {}
        }
    }
    private fun feed(l: Location) {
        hub.getDeclaredMethod("dispatchFix", String::class.java, Location::class.java).apply { isAccessible = true }.invoke(LocationHub, l.provider, l)
    }

    private fun shot(name: String) {
        val p = VideoPipeline::class.java.getDeclaredField("presentation").apply { isAccessible = true }.get(vp) as? Presentation
        val w = p?.window
        if (w == null) { say("$name: nada en el cuadro"); return }
        val bmp = Bitmap.createBitmap(dashW, dashH, Bitmap.Config.ARGB_8888)
        val done = java.util.concurrent.CountDownLatch(1)
        var res = -1
        PixelCopy.request(w, bmp, { res = it; done.countDown() }, Handler(shotThread.looper))
        done.await(3, java.util.concurrent.TimeUnit.SECONDS)
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        say("$name (${if (res == 0) "ok" else "copia $res"})")
    }

    private fun dash(on: Boolean) = ui { say("dashboard ${if (on) "on" else "off"}: ${DashboardMode.set(applicationContext, on)}") }

    private fun area(km: Double) {
        val name = "lab"; val dLat = km / 111.32; val dLon = dLat / cos(Math.toRadians(lat))
        val box = org.maplibre.android.geometry.LatLngBounds.from(lat + dLat, lon + dLon, lat - dLat, lon - dLon)
        val ends = java.util.concurrent.atomic.AtomicInteger()
        val done = java.util.concurrent.CountDownLatch(1)
        ui {
            MapOfflineManager.downloadArea(
                this, name, box, GpxOsmdroid.AREA_ZOOM_MIN.toDouble(), 13.0,
                listOf(MapLibreDashController.STYLE_DAY to false, MapLibreDashController.STYLE_NIGHT to true), { _, _ -> },
            ) { ok, msg -> say("zona: fin ${ends.incrementAndGet()} ok=$ok $msg"); done.countDown() }
        }
        done.await(180, java.util.concurrent.TimeUnit.SECONDS); Thread.sleep(2000)
        val rt = Runtime.getRuntime(); var peak = 0L; var on = true
        val meter = Thread { while (on) { peak = maxOf(peak, rt.totalMemory() - rt.freeMemory()); Thread.sleep(50) } }.apply { start() }
        val t0 = SystemClock.elapsedRealtime()
        val err = runCatching { OfflineRoadGraph.buildForArea(this, name, lat - dLat, lon - dLon, lat + dLat, lon + dLon) {} }.exceptionOrNull()
        on = false; meter.join()
        say("carreteras: ${err ?: "bien"} en ${(SystemClock.elapsedRealtime() - t0) / 1000} s, pico java ${peak / 1048576} MB, finales de zona ${ends.get()}")
        val r = OfflineRoadGraph.forRoute(this, lat, lon, 41.3751, 2.1491)?.route(lat, lon, 41.3751, 2.1491)
        say("ruta sin red: ${r?.let { "${it.points.size} puntos, ${it.distanceM.toInt()} m" } ?: "ninguna"}")
        OfflineRoadGraph.deleteForArea(this, name)
        ui { MapOfflineManager.deleteArea(this, name) { say("zona borrada: $it") } }
        Thread.sleep(3000)
    }

    /** What the dash shows now, small (to compare pictures). */
    private fun small(): Pair<Bitmap, IntArray>? {
        val w = (VideoPipeline::class.java.getDeclaredField("presentation").apply { isAccessible = true }.get(vp) as? Presentation)?.window ?: return null
        val bmp = Bitmap.createBitmap(dashW, dashH, Bitmap.Config.ARGB_8888)
        val done = java.util.concurrent.CountDownLatch(1); var res = -1
        PixelCopy.request(w, bmp, { res = it; done.countDown() }, Handler(shotThread.looper))
        if (!done.await(2, java.util.concurrent.TimeUnit.SECONDS) || res != 0) return null
        val t = Bitmap.createScaledBitmap(bmp, 80, 40, true); val px = IntArray(80 * 40); t.getPixels(px, 0, 80, 0, 0, 80, 40)
        return bmp to px
    }
    private fun apart(a: IntArray, b: IntArray): Double {
        var n = 0L
        for (i in a.indices) for (k in intArrayOf(0, 8, 16)) n += kotlin.math.abs((a[i] shr k and 255) - (b[i] shr k and 255))
        return n / (a.size * 3.0)
    }

    /** swap:a/b/12 changes 12 times between two designs with the bike still, and counts the pictures that are like neither of them. */
    private fun swap(a: String, b: String, times: Int) {
        up(); dash(true)
        fun set(p: String) = ui { DashboardMode.setPack(applicationContext, p) }
        fun settled(p: String): IntArray { set(p); ride(6.0, course, 0f); shot("ref-$p"); return small()!!.second }
        settled(b); val ra = settled(a); val rb = settled(b)
        val limit = apart(ra, rb) / 4
        var seen = 0; var bad = 0; var longest = 0L; var kept = 0; var slowest = 0L
        for (i in 1..times) {
            val to = if (i % 2 == 1) a else b; val want = if (i % 2 == 1) ra else rb; val from = if (i % 2 == 1) rb else ra
            set(to); val t0 = SystemClock.elapsedRealtime(); var badFrom = 0L; var there = 0L
            while (SystemClock.elapsedRealtime() - t0 < 2_500) {
                val (pic, px) = small() ?: continue
                val now = SystemClock.elapsedRealtime(); seen++
                if (apart(px, want) < limit) { if (there == 0L) there = now - t0; badFrom = 0L }
                else if (apart(px, from) >= limit) {
                    bad++; if (badFrom == 0L) badFrom = now
                    longest = maxOf(longest, now - badFrom)
                    if (kept < 4) File(out, "mezcla-${++kept}.png").outputStream().use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                Thread.sleep(15)
            }
            slowest = maxOf(slowest, if (there == 0L) 9_999L else there)
        }
        say("swap $a/$b: $seen fotos, $bad mezcladas (la racha más larga $longest ms), distancia entre diseños ${(limit * 4).toInt()}, el cambio más lento $slowest ms")
    }

    private fun run(s: String) {
        say("== $s")
        when {
            s == "map" -> {
                up()
                for ((n, c) in listOf("este" to 90f, "sur" to 180f, "oeste" to 270f, "norte" to 0f)) { ride(7.0, c, 12f); shot("map-$n") }
                ride(6.0, 0f, 0f); shot("map-parado")
                // Four pictures 250 ms apart: between two fixes the map has to move.
                val t = Thread { ride(4.0, 90f, 14f) }.apply { start() }
                Thread.sleep(2500); for (i in 1..4) { shot("map-fluido$i"); Thread.sleep(200) }; t.join()
            }
            s == "dash" -> { up(); dash(true); ride(5.0, 90f, 12f); shot("dash-${DashboardMode.packId(this) ?: "propio"}"); dash(false); ride(2.0); shot("dash-vuelta") }
            s.startsWith("pack:") -> { ui { DashboardMode.setPack(applicationContext, s.removePrefix("pack:")) } }
            s.startsWith("join:") -> {
                var issue: GroupIssue? = null
                val done = java.util.concurrent.CountDownLatch(1)
                main.post { GroupRide.join(applicationContext, s.removePrefix("join:").substringBefore(":"), s.removePrefix("join:").substringAfter(":", "Manel"), consent = true) { issue = it; done.countDown() } }
                done.await(20, java.util.concurrent.TimeUnit.SECONDS); say("grupo: ${issue ?: "dentro"}")
            }
            s == "group" -> { up(); ride(25.0, 90f, 11f); shot("grupo-mapa"); ride(12.0); shot("grupo-mapa2") }
            // navto:41.3751/2.1491/40 asks for the route there and rides along its own line for 40 s, with a picture every 5.
            s.startsWith("navto:") -> {
                down()
                val (toLat, toLon, secs) = s.removePrefix("navto:").split("/"); val fast = s.split("/").getOrNull(3)?.toFloat() ?: 9f
                val road = OsrmRouter.route(lat, lon, toLat.toDouble(), toLon.toDouble()).points
                main.post { GpxSession.prepareNavTo(MapPlace(name = "Lab", lat = toLat.toDouble(), lon = toLon.toDouble())) }; Thread.sleep(300)
                ui { vp = VideoPipeline(applicationContext, dashW, dashH, LogBus::log).also { it.start() } }
                pulling = true
                val p = vp
                Thread({ p?.onBikeDataStart(); while (pulling) p?.pollFrame(700) }, "lab-dash").start()
                var i = 0; var shots = 0
                val end = SystemClock.elapsedRealtime() + secs.toLong() * 1000
                ride(6.0, GpxNav.bearingDeg(lat, lon, road[1].lat, road[1].lon), 0f)
                while (SystemClock.elapsedRealtime() < end && i < road.lastIndex) {
                    val to = road[i + 1]
                    val m = GpxNav.haversineM(lat, lon, to.lat, to.lon)
                    if (m > 1) ride(m / fast, GpxNav.bearingDeg(lat, lon, to.lat, to.lon), fast)
                    i++; lat = to.lat; lon = to.lon
                    if (SystemClock.elapsedRealtime() > end - secs.toLong() * 1000 + 8_000 + shots * 5_000) shot("navto-${++shots}")
                }
            }
            // stray:90/12 leaves the route at that course for so many seconds, with a picture every 3: how soon the new one comes.
            s == "panel" -> dash(true)
            s.startsWith("stray:") -> s.removePrefix("stray:").split("/").let { (deg, secs) ->
                for (k in 1..secs.toInt() / 3) { ride(3.0, deg.toFloat(), 12f); shot("stray-$k") }
            }
            s.startsWith("nav") -> {
                down()
                main.post { GpxSession.prepareNavTo(MapPlace(name = "Plaça d'Espanya", lat = 41.3751, lon = 2.1491)) }; Thread.sleep(300)
                ui { vp = VideoPipeline(applicationContext, dashW, dashH, LogBus::log).also { it.start() } }
                pulling = true
                val p = vp
                Thread({ p?.onBikeDataStart(); while (pulling) p?.pollFrame(700) }, "lab-dash").start()
                ride(18.0, 225f, 9f); shot("$s-1"); ride(6.0); shot("$s-2")
            }
            s.startsWith("swap:") -> s.removePrefix("swap:").split("/").let { swap(it[0], it[1], it[2].toInt()) }
            // The banner's icons for roundabouts (both ways round) and U-turns, all in one picture.
            s == "icons" -> {
                val exits = listOf(-135, -90, -45, 0, 45, 90, 135, 180, null); val n = 128
                val sheet = Bitmap.createBitmap(n * (exits.size + 1), n * 2, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(sheet); c.drawColor(0xFF1C2420.toInt())
                for (row in 0..1) {
                    exits.forEachIndexed { i, e -> RoundaboutIcon(e, row == 1).apply { setBounds(i * n, row * n, (i + 1) * n, (row + 1) * n); draw(c) } }
                    ManeuverIcon(GpxNav.TurnDir.UTURN, row == 1).apply { setBounds(exits.size * n, row * n, sheet.width, (row + 1) * n); draw(c) }
                }
                // ...and under them the turns, a row of lanes and the speed cameras.
                val all = GpxNav.TurnDir.entries.filter { it != GpxNav.TurnDir.ROUNDABOUT && it != GpxNav.TurnDir.ARRIVE }
                val more = Bitmap.createBitmap(n * 8, n * 5, Bitmap.Config.ARGB_8888); val m = android.graphics.Canvas(more); m.drawColor(0xFF1C2420.toInt())
                all.forEachIndexed { i, d -> ManeuverIcon(d).apply { setBounds(i % 8 * n + 12, i / 8 * n + 12, i % 8 * n + n - 12, i / 8 * n + n - 12); draw(m) } }
                val lane = { ok: Boolean, arrows: List<String> -> OsrmRouter.Lane(ok, arrows) }
                LaneRow(listOf(lane(false, listOf("left")), lane(false, listOf("straight")), lane(true, listOf("straight", "slight right")), lane(true, listOf("right"))), GpxNav.TurnDir.EXIT_RIGHT, n, leftHand = false)
                    .apply { setBounds(0, n * 2, intrinsicWidth, n * 2 + intrinsicHeight); draw(m) }
                // The lane to turn round: by the left, and by the right where people drive on the left.
                LaneRow(listOf(lane(true, listOf("uturn", "left")), lane(false, listOf("straight"))), GpxNav.TurnDir.UTURN, n, leftHand = false)
                    .apply { setBounds(0, n * 7 / 2, intrinsicWidth, n * 7 / 2 + intrinsicHeight); draw(m) }
                LaneRow(listOf(lane(false, listOf("straight")), lane(true, listOf("uturn", "right"))), GpxNav.TurnDir.UTURN, n, leftHand = true)
                    .apply { setBounds(n * 3, n * 7 / 2, n * 3 + intrinsicWidth, n * 7 / 2 + intrinsicHeight); draw(m) }
                SpeedCamera.Kind.entries.forEachIndexed { i, k -> m.drawBitmap(CameraIcon.bitmap(k, n * 0.36f), (4 + i) * n + 6f, n * 2f + 6f, null) }
                File(out, "giros.png").outputStream().use { more.compress(Bitmap.CompressFormat.PNG, 100, it) }
                File(out, "iconos.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            s.startsWith("shot:") -> shot(s.removePrefix("shot:"))
            s.startsWith("watch:") -> { up(); val (n, secs) = s.removePrefix("watch:").split("/"); for (i in 1..secs.toInt() / 6) { ride(6.0, 90f, 11f); shot("$n$i") } }
            s == "groupstop" -> { up(); ride(12.0, course, 0f); shot("grupo-parado") }
            s == "leave" -> { main.post { GroupRide.leave() }; Thread.sleep(3000); if (vp != null) { ride(2.0); shot("grupo-fuera") } }
            s == "modern" -> { down(); MapPrefs.setDashModern(this, true) }
            s == "classic" -> { down(); MapPrefs.setDashModern(this, false) }
            s == "day" || s == "night" -> { down(); NightPrefs.setTheme(this, if (s == "day") MapTheme.DAY else MapTheme.NIGHT) }
            s == "auto" -> { down(); NightPrefs.setTheme(this, MapTheme.AUTO) }
            // area:10 downloads that many km around the bike like the maps screen does, asks the saved roads for a route, deletes it.
            s.startsWith("area:") -> area(s.removePrefix("area:").toDouble())
            s.startsWith("follow:") -> s.removePrefix("follow:").split("/").let { onRoute = it[0].toDouble() to it[1].toDouble() }
            // The group's screen, for pictures taken from the PC; the made-up GPS goes on underneath. Without the voice trial's row.
            s == "screen" -> {
                GroupVoice.setOn(applicationContext, false)
                val hide = object : android.app.Application.ActivityLifecycleCallbacks {
                    override fun onActivityResumed(a: Activity) {
                        for (id in listOf(R.id.group_voice_switch, R.id.group_voice_note)) a.findViewById<android.view.View>(id)?.visibility = android.view.View.GONE
                    }
                    override fun onActivityCreated(a: Activity, b: Bundle?) {}
                    override fun onActivityStarted(a: Activity) {}
                    override fun onActivityPaused(a: Activity) {}
                    override fun onActivityStopped(a: Activity) {}
                    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
                    override fun onActivityDestroyed(a: Activity) {}
                }
                application.registerActivityLifecycleCallbacks(hide)
                ui { startActivity(android.content.Intent(this, GroupRideActivity::class.java)) }
            }
            // at:41.41286/2.19961/45 puts the bike there, heading that way (a straight road with a known limit).
            s.startsWith("at:") -> s.removePrefix("at:").split("/").let { lat = it[0].toDouble(); lon = it[1].toDouble(); course = it[2].toFloat() }
            // size:480x736 is another dash from here on (a portrait one).
            s.startsWith("size:") -> { down(); s.removePrefix("size:").split("x").let { dashW = it[0].toInt(); dashH = it[1].toInt() } }
            s.startsWith("wait:") -> ride(s.removePrefix("wait:").toDouble())
            s == "down" -> down()
            s.startsWith("design:") -> ui { DashboardMode.setDesign(applicationContext, DashboardMode.Design.byId(s.removePrefix("design:"))) }
            s == "on" || s == "off" -> { up(); dash(s == "on") }
            s.startsWith("preview:") -> {
                val b = DashboardMode.preview(applicationContext, DashboardMode.Design.byId(s.removePrefix("preview:")), dashW, dashH)
                File(out, "preview.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            else -> say("no sé qué es")
        }
    }
}
