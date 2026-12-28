// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import com.google.android.material.materialswitch.MaterialSwitch

/** What the bike says of itself ([BikeBox]): first what has been checked against its dash, then what is still being checked. */
class BikeDataActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { fill(); main.postDelayed(this, 1_000) } }
    private val rows = LinkedHashMap<Int, TextView>()
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val scroll = ScrollView(this).apply { setBackgroundColor(color(R.color.bg)) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(28)) }
        scroll.addView(root)
        root.addView(TextView(this).apply {
            setText(R.string.bike_data_title); textSize = 24f; setTextColor(color(R.color.text_primary))
            typeface = ResourcesCompat.getFont(context, R.font.archivo_black)
        })
        status = body(); root.addView(status)
        SURE.forEach { root.addView(row(it)) }
        root.addView(heading(R.string.bike_data_checking))
        root.addView(body().apply { setText(R.string.bike_data_checking_note) })
        CHECKING.forEach { root.addView(row(it)) }
        root.addView(heading(R.string.bike_data_listen))
        root.addView(MaterialSwitch(this).apply {
            setText(R.string.bike_data_listen_desc); textSize = 14f; setTextColor(color(R.color.text_primary)); minHeight = dp(56)
            isChecked = AppSettings.obdListen(context)
            setOnCheckedChangeListener { _, on -> AppSettings.setObdListen(context, on); LogBus.log("[OBD] revs and speed by listening: ${if (on) "on" else "off"} from the next connection") }
        })
        root.addView(body().apply { setText(R.string.bike_data_note) })
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val s = insets.getInsets(SafeInsets.BARS); v.setPadding(s.left, s.top, s.right, s.bottom); insets
        }
    }

    override fun onResume() { super.onResume(); tick.run() }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }

    private fun fill() {
        val box = BikeBox.latest
        val v = BikeBox.now()?.let { if (Fmt.imperial(this)) it.inMiles() else it }
        fun distance(d: Double?, digits: Int = 0) = d?.let { Fmt.decimal(it, digits) + " " + Fmt.distanceUnit(this) }
        fun put(label: Int, text: String?) { rows.getValue(label).text = text ?: "—" }
        fun tyre(bar: Double?, c: Double?) = bar?.let { b -> getString(R.string.bike_data_bar, b) + (c?.let { " · " + getString(R.string.bike_data_degrees, Math.round(it).toInt()) } ?: "") }
        put(R.string.bike_data_front, tyre(v?.frontBar, v?.frontC))
        put(R.string.bike_data_rear, tyre(v?.rearBar, v?.rearC))
        put(R.string.bike_data_fuel, v?.fuelPct?.let { getString(R.string.bike_data_percent, it.toInt()) })
        put(R.string.bike_data_range, distance(v?.rangeKm))
        put(R.string.bike_data_odo, distance(v?.odoKm))
        put(R.string.bike_data_trip, distance(v?.tripKm, 1))
        fun degrees(v: Double?) = v?.let { getString(R.string.bike_data_degrees, Math.round(it).toInt()) }
        fun use(v: Double?) = v?.let { getString(R.string.bike_data_l100, it) }
        put(R.string.bike_data_service, distance(v?.serviceKm))
        put(R.string.bike_data_engine_min, v?.engineMin?.let { getString(R.string.bike_data_min, it) })
        put(R.string.bike_data_engine_hours, v?.engineHours?.let { getString(R.string.bike_data_hours, it) })
        put(R.string.bike_data_live, use(v?.liveL100))
        put(R.string.bike_data_ride, use(v?.rideL100))
        put(R.string.bike_data_avg, use(v?.avgL100))
        put(R.string.bike_data_wheels, v?.wheelA?.let { a -> Fmt.speed(this, a) + " · " + (v.wheelB?.let { Fmt.speed(this, it) } ?: "—") })
        put(R.string.bike_data_coolant, v?.coolantC?.let { getString(R.string.bike_data_degrees1, it) })
        put(R.string.bike_data_engine_c, degrees(v?.engineC))
        put(R.string.bike_data_air, degrees(v?.moduleC))
        put(R.string.bike_data_volt, v?.volt?.let { getString(R.string.bike_data_volts, it) })
        put(R.string.bike_data_map, v?.mapKpa?.let { getString(R.string.bike_data_kpa, it) })
        val at = box.atMs(BikeBox.TYRES)
        status.text = when {
            AppSettings.obdLiveAdapter(this) == null -> getString(R.string.bike_data_no_adapter)
            at != null -> getString(R.string.bike_data_age, (SystemClock.elapsedRealtime() - at) / 1000)
            !ObdLive.running() -> getString(R.string.bike_data_not_reading)
            else -> getString(R.string.bike_data_waiting)
        }
    }

    private fun heading(text: Int) = TextView(this).apply {
        setText(text); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(color(R.color.text_primary)); setPadding(0, dp(24), 0, 0)
        ViewCompat.setAccessibilityHeading(this, true)
    }
    private fun row(label: Int): View {
        val value = TextView(this).apply { textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(color(R.color.text_primary)); gravity = Gravity.END; setPadding(dp(12), 0, 0, 0) }
        rows[label] = value
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56)
            addView(TextView(context).apply { setText(label); textSize = 16f; setTextColor(color(R.color.text_primary)) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(value)
        }
    }
    private fun body() = TextView(this).apply { textSize = 14f; setTextColor(color(R.color.text_secondary)); setPadding(0, dp(8), 0, dp(4)) }
    private fun color(id: Int) = RideColors.of(this, id)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        val SURE = listOf(
            R.string.bike_data_front, R.string.bike_data_rear, R.string.bike_data_fuel, R.string.bike_data_range, R.string.bike_data_odo, R.string.bike_data_trip,
            R.string.bike_data_engine_min, R.string.bike_data_coolant,
        )
        val CHECKING = listOf(
            R.string.bike_data_service, R.string.bike_data_engine_hours, R.string.bike_data_avg, R.string.bike_data_live, R.string.bike_data_ride, R.string.bike_data_wheels,
            R.string.bike_data_engine_c, R.string.bike_data_air, R.string.bike_data_volt, R.string.bike_data_map,
        )
    }
}
