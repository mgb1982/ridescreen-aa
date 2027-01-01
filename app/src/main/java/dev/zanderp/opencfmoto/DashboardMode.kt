// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.SystemClock

/**
 * v2.4 · custom dashboard: the bike's dash shows our own gauges (RPM, speed, coolant, throttle, battery
 * voltage) instead of Android Auto, drawn by [DashboardRenderer] into the same video the compositor sends.
 *
 * Read only: everything shown comes from [ObdLive] (the rider's own ELM327) and the phone's GPS. With no
 * OBD data the speed still comes from the GPS and the rest shows "—". Android Auto keeps running underneath
 * (see [AaCompositor.setLiveLayer]), so switching back is instant.
 *
 * Launchers: the Controls screen, `app.ridescreen.action.DASH` / `DASH_ON` / `DASH_OFF` for Tasker / Key
 * Mapper (see [ExternalControl]), the app-icon shortcut ([DashboardToggleActivity]) and the "start in the
 * dashboard" setting.
 */
object DashboardMode {
    enum class Theme(val id: String) {
        AUTO("auto"), LIGHT("light"), DARK("dark");

        companion object {
            fun byId(id: String?): Theme = entries.firstOrNull { it.id == id } ?: AUTO
        }
    }

    /** What the gauges show right now. Null fields draw as "—". */
    data class Data(
        val rpm: Double?,
        val speedKmh: Double?,
        val speedFromGps: Boolean,
        val coolant: Double?,
        val throttle: Double?,
        val volt: Double?,
        val load: Double?, val intake: Double?, val baro: Double?, val absoluteLoad: Double?, val relativeThrottle: Double?,
        /** A fresh OBD reading exists (false: contact off, adapter away, or the radio lent to the keyless box). */
        val obdLive: Boolean,
        // ── phone readings for the dashboard without OBD (see [DashFallback]); null = unknown, so existing callers are unchanged
        /** Epoch milliseconds now (clock face, "Time" card). */
        val clockMs: Long? = null,
        /** The group ride, for the designs that show it (format 2); null without an active group. */
        var group: GroupDashData? = null,
        /** Trip in progress ([TripLogger]): kilometres, moving time, average moving speed, top speed. */
        val tripKm: Double? = null, val tripMovingMs: Long? = null, val avgKmh: Double? = null, val maxKmh: Double? = null,
        /** Phone battery, percent. */
        val phoneBatteryPct: Int? = null,
        /** Android Auto navigation: metres to the next turn (null when not navigating). */
        val nextTurnM: Int? = null,
        /** From the GPS fix that also gives [speedKmh]: altitude in metres, heading in degrees. */
        val altitudeM: Double? = null, val headingDeg: Double? = null,
        /** Cached outside temperature from the Home weather card. */
        val outsideC: Double? = null,
        /** 3.1 · the Lean card ([LeanTracker]); null when the card is not shown. */
        val lean: LeanTracker.Reading? = null,
        /** Draw the phone layout instead of the OBD one ([DashFallback.noObd]). */
        val noObd: Boolean = false,
        /** An OBD adapter is configured (the "No OBD data" notice is for those riders only). */
        val obdConfigured: Boolean = true,
        /** 3.2 · [volt] was read from the keyless box, not from the engine. */
        val voltFromBox: Boolean = false,
        /** Tyres, km and fuel said by the bike's own modules; null on a bike that doesn't ([BikeBox]). */
        val bike: BikeBox.Values? = null,
    ) {
        /** For a rider on miles: the speeds in mph and the trip in miles, under the same names. */
        fun inMiles(): Data = copy(
            speedKmh = speedKmh?.let { FmtCore.speedOf(it, true) }, avgKmh = avgKmh?.let { FmtCore.speedOf(it, true) },
            maxKmh = maxKmh?.let { FmtCore.speedOf(it, true) }, tripKm = tripKm?.let { FmtCore.distanceValue(it * 1000.0, true) },
            bike = bike?.inMiles(),
        )
    }

    // Red zone from 9,000 rpm (confirmed by Manel for the 125X). Every RPM gauge colours red from RPM_RED.
    // Coolant: amber from 105 °C (above the normal fan-controlled range), red from 115 °C.
    const val RPM_MAX = 10_000.0
    const val RPM_RED = 9_000.0
    const val COOLANT_AMBER = 105.0
    const val COOLANT_RED = 115.0

    private const val PREFS = "dash_dashboard"
    private const val OBD_FRESH_MS = 5_000L
    /** GPS speed jitters at a standstill; below this it is shown as 0. */
    private const val GPS_STILL_KMH = 2.0

    /** The rider wants the dashboard (kept across reconnects until the projection is stopped). */
    @Volatile var wanted = false
        private set

    /** elapsedRealtime of the last OBD reading seen by [collect] (or of its first call): the "silent for 30 s" clock. 0 = not started. */
    @Volatile private var obdSeenAt = 0L

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun theme(ctx: Context): Theme = Theme.byId(BikeScope.getString(prefs(ctx), ctx, "theme", null))
    fun setTheme(ctx: Context, t: Theme) = BikeScope.putString(prefs(ctx), ctx, "theme", t.id)

    enum class Design(val id: String) {
        SPORT("sport"), RACING("racing"), TOURING("touring"),
        CLEAN("clean"), PIT("pit"), CLASSIC("classic"), FOCUS("focus"),
        /** v2.7 · photo-real faces ([DashSkins]). */
        LED("led"), ANALOG("analog"), VFD("vfd"), MINIMAL("minimal"), COCKPIT("cockpit"),
        /** Android Auto window on the left, data column on the right (see [AaWindowLayout]). */
        WINDOW("window"),
        /** The map on the whole dash, with the speed, the limit, the turns and the group over it. With Android Auto, its picture alone. */
        MAP("map");
        companion object { fun byId(id: String?): Design = entries.firstOrNull { it.id == id } ?: SPORT }
    }
    /**
     * Gauge full scale, per bike (Controls ▸ dashboard). Defaults follow the bike picked in the app:
     * 140 km/h / 10,000 rpm for the 125 range, 240 km/h / 14,000 rpm otherwise.
     */
    val SPEED_MAX_OPTIONS = listOf(120, 140, 160, 200, 240)
    val RPM_MAX_OPTIONS = listOf(10_000, 12_000, 14_000)
    private fun small125(ctx: Context): Boolean = try {
        BikePicker.selected(ctx)?.dashKey == "125x"
    } catch (_: Exception) { false }
    fun speedMax(ctx: Context): Int {
        val v = prefs(ctx).getInt("speed_max" + (BikeScope.suffix(ctx)?.let { "#$it" } ?: ""), 0)
        return v.takeIf { it in SPEED_MAX_OPTIONS } ?: if (small125(ctx)) 140 else 240
    }
    fun setSpeedMax(ctx: Context, v: Int) =
        prefs(ctx).edit().putInt("speed_max" + (BikeScope.suffix(ctx)?.let { "#$it" } ?: ""), v).apply()
    fun rpmMax(ctx: Context): Int {
        val v = prefs(ctx).getInt("rpm_max" + (BikeScope.suffix(ctx)?.let { "#$it" } ?: ""), 0)
        return v.takeIf { it in RPM_MAX_OPTIONS } ?: if (small125(ctx)) 10_000 else 14_000
    }
    fun setRpmMax(ctx: Context, v: Int) =
        prefs(ctx).edit().putInt("rpm_max" + (BikeScope.suffix(ctx)?.let { "#$it" } ?: ""), v).apply()

    fun design(ctx: Context): Design = Design.byId(BikeScope.getString(prefs(ctx), ctx, "design", null))
    fun setDesign(ctx: Context, value: Design) {
        BikeScope.putString(prefs(ctx), ctx, "design", value.id)
        BikeScope.putString(prefs(ctx), ctx, "pack", "")   // a built-in design replaces an imported one
        groupOwnDesign = GroupRide.active
        packMemo = null
        // The window design needs Android Auto's video: the saver (video focus LOSS) can't apply there.
        if (wanted) redress(ctx.applicationContext)
    }

    // 2.6 · imported designs ([DashPack]); per bike, like the design. Empty = the built-in [design].
    fun packId(ctx: Context): String? = BikeScope.getString(prefs(ctx), ctx, "pack", null)?.takeIf { it.isNotEmpty() }
    fun setPack(ctx: Context, id: String) {
        BikeScope.putString(prefs(ctx), ctx, "pack", id)
        groupOwnDesign = GroupRide.active
        packMemo = null
        if (wanted) redress(ctx.applicationContext)
    }

    /** The map (or Android Auto) is the whole dashboard: the built-in "full screen map" is in use, not an imported design. */
    fun fullMap(ctx: Context): Boolean = design(ctx) == Design.MAP && activePack(ctx) == null

    /** The design changed with the dashboard up. */
    private fun redress(app: Context) {
        applySaver(app, saver(app) && !aaWindow(app))
        AaVideoBridge.pipeline?.let { putLayer(app, it) }
        DashOnMap.host?.refresh()
    }
    /** After an import or a delete: the next frame looks the pack up again. */
    fun packsChanged() { packMemo = null }

    private class PackMemo(val key: String, val day: Int, val at: Long, val pack: DashPackStore.Installed?)
    @Volatile private var packMemo: PackMemo? = null

    /**
     * The imported design in use, or null for the built-in one: none chosen, deleted, or outside its dates
     * (Christmas can't be used after 6 January: the bike falls back to the built-in design). Asked every frame,
     * so the answer is kept for 5 s.
     */
    fun activePack(ctx: Context): DashPackStore.Installed? {
        val now = SystemClock.elapsedRealtime()
        // While riding in a group the dashboard is the group's own design (map and riders), once the app has it.
        if (GroupRide.active && !groupOwnDesign) GroupDashPack.installed(ctx)?.let { return it }
        val id = packId(ctx) ?: return null
        val cal = java.util.Calendar.getInstance()
        val today = (cal.get(java.util.Calendar.MONTH) + 1) * 100 + cal.get(java.util.Calendar.DAY_OF_MONTH)
        packMemo?.let { m -> if (m.key == id && m.day == today && now - m.at < 5_000) return m.pack }
        val inst = DashPackStore.get(ctx, id)?.takeIf { it.pack.availableOn(today / 100, today % 100) }
        if (inst == null && packMemo?.key != id) LogBus.log("[DASHPACK] $id not available — built-in design shown")
        packMemo = PackMemo(id, today, now, inst)
        return inst
    }
    /** Part of every preview cache key. */
    fun packKey(ctx: Context): String = (activePack(ctx)?.stamp ?: "") +
        // In a group ride the picture shows the riders: it is another picture when they change.
        (if (GroupRide.active) "|" + (runCatching { GroupRide.dashData()?.signature() }.getOrNull() ?: "") else "")

    // 2.5 · the rider's own picture behind the dashboards (per bike, see [DashBackground]).
    /** IMAGE only when this bike's own file exists (the saved mode can be inherited from the global key). */
    fun bgMode(ctx: Context): DashBackground.Mode = DashBackground.effectiveMode(
        DashBackground.Mode.byId(BikeScope.getString(prefs(ctx), ctx, "bg_mode", null)),
        DashBackgroundStore.file(ctx).isFile)
    fun bgFit(ctx: Context): DashBackground.Fit = DashBackground.Fit.byId(BikeScope.getString(prefs(ctx), ctx, "bg_fit", null))
    fun bgVeil(ctx: Context): Int = DashBackground.clampVeil(BikeScope.getInt(prefs(ctx), ctx, "bg_veil", DashBackground.VEIL_DEFAULT))
    fun setBgFit(ctx: Context, fit: DashBackground.Fit) = BikeScope.putString(prefs(ctx), ctx, "bg_fit", fit.id)
    fun setBgVeil(ctx: Context, pct: Int) = BikeScope.putInt(prefs(ctx), ctx, "bg_veil", DashBackground.clampVeil(pct))
    /** A new picture was saved: remember its timestamp so every cache sees it changed. */
    fun setBgImage(ctx: Context, versionMs: Long, bikeKey: String? = BikeScope.suffix(ctx)) {
        // [bikeKey] is the one captured when the pick started (the selected bike may have changed meanwhile).
        fun k(base: String) = bikeKey?.let { "$base#$it" } ?: base
        prefs(ctx).edit().putString(k("bg_version"), versionMs.toString())
            .putString(k("bg_mode"), DashBackground.Mode.IMAGE.id).apply()
    }
    /** Back to the original background; the file goes too. */
    fun clearBgImage(ctx: Context) {
        BikeScope.putString(prefs(ctx), ctx, "bg_mode", DashBackground.Mode.DEFAULT.id)
        BikeScope.putString(prefs(ctx), ctx, "bg_version", "0")
        DashBackgroundStore.remove(ctx)
    }
    fun background(ctx: Context): DashBackground.Setting {
        val mode = bgMode(ctx)
        if (mode == DashBackground.Mode.DEFAULT) return DashBackground.Setting.DEFAULT
        val version = BikeScope.getString(prefs(ctx), ctx, "bg_version", null)?.toLongOrNull() ?: 0L
        return DashBackground.Setting(mode, bgFit(ctx), bgVeil(ctx), version, DashBackgroundStore.file(ctx).absolutePath)
    }

    /** Share (percent) of the Android Auto window hidden at the bottom (its shortcut bar); per bike. */
    fun windowCrop(ctx: Context): Int =
        WindowCrop.coerce(BikeScope.getInt(prefs(ctx), ctx, "aa_window_crop", WindowCrop.DEFAULT))
    fun setWindowCrop(ctx: Context, pct: Int) {
        val v = WindowCrop.coerce(pct)
        BikeScope.putInt(prefs(ctx), ctx, "aa_window_crop", v)
        AaWindowLayout.bottomCropPct = v   // the compositor reads it every frame: live
    }

    /** The version of the imported design this bike's dash gets: the portrait one, if the dash is and the design has it. */
    private fun shown(ctx: Context, pack: DashPackStore.Installed? = activePack(ctx)): DashPack.Pack? = pack?.pack?.let { p ->
        if (p.portrait == null) p else previewSize(ctx).let { (w, h) -> p.on(w, h) }
    }

    /** 2.5 · the dashboard shows Android Auto in a window ([AaWindowLayout]). */
    fun aaWindow(ctx: Context): Boolean {
        val pack = activePack(ctx)
        // 2.6.1 · an imported design with a "screen" layer shows Android Auto in its own rectangle (day and night may differ).
        val shown = shown(ctx, pack)
        val screen = shown?.screen(isLight(ctx))
        AaWindowLayout.packScreen = screen?.let { AaWindowLayout.PackScreen(it.x, it.y, it.w, it.h, it.cover, shown.w, shown.h) }
        AaWindowLayout.group = pack != null && GroupDashPack.tall(pack, 1, 2)
        val own = if (pack == null) design(ctx) else null
        AaWindowLayout.whole = own == Design.MAP
        return if (pack != null) screen != null else own == Design.WINDOW || own == Design.MAP
    }

    /** Sample snapshot for the style picker; copied because the renderer reuses its live bitmap. */
    /** The style sheet's sample sliders (speed, rpm, coolant, volts), like the iPhone app's. */
    class Sample(val speedKmh: Double, val rpm: Double, val coolant: Double, val volt: Double)

    /** Size the pictures of the phone are drawn at: this bike's own dash when it is a portrait one, else 800×416. */
    fun previewSize(ctx: Context): Pair<Int, Int> =
        VideoPrefs.detectedPanelSize(ctx)?.takeIf { (w, h) -> w in 200..2000 && h in 200..2000 && TallLayout.isTall(w, h) } ?: (800 to 416)

    fun preview(
        ctx: Context, design: Design, width: Int, height: Int, sample: Sample? = null, pack: DashPackStore.Installed? = activePack(ctx),
    ): android.graphics.Bitmap {
        // A rider without an adapter sees the phone layout (what their bike will show); the others, the OBD one.
        val noObd = !DashPhone.adapterConfigured(ctx)
        val data = if (noObd) sampleNoObd(speedKmh = sample?.speedKmh ?: 24.0) else sampleObd(sample = sample)
        // While riding in a group the picture shows the riders there are, not an empty list.
        data.group = runCatching { GroupRide.dashData() }.getOrNull()
        // 2.5: the rider's own fields, order and colour, so the picker shows what the bike will.
        return DashboardRenderer.render(
            ctx, width, height, data, isLight(ctx), design, visibleFields(ctx), standalone = true,
            cardOrder = cardOrder(ctx), accent = accent(ctx), bg = background(ctx), pack = pack,
        )
    }

    private val obdFieldIds = listOf("rpm", "speed", "coolant", "volt", "load", "intake", "baro", "absolute", "throttle")
    /** OBD fields first (their keys and order never change), then the phone readings. */
    private val fieldIds = obdFieldIds + DashFallback.PHONE_IDS
    fun visibleFields(ctx: Context): Set<String> {
        val p = prefs(ctx)
        val suffix = BikeScope.suffix(ctx)
        val scopedKey = suffix?.let { "fields#$it" }
        val key = if (scopedKey != null && p.contains(scopedKey)) scopedKey else "fields"
        // Nothing saved: the OBD fields, as before. The phone readings are opt-in (they appear on their own without OBD).
        val saved = p.getStringSet(key, null)?.toSet() ?: return obdFieldIds.toSet()
        val migrationKey = "fields_throttle_migrated#$key"
        if (!p.getBoolean(migrationKey, false)) {
            // "throttle" used to mean PID 0x11 and "relative" meant PID 0x45.
            val migrated = (saved - "throttle" - "relative").toMutableSet()
            if ("relative" in saved) migrated.add("throttle")
            p.edit().putStringSet(key, migrated).putBoolean(migrationKey, true).apply()
            return migrated
        }
        return saved.intersect(fieldIds.toSet())
    }
    fun setVisibleFields(ctx: Context, fields: Set<String>) {
        val suffix = BikeScope.suffix(ctx)
        val key = suffix?.let { "fields#$it" } ?: "fields"
        prefs(ctx).edit()
            .putStringSet(key, fields.toSet())
            .putBoolean("fields_throttle_migrated#$key", true)
            .apply()
    }
    fun fieldIds(): List<String> = fieldIds

    /** Sample phone readings for the previews and the offline "Cuadro": a trip of 12.4 km at 24 km/h average, 76 % battery, a turn in 350 m. */
    internal fun sampleNoObd(nowMs: Long = System.currentTimeMillis(), speedKmh: Double = 24.0) = Data(
        rpm = null, speedKmh = speedKmh, speedFromGps = true, coolant = null, throttle = null, volt = null,
        load = null, intake = null, baro = null, absoluteLoad = null, relativeThrottle = null, obdLive = false,
        clockMs = nowMs, tripKm = 12.4, tripMovingMs = (12.4 / 24.0 * 3_600_000.0).toLong(), avgKmh = 24.0, maxKmh = 88.0,
        phoneBatteryPct = 76, nextTurnM = 350, altitudeM = 312.0, headingDeg = 48.0, outsideC = 18.0,
        lean = SAMPLE_LEAN, noObd = true, obdConfigured = false,
    )

    /** The same for a rider with an adapter. The dash gets the phone readings too ([collect]), so a design with a clock is not left empty. */
    internal fun sampleObd(nowMs: Long = System.currentTimeMillis(), sample: Sample? = null) = sampleNoObd(nowMs).copy(
        rpm = sample?.rpm ?: 1832.0, speedKmh = sample?.speedKmh ?: 0.0, speedFromGps = false, coolant = sample?.coolant ?: 94.0,
        throttle = 10.0, volt = sample?.volt ?: 14.1, load = 44.0, intake = 42.0,
        baro = 100.0, absoluteLoad = 32.0, relativeThrottle = 10.0, obdLive = true, noObd = false, obdConfigured = true, bike = SAMPLE_BIKE,
    )

    private val SAMPLE_BIKE = BikeBox.Values(
        2.1, 24.0, 2.3, 26.0, 2909.0, 12.4, 80.0, 330.0, serviceKm = 3177.0, engineMin = 24.0, engineHours = 125.6, avgL100 = 2.8, moduleC = 29.0, engineC = 87.0,
        coolantC = 88.1, volt = 14.6, mapKpa = 62.0, wheelA = 0.0, wheelB = 0.0, liveL100 = 3.4, rideL100 = 2.9,
    )

    /** Previews: a left-hander at 24 degrees, 0.4 G, peaks 41 left / 36 right. */
    private val SAMPLE_LEAN = LeanTracker.Reading(true, -24.0, 41.0, 36.0, 0.4)

    // ── 2.5 · layout engine settings (per bike, like the fields)

    /** Fields shown as cards, in their default order. The others are dials or bars. */
    fun cardFields(): List<String> = DashLayout.DEFAULT_CARDS

    /** The rider's card order; ids it misses follow in the default order ([DashLayout.orderedCards]). */
    fun cardOrder(ctx: Context): List<String> =
        DashLayout.orderedCards(DashLayout.parseOrder(BikeScope.getString(prefs(ctx), ctx, "card_order", null)),
            DashLayout.DEFAULT_CARDS.toSet())
    fun setCardOrder(ctx: Context, order: List<String>) =
        BikeScope.putString(prefs(ctx), ctx, "card_order", DashLayout.encodeOrder(order))
    /** Moves one card a place up (-1) or down (+1). */
    fun moveCard(ctx: Context, id: String, delta: Int) = setCardOrder(ctx, DashLayout.move(cardOrder(ctx), id, delta))

    /** Accent colour (opaque ARGB), or 0 for the style's own. */
    fun accent(ctx: Context): Int = DashLayout.parseColor(BikeScope.getString(prefs(ctx), ctx, "accent", null))
    fun setAccent(ctx: Context, color: Int) = BikeScope.putString(prefs(ctx), ctx, "accent", DashLayout.encodeColor(color))

    /** A3 · battery saver: Android Auto stops sending video while the dashboard is shown. Off by default. */
    fun saver(ctx: Context) = BikeScope.getBoolean(prefs(ctx), ctx, "saver", false)
    fun setSaver(ctx: Context, on: Boolean) {
        BikeScope.putBoolean(prefs(ctx), ctx, "saver", on)
        if (wanted) applySaver(ctx.applicationContext, on && !aaWindow(ctx))   // now, if the dashboard is up (never with the AA window)
    }

    /** Open straight into the dashboard when the dash connects, instead of Android Auto. */
    fun startInDashboard(ctx: Context) = BikeScope.getBoolean(prefs(ctx), ctx, "start", false)
    fun setStartInDashboard(ctx: Context, on: Boolean) = BikeScope.putBoolean(prefs(ctx), ctx, "start", on)

    /** Light palette: forced, or (Auto) whenever the map would be in its day theme. */
    fun isLight(ctx: Context): Boolean = when (theme(ctx)) {
        Theme.LIGHT -> true
        Theme.DARK -> false
        Theme.AUTO -> !NightPrefs.isNightNow(ctx)
    }

    /** Adds the "Dashboard" shortcut to the app icon's long-press menu (dynamic: it must use this build's package id). */
    fun publishShortcut(ctx: Context) {
        try {
            val app = ctx.applicationContext
            val intent = android.content.Intent(app, DashboardToggleActivity::class.java)
                .setAction(android.content.Intent.ACTION_VIEW)
            val info = androidx.core.content.pm.ShortcutInfoCompat.Builder(app, "dashboard")
                .setShortLabel(app.getString(R.string.dash_shortcut))
                .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(app, R.drawable.ic_line_dash))
                .setIntent(intent)
                .build()
            androidx.core.content.pm.ShortcutManagerCompat.pushDynamicShortcut(app, info)
        } catch (e: Exception) {
            LogBus.log("[DASHBOARD] shortcut not added: $e")
        }
    }

    // ── switching

    /** The dashboard was put up by the app because a group ride started; it comes down with it. */
    @Volatile private var groupAuto = false
    @Volatile private var groupSeen = false
    /** The rider took the dashboard down during this group ride: it stays down, reconnections included. */
    @Volatile private var groupOff = false
    /** The rider chose another design during this group ride: that one is used until it ends. */
    @Volatile private var groupOwnDesign = false

    /**
     * Called on every change of the group ride. When one starts (or is found running) while something is on the
     * dash, the dashboard goes up with the group's design; when it ends, a dashboard put up that way comes down.
     * The rider's own switch is respected in between: taken down by hand, it stays down.
     */
    @Synchronized
    fun syncGroup(ctx: Context) {
        val on = GroupRide.active
        if (on == groupSeen) return
        groupSeen = on
        groupOff = false
        groupOwnDesign = false
        packMemo = null
        val app = ctx.applicationContext
        if (on) {
            GroupDashPack.ensureAsync(app)
            main.post {
                if (GroupRide.active && !wanted && show(app, true)) groupAuto = true
                designChanged(app)
            }
        } else {
            val mine = groupAuto
            groupAuto = false
            main.post {
                if (mine && wanted) show(app, false)
                designChanged(app)
            }
        }
    }

    /** The design on the dash is another one now (a group started or ended, its design got installed): the saver
     *  may only hold Android Auto's picture when the design has no window for it. */
    internal fun designChanged(app: Context) {
        packMemo = null
        AaVideoBridge.pipeline?.let { if (wanted) { applySaver(app, saver(app) && !aaWindow(app)); putLayer(app, it) } }
        DashOnMap.host?.refresh()
    }

    /** Something has just come up on the dash: with a group ride running the dashboard goes up by itself. */
    private fun wantsGroupDash(): Boolean = GroupRide.active && !groupOff

    /** The RideScreen map has just come up on the dash ([DashOnMap]). */
    fun onMapReady(ctx: Context) {
        if (wanted || startInDashboard(ctx)) show(ctx, true)
        else if (wantsGroupDash() && show(ctx, true)) groupAuto = true
    }

    /** Flip between Android Auto and the dashboard. Returns the new state, or null if it can't be done now. */
    fun toggle(ctx: Context): Boolean? = if (set(ctx, !wanted)) wanted else null

    /** The rider's own switch. True if the request was honoured (turning it off always is). */
    fun set(ctx: Context, on: Boolean): Boolean {
        if (!show(ctx, on)) return false
        groupAuto = false
        groupOff = GroupRide.active && !on
        return true
    }

    private fun show(ctx: Context, on: Boolean): Boolean {
        val vp = AaVideoBridge.pipeline
        // The RideScreen map is what is on the dash (no Android Auto, no compositor): the dashboard goes
        // over the map there, with the map in the design's screen rectangle. See [DashOnMap].
        val map = DashOnMap.host
        if (vp == null && map != null) {
            wanted = on
            obdSeenAt = 0L
            map.refresh()
            LogBus.log("[DASHBOARD] ${if (on) "on" else "off"} over the RideScreen map (theme ${theme(ctx.applicationContext).id})")
            return true
        }
        if (on && (vp == null || ConnectionState.phase != Phase.STREAMING)) {
            LogBus.log("[DASHBOARD] not shown — Android Auto isn't on the dash yet")
            return false
        }
        engage(ctx, vp, on)
        return true
    }

    /** Called by [VideoPipeline] each time the bike canvas is configured (first connect and reconnects). */
    fun onDashReady(ctx: Context, vp: VideoPipeline) {
        if (wanted || startInDashboard(ctx)) engage(ctx, vp, true)
        else if (wantsGroupDash()) { groupAuto = true; engage(ctx, vp, true) }
    }

    /** The projection was stopped by the rider: the next connection starts in Android Auto again. */
    fun reset() {
        wanted = false
        groupAuto = false
        lossPending = false
        AaVideoBridge.videoFocusHeld = false
    }

    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    @Volatile private var saverApp: Context? = null
    /** F1 · the dashboard was engaged with the saver before this AA session was steady: LOSS is owed. */
    @Volatile private var lossPending = false

    /** F1 · the AA session reached steady video: apply a LOSS the dashboard already asked for. */
    fun onAaSteadyVideo() {
        val app = saverApp ?: return
        if (lossPending && SaverFocus.shouldApplyLoss(wanted, saver(app) && !aaWindow(app), AaVideoBridge.aaSteady)) {
            LogBus.log("[DASHBOARD] saver: Android Auto video is steady and the dashboard is up — applying LOSS")
            applySaver(app, true)
        }
    }

    /** F1 · a new (or ended) AA session holds GAIN, whatever the previous one had; the dashboard re-applies. */
    fun onAaSessionReset(why: String) {
        // The dashboard may still be on the dash (same pipeline, Android Auto restarted): owe a LOSS for
        // when the new session is steady. If the pipeline is rebuilt, onDashReady re-engages anyway.
        lossPending = wanted && saverApp?.let { saver(it) && !aaWindow(it) } == true
        if (!AaVideoBridge.videoFocusHeld) return
        AaVideoBridge.videoFocusHeld = false
        LogBus.log("[DASHBOARD] saver: $why — focus back to GAIN; LOSS again once the dashboard is up")
    }

    /**
     * 2.6.1 · Android Auto sent nothing for 15 s while the saver held its screen ([AaSilence]): give the screen back
     * instead of relaunching it (the relaunch cut the music). The saver stays off for the rest of this session (no
     * LOSS owed), so a phone that goes silent under LOSS isn't put through it again.
     */
    fun onAaSilentUnderLoss() {
        if (!AaVideoBridge.videoFocusHeld) return
        AaVideoBridge.videoFocusHeld = false
        lossPending = false
        LogBus.log("[DASHBOARD] saver: Android Auto silent 15 s under LOSS — screen given back (GAIN) to check it is alive; saver off until the next connection")
        try { AaVideoBridge.sendVideoFocus?.invoke(true) } catch (e: Exception) { LogBus.log("[DASHBOARD] saver: focus change failed: $e") }
    }

    /** A3 · hold (true) or give back (false) the screen to Android Auto. */
    private fun applySaver(app: Context, hold: Boolean) {
        saverApp = app
        if (hold && !SaverFocus.shouldApplyLoss(wanted, true, AaVideoBridge.aaSteady)) {
            lossPending = true
            LogBus.log("[DASHBOARD] saver: waiting for steady Android Auto video before applying LOSS")
            return
        }
        lossPending = false
        if (AaVideoBridge.videoFocusHeld == hold) return
        AaVideoBridge.videoFocusHeld = hold
        val send = AaVideoBridge.sendVideoFocus
        LogBus.log("[DASHBOARD] saver: ${if (hold) "Android Auto video focus LOSS (audio and guidance keep going)" else "video focus GAIN back to Android Auto"}${if (send == null) " (no AA session yet)" else ""}")
        try { send?.invoke(!hold) } catch (e: Exception) { LogBus.log("[DASHBOARD] saver: focus change failed: $e") }
        if (!hold) {
            val askedAt = SystemClock.elapsedRealtime()
            main.postDelayed({
                if (!AaVideoBridge.videoFocusHeld && AaVideoBridge.lastAaFrameAtMs < askedAt) {
                    LogBus.log("[DASHBOARD] saver: no Android Auto picture 2 s after giving the screen back — asking for a keyframe")
                    try { AaVideoBridge.requestAaKeyframe?.invoke() } catch (_: Exception) {}
                }
            }, 2_000L)
        }
    }

    private fun engage(ctx: Context, vp: VideoPipeline?, on: Boolean) {
        wanted = on
        val app = ctx.applicationContext
        if (on && saver(app) && !aaWindow(app)) applySaver(app, true) else if (!on || aaWindow(app)) applySaver(app, false)
        AaWindowLayout.bottomCropPct = windowCrop(app)   // per-bike value in force whenever the layer goes up/down
        obdSeenAt = 0L   // each time the dashboard goes up, a configured adapter gets its 30 s before the phone layout
        layerUp = null
        vp?.let { putLayer(app, it) }
        LogBus.log("[DASHBOARD] ${if (on) "on" else "off"} (theme ${theme(app).id})")
    }

    /** What the compositor draws over Android Auto; null before the first time. */
    private var layerUp: Boolean? = null

    /** Our picture over Android Auto, or nothing: without a dashboard, and when the dashboard is the whole map. */
    @Synchronized
    private fun putLayer(app: Context, vp: VideoPipeline) {
        val up = wanted && !fullMap(app)
        if (up == layerUp) return
        layerUp = up
        vp.setLiveLayer(
            if (up) liveBuilder(app) else null,
            if (up) { { signature(app) } } else null,
            if (up) { { aaWindow(app) } } else null,
        )
    }

    /** For [DashOnMapLayer]: what the compositor gets with Android Auto, for a plain view. */
    internal fun liveSignature(app: Context): String = signature(app)
    internal fun liveRender(app: Context, w: Int, h: Int): android.graphics.Bitmap = render(app, w, h)

    private fun liveBuilder(app: Context): (Int, Int) -> android.graphics.Bitmap = { w, h -> render(app, w, h) }

    private fun render(ctx: Context, w: Int, h: Int): android.graphics.Bitmap {
        val pack = activePack(ctx)
        DashPackStore.onDash = pack?.on(w, h)?.stamp
        val face = ChronoController.overlay(  // 0-100 timer countdown/result on top, only while it is active
            ctx,
            DashboardRenderer.render(
                ctx, w, h, collect(ctx), isLight(ctx), design(ctx), visibleFields(ctx),
                cardOrder = cardOrder(ctx), accent = accent(ctx), bg = background(ctx), pack = pack,
            ),
        )
        // The group ride banner, only while a group is active and the design does not list the riders itself.
        return if (pack?.pack?.on(w, h)?.listsGroup(isLight(ctx)) == true) face else GroupDashOverlay.overlay(ctx, face)
    }

    // ── data

    internal fun collect(ctx: Context): Data {
        val now = SystemClock.elapsedRealtime()
        val snap = ObdLive.latest?.takeIf { now - it.atMs <= OBD_FRESH_MS }
        if (obdSeenAt == 0L || snap != null) obdSeenAt = now
        val configured = DashPhone.adapterConfigured(ctx)
        val noObd = DashFallback.noObd(configured, now - obdSeenAt)
        val obdSpeed = snap?.speed
        // One GPS fix feeds speed, altitude and heading (cached for 1 s, no extra location request).
        val fix = if (obdSpeed == null || noObd || DashPhone.wantsFix(ctx)) DashPhone.gps(ctx) else null
        val speed = pickSpeed(obdSpeed, if (obdSpeed == null) fix?.speedKmh else null)
        // Trip stats only while a trip is being recorded.
        val trip = TripLogger.current?.snapshot()?.takeIf { it.recording }
        // 3.2 · the voltage from the keyless box when the OBD does not give it (the OBD always wins).
        val volt = snap?.volt ?: PkeBattery.dashVolts()
        if (snap?.volt == null && showsVolt(ctx)) PkeLive.dashNeedsVolts(ctx)
        return Data(
            rpm = snap?.rpm, speedKmh = speed?.first, speedFromGps = speed?.second == true,
            coolant = snap?.coolant, throttle = snap?.throttle, volt = volt,
            load = snap?.load, intake = snap?.intake, baro = snap?.baro, absoluteLoad = snap?.absoluteLoad,
            relativeThrottle = snap?.relativeThrottle, obdLive = snap != null,
            clockMs = System.currentTimeMillis(),
            group = runCatching { GroupRide.dashData() }.getOrNull(),
            tripKm = trip?.let { it.distanceMeters / 1000.0 }, tripMovingMs = trip?.movingTimeMs,
            avgKmh = trip?.let { DashPhoneMath.avgKmh(it.distanceMeters, it.movingTimeMs) },
            maxKmh = trip?.let { it.maxSpeedMs * 3.6 },
            phoneBatteryPct = DashPhone.battery(ctx), nextTurnM = DashPhone.nextTurnM(),
            altitudeM = fix?.altitudeM, headingDeg = fix?.headingDeg, outsideC = DashPhone.outsideC(ctx),
            lean = if ("lean" in visibleFields(ctx)) LeanLive.reading(RideMotion.isCalibrated(ctx)) else null,
            noObd = noObd, obdConfigured = configured, voltFromBox = snap?.volt == null && volt != null,
            bike = BikeBox.now(),
        )
    }

    /** Focus only draws it with the engine known to be stopped, which without OBD never is. */
    private fun showsVolt(ctx: Context): Boolean = shown(ctx)?.binds("volt", isLight(ctx))
        ?: (design(ctx) != Design.FOCUS && "volt" in visibleFields(ctx) && "volt" in DashFallback.drawnSlots(design(ctx)))

    /** A4 · what the dashboard would paint now, rounded like the renderer (text) and fine enough for needles. */
    private fun signature(ctx: Context): String = signatureOf(
        collect(ctx), isLight(ctx), design(ctx).name,
        // Fields, card order and accent: changing any of them repaints at once.
        visibleFields(ctx).sorted().joinToString(",") + "|" + cardOrder(ctx).joinToString(",") + "|" + accent(ctx) + "|" + background(ctx).key(),
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date()) + "|" + ChronoController.signature() + "|" + GroupRide.signature() +
            "|" + (runCatching { GroupRide.dashData()?.signature() }.getOrNull() ?: "-"),
    )

    // ── pure helpers (unit tested)

    /** Speed, temperatures and percentages to the unit, RPM to 50 (0.5 % of the dial), volts to 0.1. */
    internal fun signatureOf(d: Data, light: Boolean, design: String, fields: String, clock: String): String {
        fun r(v: Double?, step: Double) = v?.let { Math.round(it / step) }?.toString() ?: "-"
        return listOf(
            r(d.rpm, 50.0), r(d.speedKmh, 1.0), d.speedFromGps, r(d.coolant, 1.0), r(d.throttle, 1.0), r(d.volt, 0.1),
            r(d.load, 1.0), r(d.intake, 1.0), r(d.baro, 1.0), r(d.absoluteLoad, 1.0), r(d.relativeThrottle, 1.0),
            d.obdLive, light, design, fields, clock,
            // Phone readings (only matter in the phone layout or when the rider picked them; cheap to include).
            // The clock face's seconds hand ticks once a second.
            d.noObd, r(d.tripKm, 0.1), r(d.avgKmh, 1.0), r(d.maxKmh, 1.0), r(d.phoneBatteryPct?.toDouble(), 1.0),
            r(d.nextTurnM?.toDouble(), 10.0), r(d.altitudeM, 1.0), r(d.headingDeg, 1.0),
            r(d.outsideC, 1.0), d.tripMovingMs?.div(1000L)?.div(if (d.noObd || "moving" in fields) 1L else 60L), if (d.noObd) d.clockMs?.div(1000L) else null,
            d.obdConfigured, d.bike?.signature(),
            if ("lean" in fields) LeanDashMath.signature(d.lean) else null,
        ).joinToString("|")
    }

    /** OBD speed wins; otherwise the GPS one (flagged), with the standstill jitter removed. Null: no speed at all. */
    internal fun pickSpeed(obdKmh: Double?, gpsKmh: Double?): Pair<Double, Boolean>? = when {
        obdKmh != null -> obdKmh to false
        gpsKmh != null -> (if (gpsKmh < GPS_STILL_KMH) 0.0 else gpsKmh) to true
        else -> null
    }

    enum class Level { NORMAL, WARN, ALERT }

    internal fun coolantLevel(c: Double): Level = when {
        c >= COOLANT_RED -> Level.ALERT
        c >= COOLANT_AMBER -> Level.WARN
        else -> Level.NORMAL
    }

    /** How many of [segments] bar segments are lit for [rpm]. */
    internal fun litSegments(rpm: Double?, segments: Int): Int =
        if (rpm == null) 0 else Math.round(rpm.coerceIn(0.0, RPM_MAX) / RPM_MAX * segments).toInt()
}

/** F1 · pure video-focus decisions for the dashboard saver (unit tested). */
internal object SaverFocus {
    /** Opening the video channel always gives the screen to Android Auto. */
    const val CHANNEL_OPEN_GAIN = true
    /** LOSS only with the dashboard wanted, the saver on, and this AA session already at steady video. */
    fun shouldApplyLoss(dashboardWanted: Boolean, saverOn: Boolean, sessionSteady: Boolean): Boolean =
        dashboardWanted && saverOn && sessionSteady
    /** Reply to an AA request for the screen: refuse it only while the saver holds a steady session. */
    fun projectedReplyGain(saverHeld: Boolean, sessionSteady: Boolean): Boolean = !(saverHeld && sessionSteady)
}
