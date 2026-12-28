// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.ui.Modifier
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Box
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay
import androidx.core.app.NotificationCompat
import java.lang.ref.WeakReference

/**
 * 🆘 Crash alarm on the watch: strong vibration + a full-screen "I'm OK" that cancels it on the phone.
 * Driven by the phone's /ocm/crash messages ("start:<s>", "stop", "sending", "sent", "failed"; from a phone app without SMS, "calling", "nocall").
 * "I'm OK" is asked for again until the phone answers: the message can get lost, and saying "cancelled" while the
 * phone goes on counting would send the SMS all the same.
 */
object CrashAlert {
    const val PATH = "/ocm/crash"
    private const val CHANNEL = "crash_alert"
    private const val NOTIF_ID = 4502

    @Volatile var endsAt = 0L
        private set
    @Volatile var state = "idle"   // idle | counting | cancelling | unconfirmed | sending | sent | failed | calling | nocall
        private set
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var askedAt = 0L
    private const val ASK_EVERY_MS = 2_000L
    private const val UNCONFIRMED_AFTER_MS = 10_000L
    private const val GIVE_UP_AFTER_MS = 5 * 60_000L
    /** The phone's last word can get lost too: the buzzing must not go on for ever. */
    private const val SILENT_AFTER_MS = 30_000L

    fun onMessage(ctx: Context, text: String) {
        when {
            text.startsWith("start:") -> {
                val s = text.substringAfter(':').toIntOrNull() ?: 60
                endsAt = SystemClock.elapsedRealtime() + s * 1000L
                state = "counting"
                vibrate(ctx, true)
                notifyAlarm(ctx)
                val app = ctx.applicationContext
                val mine = endsAt
                main.postDelayed({ if (state == "counting" && endsAt == mine) end(app, "unconfirmed") }, s * 1000L + SILENT_AFTER_MS)
            }
            // These come with a "stop" for older watch apps: here their text stays until the rider closes it.
            text == "stop" -> if (state != "failed" && state != "calling" && state != "nocall") end(ctx, "idle")
            text == "sending" || text == "sent" || text == "failed" || text == "calling" || text == "nocall" -> end(ctx, text)
        }
    }

    private fun end(ctx: Context, s: String) {
        state = s
        vibrate(ctx, false)
        dismiss(ctx)
        CrashActivity.refresh()
    }

    fun imOk(ctx: Context) {
        val app = ctx.applicationContext
        end(app, "cancelling")
        askedAt = SystemClock.elapsedRealtime()
        main.removeCallbacksAndMessages(null)
        ask(app)
    }

    private fun ask(app: Context) {
        if (state != "cancelling" && state != "unconfirmed") return   // the phone has answered
        val waited = SystemClock.elapsedRealtime() - askedAt
        if (waited >= GIVE_UP_AFTER_MS) return
        if (state == "cancelling" && waited >= UNCONFIRMED_AFTER_MS) { state = "unconfirmed"; CrashActivity.refresh() }
        PhoneLink.send(app, PATH, "ok")
        main.postDelayed({ ask(app) }, ASK_EVERY_MS)
    }

    /** The rider closes the last text. */
    fun close() { if (state != "counting" && state != "cancelling") state = "idle" }

    private fun vibrator(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)

    private fun vibrate(ctx: Context, on: Boolean) {
        try {
            val v = vibrator(ctx) ?: return
            if (on) v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 300), 0)) else v.cancel()
        } catch (_: Exception) {}
    }

    private fun notifyAlarm(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.crash_title), NotificationManager.IMPORTANCE_HIGH))
        }
        val open = PendingIntent.getActivity(
            ctx, 7, Intent(ctx, CrashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_moto)
            .setContentTitle(ctx.getString(R.string.crash_title))
            .setContentText(ctx.getString(R.string.crash_im_ok))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setFullScreenIntent(open, true)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try { nm.notify(NOTIF_ID, n) } catch (_: Exception) {}
        try { ctx.startActivity(Intent(ctx, CrashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    private fun dismiss(ctx: Context) {
        try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID) } catch (_: Exception) {}
    }
}

class CrashActivity : ComponentActivity() {
    private var secs by mutableIntStateOf(0)
    private var shown by mutableStateOf("counting")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        current = WeakReference(this)
        sync()
        setContent {
            WatchTheme {
                // Re-read the alarm state four times a second while the screen is in front.
                LaunchedEffect(Unit) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        while (true) { sync(); delay(250) }
                    }
                }
                CrashScreen()
            }
        }
    }

    override fun onDestroy() { if (current?.get() === this) current = null; super.onDestroy() }

    @Composable
    private fun CrashScreen() {
        val red = Color(170, 20, 20)
        Box(Modifier.fillMaxSize().background(red)) { AppScaffold {
            ScreenScaffold { _ ->
                // The scaffold paints its own black over the red behind it.
                Box(Modifier.fillMaxSize().background(red)) {
                val counting = shown == "counting"
                // The text ends where the button starts: in several languages it used to cover "ask for help".
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 26.dp).padding(top = 24.dp, bottom = if (counting) 94.dp else 60.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (counting) Text(
                        stringResource(R.string.crash_title), color = Color.White, fontSize = 16.sp,
                        textAlign = TextAlign.Center, fontWeight = FontWeight.Bold,
                    )
                    val text = when (shown) {
                        "cancelling" -> R.string.crash_cancelling
                        "unconfirmed" -> R.string.crash_unconfirmed
                        "sending" -> R.string.crash_sending
                        "sent" -> R.string.crash_sent
                        "failed" -> R.string.crash_failed
                        "calling" -> R.string.crash_calling
                        "nocall" -> R.string.crash_no_call
                        else -> null
                    }
                    if (text != null) {
                        Text(
                            stringResource(text), color = Color.White, fontSize = 16.sp,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        Num(secs.toString(), 44, Color.White)
                    }
                }
                EdgeButton(
                    onClick = {
                        // The screen stays until the phone confirms: only then is it cancelled.
                        if (CrashAlert.state == "counting") CrashAlert.imOk(this@CrashActivity)
                        else { CrashAlert.close(); finish() }
                    },
                    enabled = shown != "cancelling",
                    modifier = Modifier.align(Alignment.BottomCenter),
                    buttonSize = if (counting) EdgeButtonSize.Large else EdgeButtonSize.Small,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = red),
                ) {
                    val label = stringResource(if (counting) R.string.crash_im_ok else R.string.crash_close)
                    // "MIR GEHT ES GUT" was cut to "MIR GEHT…": the long ones take two lines.
                    Text(
                        label, fontSize = if (counting && label.length > 11) 16.sp else 18.sp, fontWeight = FontWeight.Bold,
                        maxLines = if (counting) 2 else 1, textAlign = TextAlign.Center,
                    )
                }
                }
            }
        } }
    }

    private fun sync() {
        when (CrashAlert.state) {
            "idle" -> { finish(); return }
            "counting" -> secs = ((CrashAlert.endsAt - SystemClock.elapsedRealtime()) / 1000L).coerceAtLeast(0).toInt()
        }
        shown = CrashAlert.state
    }

    companion object {
        private var current: WeakReference<CrashActivity>? = null
        fun refresh() { current?.get()?.let { a -> a.runOnUiThread { a.sync() } } }
    }
}
