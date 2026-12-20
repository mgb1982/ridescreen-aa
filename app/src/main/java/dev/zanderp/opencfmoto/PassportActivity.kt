// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import com.google.android.material.card.MaterialCardView
import java.util.Date
import java.util.Locale

/**
 * Mountain-pass passport: the passes stamped by saved trips ("N of M" of the catalogue, highest, crossings), sortable,
 * with the date of each stamp. The first time (and after a catalogue update) the older trips are matched in the
 * background while the screen shows its progress.
 */
class PassportActivity : AppCompatActivity() {

    private lateinit var header: TextView
    private lateinit var status: TextView
    private lateinit var sortRow: TextView
    private lateinit var list: LinearLayout
    private var sort = PassSort.DATE
    private var stamps: List<PassStamp> = emptyList()
    private var total = 0
    @Volatile private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val scroll = ScrollView(this).apply { setBackgroundColor(RideColors.of(context, R.color.bg)) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }
        scroll.addView(root)
        root.addView(TextView(this).apply {
            text = getString(R.string.pp_title)
            textSize = 24f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            typeface = ResourcesCompat.getFont(context, R.font.archivo_black)
        })
        header = TextView(this).apply {
            textSize = 14f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, dp(2))
        }
        root.addView(header)
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(RideColors.of(context, R.color.brand_gold))
            setPadding(0, dp(2), 0, dp(2))
        }
        root.addView(status)
        sortRow = TextView(this).apply {
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(10), 0, dp(2))
            isClickable = true
            setOnClickListener {
                sort = PassSort.values()[(sort.ordinal + 1) % PassSort.values().size]
                render()
            }
        }
        root.addView(sortRow)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        root.addView(TextView(this).apply {
            text = getString(R.string.pp_credit)
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(18), 0, 0)
        })
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        if (scanning) return
        scanning = true
        Thread({
            try {
                total = PassPassport.catalog(this)?.rows?.size ?: 0
                stamps = PassPassport.stamps(this)
                val pending = PassPassport.pendingCount(this)
                runOnUiThread { if (!isFinishing && !isDestroyed) render() }
                if (pending > 0) {
                    PassPassport.syncPending(this) { done, all ->
                        if (done % 5 == 0 || done == all) runOnUiThread {
                            if (!isFinishing && !isDestroyed) status.text = getString(R.string.pp_scan, done, all)
                        }
                    }
                    stamps = PassPassport.stamps(this)
                }
                runOnUiThread { if (!isFinishing && !isDestroyed) { status.text = ""; render() } }
            } catch (e: Exception) {
                LogBus.log("[passes] screen failed: ${e.message}")
            } finally {
                scanning = false
            }
        }, "passport").start()
    }

    private fun render() {
        list.removeAllViews()
        if (total == 0) {
            header.text = getString(R.string.pp_unavailable)
            sortRow.text = ""
            return
        }
        val stats = PassLogic.stats(stamps)
        header.text = getString(R.string.pp_header, stats.total, String.format(Locale.getDefault(), "%,d", total))
        sortRow.text = if (stamps.size > 1) getString(R.string.pp_sort, getString(sortLabel())) else ""
        if (stamps.isEmpty()) {
            list.addView(TextView(this).apply {
                text = getString(R.string.pp_empty)
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(18), 0, 0)
            })
            return
        }
        stats.highest?.let { h ->
            val e = h.elevation ?: return@let
            list.addView(info(getString(R.string.pp_highest, h.name, elevation(e))))
        }
        list.addView(info(getString(R.string.pp_crossings, stats.crossings)))
        PassLogic.sorted(stamps, sort).forEach { list.addView(card(it)) }
    }

    private fun sortLabel() = when (sort) {
        PassSort.DATE -> R.string.pp_sort_date
        PassSort.ELEVATION -> R.string.pp_sort_elev
        PassSort.NAME -> R.string.pp_sort_name
    }

    private fun elevation(m: Int) = String.format(Locale.getDefault(), "%,d m", m)

    private fun info(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
    }

    private fun card(s: PassStamp): MaterialCardView {
        val gold = RideColors.of(this, R.color.brand_gold)
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
            radius = dp(18).toFloat()
            setCardBackgroundColor(RideColors.of(context, R.color.surface))
            setContentPadding(dp(14), dp(12), dp(14), dp(12))
            strokeColor = gold
            strokeWidth = dp(1)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(this).apply { text = "⛰️"; textSize = 30f; setPadding(0, 0, dp(14), 0) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = s.name
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        val detail = listOfNotNull(s.elevation?.let { elevation(it) }, s.ref, if (s.count > 1) "×${s.count}" else null).joinToString(" · ")
        if (detail.isNotEmpty()) col.addView(TextView(this).apply {
            text = detail
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        })
        col.addView(TextView(this).apply {
            text = getString(R.string.pp_stamped_on, DateFormat.getMediumDateFormat(context).format(Date(s.firstDate)))
            textSize = 12f
            setTextColor(gold)
            setPadding(0, dp(4), 0, 0)
        })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)
        return card
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        fun start(ctx: Context) = ctx.startActivity(Intent(ctx, PassportActivity::class.java))
    }
}
