package dev.zanderp.opencfmoto

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

internal object HeartRateStore {
    private const val PREF = "wear_heart_rate"
    private const val MAX_AGE = 20_000L
    fun receive(ctx: Context, payload: String) {
        val p = payload.split(';')
        val bpm = p.getOrNull(0)?.toIntOrNull()?.takeIf { it in 30..240 } ?: return
        val at = System.currentTimeMillis()   // this phone's clock: the watch's may be off by more than the 20 s allowed
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putInt("bpm", bpm).putLong("at", at).apply()
    }
    /** Last heart rate from the watch if it is under 20 s old, else null. */
    fun latest(ctx: Context): Int? {
        val p = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val bpm = p.getInt("bpm", 0); val at = p.getLong("at", 0L)
        val age = System.currentTimeMillis() - at
        return if (bpm > 0 && age in -2_000L until MAX_AGE) bpm else null
    }
    fun show(ctx: Context) {
        val view = TextView(ctx).apply { textSize = 24f; setPadding(48, 24, 48, 8) }
        val dialog = AlertDialog.Builder(ctx).setTitle(R.string.help_heart_rate).setView(view).setPositiveButton(android.R.string.ok, null).create()
        val handler = Handler(Looper.getMainLooper())
        val tick = object : Runnable {
            override fun run() {
                val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                val bpm = p.getInt("bpm", 0); val at = p.getLong("at", 0L)
                view.text = if (bpm > 0 && System.currentTimeMillis() - at < MAX_AGE) "$bpm BPM\n\n${ctx.getString(R.string.heart_rate_live)}" else ctx.getString(R.string.heart_rate_waiting)
                if (dialog.isShowing) handler.postDelayed(this, 1000)
            }
        }
        dialog.setOnDismissListener { handler.removeCallbacks(tick) }
        dialog.show(); handler.post(tick)
    }
}
