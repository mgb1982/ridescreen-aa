// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat

/**
 * "Dash" tab (3.2): everything the bike shows, in one place. What it shows (our map, Android Auto or the phone's screen), with
 * which design, how it looks, and what happens when it connects. It was spread over Home, Bike, the map and Settings.
 */
class DashHubActivity : HubActivity() {
    override val tab = NavTab.DASH
    override val titleRes = R.string.tab_dash

    private lateinit var card: LinearLayout
    private lateinit var caption: TextView
    private lateinit var picture: DashPicture
    private lateinit var strip: DashDesignStrip

    override fun groups() = HubEntries.dash(live = dashUp)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val img = ImageView(this).apply {
            id = R.id.dash_card_preview
            setBackgroundColor(0xFF000000.toInt())
            contentDescription = getString(R.string.home_dash_title)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { HubRows.open(this@DashHubActivity, HubItem.DESIGNS) {} }
        }
        val frame = ConstraintLayout(this).apply {
            addView(img, ConstraintLayout.LayoutParams(0, 0).apply {
                startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                dimensionRatio = "800:416"
            })
        }
        caption = TextView(this).apply {
            textSize = 13f
            setTextColor(RideColors.of(this@DashHubActivity, R.color.text_secondary))
            typeface = ResourcesCompat.getFont(this@DashHubActivity, R.font.archivo_regular)
            setPadding(dp(4), dp(10), dp(4), dp(2))
        }
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_ride_card_dash)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(caption)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        picture = DashPicture(this, img, resize = { tall ->
            val lp = img.layoutParams as ConstraintLayout.LayoutParams
            // A portrait dash gets a lower box: at the full width it would fill the whole screen.
            lp.dimensionRatio = if (tall) null else "800:416"
            lp.height = if (tall) dp(260) else 0
            img.layoutParams = lp
        }, onStep = { show() })
        strip = DashDesignStrip(this) { show() }
        strip.view.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
        DashOwnPacks.ensureAsync(this) { if (!isDestroyed) show() }
    }

    override fun above(index: Int): View? = when (index) {
        -1 -> card
        DESIGN -> strip.view
        else -> null
    }

    override fun onResume() {
        super.onResume()
        if (MenuLayout.classic(this)) { HubHooks.openHome(this); finish(); return }   // there is no such tab in the classic menus
        show()
        seen = state()
        card.postDelayed(watch, WATCH_MS)
    }

    /** The bike came or went with the tab open: what it shows, and the entry for the dash, change with it. */
    private var seen = ""
    private val watch = object : Runnable {
        override fun run() {
            val now = state()
            if (now != seen) { seen = now; render(); show() }
            card.postDelayed(this, WATCH_MS)
        }
    }
    private fun state() = "$dashUp|${ConnectionState.phase == Phase.MIRRORING}|${ProjectionHolder.projection != null}|${ConnectMode.load(this)}"

    override fun onPause() {
        card.removeCallbacks(watch)
        strip.stop()
        super.onPause()
    }

    /** The design in use may have changed: here, in the sheet of designs or in the gallery. */
    fun show() {
        picture.refresh()
        strip.refresh()
        val name = picture.name()
        caption.text = "$name · ${getString(R.string.style_swipe)}"
        ViewCompat.setStateDescription(findViewById(R.id.dash_card_preview) ?: return, name)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val DESIGN = 1
        private const val WATCH_MS = 1_500L
        /** Something of ours is on the bike. */
        val dashUp: Boolean get() = AaVideoBridge.pipeline != null || DashOnMap.live
    }
}
