// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

/** Launches "Lift-off" ([LiftOff]) and shows it on the phone too: whole screen when the phone lies on its side. */
class LiftOffActivity : AppCompatActivity() {
    private lateinit var stage: FrameLayout
    private lateinit var film: LiftOffView
    private lateinit var still: TextView
    private lateinit var go: MaterialButton
    private lateinit var where: TextView
    private lateinit var rest: LinearLayout
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(color(R.color.bg)) }
        stage = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        film = LiftOffView(this)
        still = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 30f; setTextColor(0xFFFFC861.toInt())
            typeface = ResourcesCompat.getFont(context, R.font.archivo_black)
        }
        stage.addView(film, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        stage.addView(still, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        page.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))

        rest = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(28)) }
        rest.addView(TextView(this).apply {
            setText(R.string.lo_title); textSize = 24f; setTextColor(color(R.color.text_primary)); typeface = ResourcesCompat.getFont(context, R.font.archivo_black)
            ViewCompat.setAccessibilityHeading(this, true)
        })
        rest.addView(body().apply { setText(R.string.lo_about) })
        where = body(); rest.addView(where)
        go = MaterialButton(this).apply { textSize = 18f; minHeight = dp(60); setOnClickListener { tapped() } }
        rest.addView(go, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12); bottomMargin = dp(8) })
        rest.addView(switch(R.string.lo_sound, LiftOff.soundOn(this)) { LiftOff.setSound(this, it) })
        rest.addView(switch(R.string.lo_voice, LiftOff.voiceOn(this)) { LiftOff.setVoice(this, it) })
        rest.addView(switch(R.string.lo_auto, LiftOff.autoOn(this)) { LiftOff.setAuto(this, it) })
        scroll = ScrollView(this).apply { addView(rest) }
        page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(page)
        ViewCompat.setOnApplyWindowInsetsListener(page) { v, insets ->
            val s = insets.getInsets(SafeInsets.BARS); v.setPadding(s.left, s.top, s.right, s.bottom); insets
        }
        arrange()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) { super.onConfigurationChanged(newConfig); arrange() }
    override fun onResume() { super.onResume(); LiftOff.onChange = { paint() }; paint(); place() }
    /** Where the phone is, asked for if nobody else has lately; then the film gets going. */
    private fun place() {
        LiftOff.warm(this)
        if (RideExtras.lastLocation(this, 60_000L) != null) return
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val lm = getSystemService(LOCATION_SERVICE) as? android.location.LocationManager ?: return
        for (p in listOf(android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.GPS_PROVIDER)) try {
            if (lm.isProviderEnabled(p)) LocationManagerCompat.getCurrentLocation(lm, p, null as android.os.CancellationSignal?, ContextCompat.getMainExecutor(this)) { l ->
                if (l != null && !isFinishing && !isDestroyed) LiftOff.warm(this)
            }
        } catch (_: Exception) {}
    }

    override fun onPause() { LiftOff.onChange = null; super.onPause() }
    override fun onDestroy() {
        // Only for the phone's own screen: on the dash it goes on without this one.
        if (isFinishing && !onDash()) LiftOff.stop("closed")
        if (isFinishing) LiftOff.cool()
        super.onDestroy()
    }

    private fun onDash() = DashOnMap.live || AaVideoBridge.pipeline != null

    /** The film with the shape of the dash: across the top, or the whole screen lying down. */
    private fun arrange() {
        val (w, h) = DashboardMode.previewSize(this)
        val wide = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        scroll.visibility = if (wide) View.GONE else View.VISIBLE
        val lp = stage.layoutParams as LinearLayout.LayoutParams
        if (wide) { lp.height = 0; lp.weight = 1f } else {
            lp.weight = 0f
            lp.height = minOf(resources.displayMetrics.widthPixels * h / w, resources.displayMetrics.heightPixels * 55 / 100)
        }
        stage.layoutParams = lp
        stage.post {
            val k = minOf(stage.width / w.toFloat(), stage.height / h.toFloat())
            film.layoutParams = FrameLayout.LayoutParams((w * k).toInt(), (h * k).toInt(), Gravity.CENTER)
        }
        stage.setOnClickListener { if (LiftOff.state == LiftOff.State.IDLE) tapped() }
    }

    private fun tapped() {
        if (LiftOff.state != LiftOff.State.IDLE) { LiftOff.stop("stopped"); return }
        val why = when (LiftOff.launch(this)) {
            LiftOff.Answer.MOVING -> R.string.lo_moving
            LiftOff.Answer.NO_PLACE -> R.string.lo_no_place
            else -> return
        }
        Toast.makeText(this, why, Toast.LENGTH_LONG).show()
    }

    private fun paint() {
        val s = LiftOff.state
        go.setText(if (s == LiftOff.State.IDLE) R.string.lo_go else R.string.lo_stop)
        still.visibility = if (s == LiftOff.State.PLAYING) View.GONE else View.VISIBLE
        still.text = if (s == LiftOff.State.PREPARING) getString(R.string.lo_wait, LiftOff.percent) else getString(R.string.lo_title)
        where.setText(if (onDash()) R.string.lo_on_dash else R.string.lo_phone_only)
        film.visibility = if (s == LiftOff.State.PLAYING) View.VISIBLE else View.INVISIBLE
        film.invalidate()
    }

    private fun switch(text: Int, on: Boolean, change: (Boolean) -> Unit) = MaterialSwitch(this).apply {
        setText(text); textSize = 16f; setTextColor(color(R.color.text_primary)); minHeight = dp(56); isChecked = on
        setOnCheckedChangeListener { _, v -> change(v) }
    }
    private fun body() = TextView(this).apply { textSize = 15f; setTextColor(color(R.color.text_secondary)); setPadding(0, dp(8), 0, dp(4)) }
    private fun color(id: Int) = RideColors.of(this, id)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
