// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat

/**
 * Hook the lead sets from MainActivity (`HubHooks.stopEverything = { stopEverything() }`): the same Stop as
 * the main button. Needed by "Import camera clips" while the bike is projecting.
 */
object HubHooks {
    @Volatile var stopEverything: (() -> Unit)? = null
    /** Settings ▸ Help asked for the Help menu: MainActivity (which owns its callbacks) shows it on resume. */
    @Volatile var helpPending: Boolean = false
    /** The entry of the Help menu that the search found (its title): done on resume. 0: none. */
    @Volatile var helpItem: Int = 0
    /** Cuadro asked for Mirror: MainActivity starts it (same screen-capture flow) on resume. */
    @Volatile var mirrorPending: Boolean = false
    /** Bike ▸ Where it is parked: what can be done with the spot kept (or, with none, the photo that keeps it). */
    @Volatile var parkedPending: Boolean = false

    /** Brings Home to the front so it can act on a pending request. */
    fun openHome(ctx: android.content.Context) {
        ctx.startActivity(
            android.content.Intent(ctx, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
    }
}

/** Shared shell of the Dash, Trips and Bike tabs: a title, a scrolling list, the bottom bar. What it lists is in [HubEntries]. */
abstract class HubActivity : AppCompatActivity() {
    protected abstract val tab: NavTab
    protected abstract val titleRes: Int
    internal abstract fun groups(): List<HubGroup>
    /** Above the entries of the group at [index] (-1: above them all), under its heading. */
    protected open fun above(index: Int): View? = null

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(RideColors.of(this@HubActivity, R.color.bg))
        }
        val scroll = ScrollView(this).apply { isFillViewport = false }
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(LayoutInflater.from(this).inflate(R.layout.include_bottom_nav, root, false))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        BottomNav.bind(this, tab)   // the menus may have been changed in the gear
        render()
    }

    protected fun render() {
        list.removeAllViews()
        list.addView(HubViews.head(this, titleRes))
        above(-1)?.let { list.addView(it) }
        val classic = MenuLayout.classic(this)
        groups().forEachIndexed { i, g ->
            if (g.title != 0) list.addView(HubViews.title(this, g.title))
            above(i)?.let { list.addView(it) }
            if (classic) for (slot in g.slots) list.addView(HubViews.card(this, slot) { render() })
            else list.addView(HubViews.group(this, g.slots) { render() })
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
