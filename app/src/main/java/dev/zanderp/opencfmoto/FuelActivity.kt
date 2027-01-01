// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.util.Locale
import java.util.concurrent.Executors

/** ⛽ Nearby petrol stations with their SP95 price (Spain). Tap one → navigation, shown on the dash. */
class FuelActivity : AppCompatActivity() {

    private lateinit var list: LinearLayout
    private lateinit var sub: TextView
    private lateinit var progress: ProgressBar
    private lateinit var sortBar: View
    private lateinit var btnCheap: MaterialButton
    private lateinit var btnNear: MaterialButton
    private lateinit var errBox: LinearLayout
    private lateinit var errMsg: TextView
    private lateinit var btnSettings: MaterialButton
    private var result: FuelStations.Result? = null
    private var byDistance = false
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val scroll = ScrollView(this).apply { setBackgroundColor(RideColors.of(context, R.color.bg)) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(24)) }
        scroll.addView(root)
        root.addView(TextView(this).apply {
            setText(R.string.fuel_title)
            textSize = 24f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            typeface = ResourcesCompat.getFont(context, R.font.archivo_black)
        })
        sub = TextView(this).apply {
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, dp(10))
        }
        root.addView(sub)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnCheap = pill(getString(R.string.fuel_sort_price)) { byDistance = false; render() }
        btnNear = pill(getString(R.string.fuel_sort_distance)) { byDistance = true; render() }
        bar.addView(btnCheap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        bar.addView(btnNear, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        sortBar = bar
        styleSortButtons()
        errBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(24), 0, 0)
        }
        errMsg = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        errBox.addView(errMsg)
        val retryBtn = MaterialButton(this).apply {
            text = getString(R.string.ux_retry)
            isAllCaps = false
            setOnClickListener { load() }
        }
        errBox.addView(retryBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        btnSettings = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.home_settings_short)
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                } catch (_: Exception) {
                    Toast.makeText(this@FuelActivity, R.string.open_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
        errBox.addView(btnSettings, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        root.addView(errBox)
        progress =ProgressBar(this)
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(30)
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        load()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun load() {
        errBox.visibility = View.GONE
        sub.setText(R.string.fuel_locating)
        progress.visibility = View.VISIBLE
        val recent = RideExtras.lastLocation(this, 5 * 60_000L)
        if (recent != null) { fetch(recent); return }
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) { fail(getString(R.string.fuel_no_location)); return }
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val provider = if (fine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
        try {
            LocationManagerCompat.getCurrentLocation(lm, provider, android.os.CancellationSignal(), ContextCompat.getMainExecutor(this)) { loc: Location? ->
                val l = loc ?: RideExtras.lastLocation(this, 60 * 60_000L)
                if (l == null) fail(getString(R.string.fuel_no_location)) else fetch(l)
            }
        } catch (e: Exception) {
            val l = RideExtras.lastLocation(this, 60 * 60_000L)
            if (l == null) fail(getString(R.string.fuel_no_location)) else fetch(l)
        }
    }

    private fun fetch(here: Location) {
        // The location answer can arrive after the screen was closed (io already shut down).
        if (isFinishing || isDestroyed || io.isShutdown) return
        sub.setText(R.string.fuel_loading)
        try { io.execute {
            val r = try { FuelStations.near(here) { SafetyDataAndroid.countryCode(applicationContext, here.latitude, here.longitude) } } catch (e: Exception) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (r == null) { fail(getString(R.string.fuel_offline)); return@runOnUiThread }
                result = r
                LogBus.log(
                    if (r.withoutPrices) "[FUEL] no prices here: ${r.stations.size} stations of the map"
                    else "[FUEL] ${r.stations.size} stations within ${r.radiusKm} km (source ${r.sourceTime})",
                )
                render()
            }
        } } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun fail(msg: String) {
        progress.visibility = View.GONE
        sub.text = msg
        list.removeAllViews()
        errMsg.text = msg
        val noPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        btnSettings.visibility = if (noPerm) View.VISIBLE else View.GONE
        errBox.visibility = View.VISIBLE
    }

    /** Selected sort = filled gold button; the other = outlined (clear contrast on the dark theme). */
    private fun styleSortButtons() {
        val gold = RideColors.of(this, R.color.brand_gold)
        val dark = RideColors.of(this, R.color.bg)
        fun style(b: MaterialButton, selected: Boolean) {
            b.alpha = 1f
            b.backgroundTintList = ColorStateList.valueOf(if (selected) gold else Color.TRANSPARENT)
            b.setTextColor(if (selected) dark else gold)
            b.strokeColor = ColorStateList.valueOf(gold)
            b.strokeWidth = if (selected) 0 else dp(1)
        }
        style(btnCheap, !byDistance)
        style(btnNear, byDistance)
    }

    private fun render() {
        val r = result ?: return
        progress.visibility = View.GONE
        errBox.visibility = View.GONE
        styleSortButtons()
        list.removeAllViews()
        sortBar.visibility = if (r.withoutPrices) View.GONE else View.VISIBLE   // by distance, the only way there is
        sub.setTextColor(RideColors.of(this, R.color.text_secondary))
        if (r.stations.isEmpty()) { sub.text = getString(R.string.fuel_none, r.radiusKm); return }
        if (r.withoutPrices) {
            sub.setText(R.string.fuel_no_prices)
            r.stations.take(15).forEach { list.addView(card(it, false)) }
            credit(r.credit)
            return
        }
        val now = System.currentTimeMillis()
        val old = FuelStations.olderThanToday(r.sourceTime, now)
        // The day is said whenever it is not today's. Italy publishes every morning the prices of the day before, three
        // days old after a holiday; older than four, something is wrong and it has to be seen.
        val stuck = old != null && now - old > 4 * 24 * 60 * 60_000L
        sub.setTextColor(RideColors.of(this, if (stuck) R.color.brand_gold else R.color.text_secondary))
        sub.text = if (old != null) getString(R.string.fuel_subtitle_day, r.radiusKm, dayAndTime(old))
            else getString(R.string.fuel_subtitle, r.radiusKm, r.sourceTime.substringAfter(' ').substringBeforeLast(':').ifBlank { r.sourceTime })
        val cheapest = r.stations.mapNotNull { it.price }.minOrNull()
        val shown = (if (byDistance) r.stations.sortedBy { it.distanceM } else r.stations).take(15)
        shown.forEach { list.addView(card(it, it.price == cheapest)) }
        credit(r.credit)
    }

    /** Whose data they are, under the list. */
    private fun credit(text: String) {
        if (text.isBlank()) return
        list.addView(TextView(this).apply {
            this.text = text
            textSize = 11f
            setTextColor(RideColors.of(context, R.color.text_secondary))
            setPadding(dp(4), dp(14), dp(4), dp(14))
        })
    }

    /** "9 Dec, 13:12", in the rider's language and the Ministry's time, as the hour alone is. */
    private fun dayAndTime(ms: Long): String {
        val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME
        return DateUtils.formatDateRange(this, java.util.Formatter(StringBuilder(), Locale.getDefault()), ms, ms, flags, FuelStations.SPAIN).toString()
    }

    private fun card(s: FuelStations.Station, cheapest: Boolean): View {
        val gold = RideColors.of(this, R.color.brand_gold)
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            radius = dp(18).toFloat()
            setCardBackgroundColor(RideColors.of(context, R.color.surface))
            setContentPadding(dp(14), dp(12), dp(14), dp(12))
            if (cheapest) { strokeColor = gold; strokeWidth = dp(1) }
            setOnClickListener { navigate(s) }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            val name = s.brand.ifBlank { getString(R.string.fuel_station) }
            text = if (cheapest) "$name  · ${getString(R.string.fuel_cheapest)}" else name
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        col.addView(TextView(this).apply {
            text = listOf(s.address, s.town).filter { it.isNotBlank() }.joinToString(" · ")
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        })
        if (s.hours.isNotBlank()) col.addView(TextView(this).apply {
            text = s.hours
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val away = Parking.distanceText(this, (s.distanceM / 10).toInt() * 10)
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        right.addView(TextView(this).apply {
            text = s.price?.let { String.format(Locale.getDefault(), "%.3f €", it) } ?: away
            textSize = 20f
            setTextColor(gold)
            typeface = ResourcesCompat.getFont(context, R.font.archivo_black)
        })
        if (s.price != null) right.addView(TextView(this).apply {
            text = away
            textSize = 13f
            gravity = Gravity.END
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        })
        row.addView(right)
        card.addView(row)
        return card
    }

    /**
     * With our own map on the bike the station goes straight to it, as any place picked on the phone does. Otherwise
     * ask Waze or Google Maps every time (when both are installed), then start turn-by-turn.
     */
    private fun navigate(s: FuelStations.Station) {
        val name = s.brand.ifBlank { s.address }.ifBlank { s.town }.ifBlank { getString(R.string.fuel_station) }
        if (DestinationFlow.ownMapOnBike) {
            LogBus.log("[FUEL] station → own map")
            DestinationFlow.goPlace(this, MapPlace(name, s.lat, s.lon, subtitle = s.address))
            Toast.makeText(this, "→ $name", Toast.LENGTH_SHORT).show()
            finish()   // back to where the ride is shown: left here, it looked as if nothing had happened
            return
        }
        val go = {
            if (!NavLauncher.navigateLatLon(this, s.lat, s.lon, name) { LogBus.log(it) }) {
                Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show()
            }
        }
        if (NavApps.installed(this, NavApps.GOOGLE_PKG) && NavApps.installed(this, NavApps.WAZE_PKG)) {
            NavApps.choose(this) { go() }
        } else go()
    }

    private fun pill(label: String, onClick: () -> Unit) = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        fun start(ctx: Context) = ctx.startActivity(Intent(ctx, FuelActivity::class.java))
    }
}
