// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject
import java.util.Locale

/**
 * What the tile and the watch-face complication show. The phone pushes a small summary on
 * /ocm/tile about once a minute while riding (Wear OS throttles tile refreshes, so no live speed),
 * plus once when the ride ends.
 */
object RideGlance {
    private const val PREFS = "glance"

    data class State(val riding: Boolean, val distanceM: Double, val movingMs: Long, val avgKmh: Double, val at: Long)

    fun save(ctx: Context, json: String) {
        val o = try { JSONObject(json) } catch (_: Exception) { return }
        Units.load(ctx)
        Units.take(ctx, o)
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // The phone remembers the last finished ride's numbers ("last"): keep them for the summary card.
        o.optJSONObject("last")?.let { l ->
            if (l.optDouble("dist", 0.0) > 0.0) {
                p.edit()
                    .putFloat("lr_dist", l.optDouble("dist", 0.0).toFloat())
                    .putLong("lr_mov", l.optLong("mov"))
                    .putFloat("lr_avg", l.optDouble("avg", 0.0).toFloat())
                    .putFloat("lr_max", l.optDouble("max", 0.0).toFloat())
                    .putLong("lr_end", l.optLong("end"))
                    .apply()
            }
        }
        // End of ride: the phone's recorder may already be reset — keep the last numbers we had.
        if (!o.optBoolean("session") && o.optDouble("dist", 0.0) <= 0.0) {
            p.edit().putBoolean("riding", false).putLong("at", System.currentTimeMillis()).apply()
            refresh(ctx)
            return
        }
        p.edit()
            .putBoolean("riding", o.optBoolean("session"))
            .putFloat("dist", o.optDouble("dist", 0.0).toFloat())
            .putLong("mov", o.optLong("mov"))
            .putFloat("avg", o.optDouble("avg", 0.0).toFloat())
            .putLong("at", System.currentTimeMillis())
            .apply()
        refresh(ctx)
    }

    /** The ride just saved on the phone, with its record or trophy if there is one (buzzes once for it). */
    fun saveSummary(ctx: Context, json: String) {
        val o = try { JSONObject(json) } catch (_: Exception) { return }
        val km = o.optDouble("km", 0.0)
        if (km <= 0.0) return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val head = o.optString("head")
        val same = p.getString("lr_id", "") == o.optString("id")
        val e = p.edit().putString("lr_id", o.optString("id"))
            .putFloat("lr_dist", (km * 1000.0).toFloat()).putLong("lr_mov", o.optLong("min") * 60_000L)
            .putFloat("lr_avg", o.optDouble("avg", 0.0).toFloat()).putFloat("lr_max", o.optDouble("max", 0.0).toFloat())
        if (!same) e.putLong("lr_end", System.currentTimeMillis()).remove("lr_head")
        if (head.isNotBlank()) e.putString("lr_head", head.take(60))
        e.apply()
        if (head.isNotBlank() && !(same && p.getString("lr_buzzed", "") == o.optString("id"))) {
            p.edit().putString("lr_buzzed", o.optString("id")).apply()
            PhoneLink.buzz(ctx, longArrayOf(0, 90, 90, 90, 90, 260))
        }
        refresh(ctx)
    }

    /** The last finished ride, for the summary card on the main page. */
    data class LastRide(
        val distanceM: Double, val movingMs: Long, val avgKmh: Double, val maxKmh: Double, val endMs: Long, val headline: String? = null,
    )

    fun lastRide(ctx: Context): LastRide? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val end = p.getLong("lr_end", 0)
        val dist = p.getFloat("lr_dist", 0f).toDouble()
        if (end <= 0L || dist <= 0.0) return null
        return LastRide(dist, p.getLong("lr_mov", 0), p.getFloat("lr_avg", 0f).toDouble(), p.getFloat("lr_max", 0f).toDouble(), end, p.getString("lr_head", null))
    }

    fun load(ctx: Context): State? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains("at")) return null
        // A "riding" state older than 5 min means we missed the end of the ride.
        val at = p.getLong("at", 0)
        val riding = p.getBoolean("riding", false) && System.currentTimeMillis() - at < 5 * 60_000L
        return State(riding, p.getFloat("dist", 0f).toDouble(), p.getLong("mov", 0), p.getFloat("avg", 0f).toDouble(), at)
    }

    fun refresh(ctx: Context) {
        try {
            TileService.getUpdater(ctx).requestUpdate(RideTileService::class.java)
        } catch (_: Exception) {
        }
        try {
            ComplicationDataSourceUpdateRequester
                .create(ctx, ComponentName(ctx, RideComplicationService::class.java))
                .requestUpdateAll()
        } catch (_: Exception) {
        }
    }

    fun km(m: Double): String = String.format(Locale.getDefault(), if (Units.dist(m) < 100) "%.1f" else "%.0f", Units.dist(m))

    fun duration(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d h", s / 3600, (s % 3600) / 60)
        else String.format(Locale.ROOT, "%d %s", s / 60, Units.min())
    }

    fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 7,
        Intent(ctx, WearMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE,
    )
}

/** Tile: current ride (km · time · average) or, when not riding, where the bike is parked. */
class RideTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture { c ->
            c.set(
                TileBuilders.Tile.Builder()
                    .setResourcesVersion(RES_VERSION)
                    .setFreshnessIntervalMillis(60_000)
                    .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout()))
                    .build()
            )
            "ride-tile"
        }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> =
        CallbackToFutureAdapter.getFuture { c ->
            c.set(ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build())
            "ride-tile-res"
        }

    private fun layout(): LayoutElementBuilders.LayoutElement {
        Units.load(this)
        val s = RideGlance.load(this)
        val parked = PhoneLink.parked(this)
        val (head, big, sub) = when {
            s != null && s.riding -> Triple(
                getString(R.string.tile_riding),
                Units.long(s.distanceM),
                "${RideGlance.duration(s.movingMs)} · ${getString(R.string.pill_avg, Units.speed(s.avgKmh))}",
            )
            parked != null -> Triple(
                getString(R.string.tile_parked),
                android.text.format.DateUtils.getRelativeTimeSpanString(
                    parked.third, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                ).toString(),
                getString(R.string.tile_tap_compass),
            )
            s != null -> Triple(
                getString(R.string.tile_last_ride),
                Units.long(s.distanceM),
                "${RideGlance.duration(s.movingMs)} · ${getString(R.string.pill_avg, Units.speed(s.avgKmh))}",
            )
            else -> Triple("RideScreen AA", "—", getString(R.string.tile_no_data))
        }
        val launch = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    // Parked and not riding: straight to the "where's my bike" compass.
                    .setClassName(
                        if ((s == null || !s.riding) && parked != null) FindBikeActivity::class.java.name
                        else WearMainActivity::class.java.name
                    )
                    .build()
            ).build()
        val column = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text(head, 13f, GOLD, false))
            .addContent(text(big, 30f, WHITE, true))
            .addContent(text(sub, 13f, GREY, false))
            .build()
        return LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand())
            .setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(ModifiersBuilders.Clickable.Builder().setId("open").setOnClick(launch).build())
                    .build()
            )
            .addContent(column)
            .build()
    }

    private fun text(s: String, sizeSp: Float, color: Int, bold: Boolean) =
        LayoutElementBuilders.Text.Builder()
            .setText(s)
            .setMaxLines(1)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(DimensionBuilders.sp(sizeSp))
                    .setColor(ColorBuilders.argb(color))
                    .setWeight(
                        if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL
                    )
                    .build()
            )
            .build()

    companion object {
        private const val RES_VERSION = "1"
        private const val GOLD = 0xFFD1A955.toInt()
        private const val WHITE = 0xFFF1F4EC.toInt()
        private const val GREY = 0xFF9E9E9E.toInt()
    }
}

/** Watch-face complication (short text): km of the current or last ride. */
class RideComplicationService : ComplicationDataSourceService() {

    override fun onComplicationRequest(request: ComplicationRequest, listener: ComplicationRequestListener) {
        listener.onComplicationData(build(request.complicationType, RideGlance.load(this)))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        build(type, RideGlance.State(true, 23_400.0, 1_900_000, 41.0, 0))

    private fun build(type: ComplicationType, s: RideGlance.State?): ComplicationData? {
        if (type != ComplicationType.SHORT_TEXT) return null
        Units.load(this)
        val value = s?.let { RideGlance.km(it.distanceM) } ?: "--"
        return ShortTextComplicationData.Builder(
            PlainComplicationText.Builder(value).build(),
            PlainComplicationText.Builder(getString(R.string.complication_desc)).build(),
        )
            .setTitle(PlainComplicationText.Builder(Units.unit()).build())
            .setTapAction(RideGlance.openApp(this))
            .build()
    }
}
