// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import java.lang.ref.WeakReference

/** Full-screen 🆘 countdown, over the lock screen. Huge "I'm OK"; small "Send now". */
class CrashAlertActivity : AppCompatActivity() {

    private lateinit var count: TextView
    private lateinit var info: TextView
    private lateinit var okBtn: MaterialButton
    private lateinit var sendBtn: MaterialButton
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (CrashDetector.alarmActive) {
                count.text = CrashDetector.secondsLeft().toString()
                ticker.postDelayed(this, 250)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        current = WeakReference(this)
        val dp = resources.displayMetrics.density
        // Short screens (landscape, or a huge system font): smaller margins, countdown and "I'm OK" so that both
        // buttons always fit; the texts above them live in a ScrollView, the buttons never scroll away.
        val compact = resources.configuration.screenHeightDp < 520
        val padV = ((if (compact) 12 else 48) * dp).toInt()
        val padH = (24 * dp).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(170, 20, 20))
            setPadding(padH, padV, padH, padV)
        }
        // Edge-to-edge: keep the buttons clear of the navigation bar and the status bar.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(padH + b.left, padV + b.top, padH + b.right, padV + b.bottom)
            insets
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        texts.addView(TextView(this).apply {
            text = getString(if (CrashDetector.alarmTest) R.string.crash_alert_title_test else R.string.crash_alert_title)
            textSize = 28f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        count = TextView(this).apply {
            textSize = if (compact) 56f else 96f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        texts.addView(count)
        val callee = CrashDetector.callee(this)
        info = TextView(this).apply {
            text = if (CrashDetector.callOnly) callee?.let { getString(R.string.crash_call_info, it) } ?: getString(R.string.crash_call_none)
                else CrashDetector.contacts(this@CrashAlertActivity).size.let { resources.getQuantityString(R.plurals.crash_alert_info, it, it) }
            textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, 0, 0, ((if (compact) 8 else 24) * dp).toInt())
        }
        texts.addView(info)
        root.addView(android.widget.ScrollView(this).apply {
            isFillViewport = true
            addView(texts, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        okBtn = MaterialButton(this).apply {
            text = getString(R.string.crash_im_ok)
            textSize = if (compact) 22f else 30f
            setTextColor(Color.rgb(170, 20, 20))
            setBackgroundColor(Color.WHITE)
            cornerRadius = (40 * dp).toInt()
            setOnClickListener { CrashDetector.cancelAlarm(this@CrashAlertActivity, "phone") }
        }
        root.addView(okBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ((if (compact) 72 else 120) * dp).toInt()))
        sendBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(if (CrashDetector.callOnly) R.string.crash_call_now else R.string.crash_send_now)
            if (CrashDetector.callOnly && callee == null) visibility = android.view.View.GONE   // nobody to call
            setTextColor(Color.WHITE)
            setOnClickListener { CrashDetector.sendNow(this@CrashAlertActivity) }
        }
        root.addView(sendBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = ((if (compact) 8 else 24) * dp).toInt()
        })
        setContentView(root)
        // Back must not close a running alarm. Android 16 no longer calls onBackPressed(), so this has to be a callback.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (!CrashDetector.alarmActive) finish() }
        })
        if (!CrashDetector.alarmActive) finish()
    }

    override fun onResume() {
        super.onResume()
        ticker.post(tick)
    }

    override fun onPause() {
        ticker.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    private fun renderTest(names: List<String>) {
        renderEnd(resources.getQuantityString(R.plurals.crash_sim_done, names.size, names.size))
        info.text = CrashDetector.messageText(this, RideExtras.lastLocation(this, 10 * 60_000L), followUp = false, test = true)
    }

    /** After the count: what is known of the SMS, updated as the network answers. */
    private fun renderEnd(text: String) {
        ticker.removeCallbacks(tick)
        count.textSize = 26f
        count.text = text
        info.text = ""
        okBtn.textSize = 22f
        okBtn.isEnabled = true
        if (CrashDetector.followUpPending(this)) {
            // A second SMS goes out in 5 minutes: the rider who is fine calls it off here.
            okBtn.text = getString(R.string.crash_fine_button)
            okBtn.setOnClickListener { okBtn.isEnabled = false; CrashDetector.imFine(this) }
            sendBtn.text = getString(R.string.crash_close)
            sendBtn.setOnClickListener { finish() }
        } else {
            sendBtn.visibility = android.view.View.GONE
            okBtn.text = getString(R.string.crash_close)
            okBtn.setOnClickListener { finish() }
        }
    }

    companion object {
        private var current: WeakReference<CrashAlertActivity>? = null
        fun close() { current?.get()?.finish() }
        fun showTest(names: List<String>) { current?.get()?.renderTest(names) }
        fun showStatus(text: String) { current?.get()?.renderEnd(text) }
    }
}
