// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.SmsManager
import androidx.core.content.ContextCompat

/**
 * What really happened with each contact's SMS (pure, JVM-tested). Handing a message to Android says nothing: without
 * coverage it never leaves. A contact counts as sent only when the network took every part; a failed one is tried
 * again, up to [maxTries] times.
 */
internal class CrashSmsBatch(val names: List<String>, private val maxTries: Int = RETRY_MS.size + 1) {
    enum class Next { NOTHING, RETRY, SETTLED }
    private enum class State { WAITING, SENT, FAILED }

    private val state = Array(names.size) { State.WAITING }
    private val tries = IntArray(names.size)
    private val left = IntArray(names.size)
    private var troubled = false

    /** A try for contact [i] in [parts] parts starts; returns its number, to match the answers with it. */
    fun begin(i: Int, parts: Int): Int { left[i] = parts; return ++tries[i] }

    /** The network's answer for one part of try [n]. Answers of an older try are ignored. */
    fun part(i: Int, n: Int, ok: Boolean): Next {
        if (n != tries[i] || state[i] != State.WAITING || left[i] <= 0) return Next.NOTHING
        if (ok) {
            if (--left[i] > 0) return Next.NOTHING
            state[i] = State.SENT
            return Next.SETTLED
        }
        troubled = true
        left[i] = 0
        if (tries[i] < maxTries) return Next.RETRY
        state[i] = State.FAILED
        return Next.SETTLED
    }

    /** No answer at all for try [n]: not confirmed. It is not sent again (it may have left), nor counted as sent. */
    fun silent(i: Int, n: Int): Next {
        if (n != tries[i] || state[i] != State.WAITING || left[i] <= 0) return Next.NOTHING
        state[i] = State.FAILED
        return Next.SETTLED
    }

    val sent: List<String> get() = names.filterIndexed { i, _ -> state[i] == State.SENT }
    val failed: List<String> get() = names.filterIndexed { i, _ -> state[i] == State.FAILED }
    val waiting: List<String> get() = names.filterIndexed { i, _ -> state[i] == State.WAITING }
    val done: Boolean get() = state.none { it == State.WAITING }
    /** Something has already failed and is being tried again. */
    val retrying: Boolean get() = troubled && !done

    companion object {
        /** Waits before each new try: a tunnel or a dead spot can last minutes. */
        val RETRY_MS = longArrayOf(10_000L, 30_000L, 60_000L, 120_000L)
        const val SILENT_MS = 90_000L
    }
}

/** Sends the crash SMS and follows every part until the network answers. Main thread only. */
internal class CrashSmsSender(private val app: Context, contacts: List<CrashDetector.Contact>, private val text: String, private val onChange: (CrashSmsBatch) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val numbers = contacts.map { it.number }
    private val batch = CrashSmsBatch(contacts.map { it.name.ifBlank { it.number } })
    private val action = "${app.packageName}.CRASH_SMS.${serial++}"
    private var closed = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val who = i.getIntExtra("i", -1)
            if (who !in numbers.indices) return
            val ok = resultCode == Activity.RESULT_OK
            if (!ok) LogBus.log("[CRASH] SMS part to contact ${who + 1} did not leave (code $resultCode)")
            after(who, batch.part(who, i.getIntExtra("n", 0), ok))
        }
    }

    fun start() {
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        numbers.indices.forEach { send(it, 0) }
    }

    private fun send(i: Int, tried: Int) {
        val sms: SmsManager = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = try { sms.divideMessage(text) } catch (e: Exception) { arrayListOf(text) }
        val n = batch.begin(i, parts.size)
        try {
            val intents = ArrayList(parts.indices.map { p ->
                // One request code per part: equal PendingIntents would be merged into one.
                PendingIntent.getBroadcast(
                    app, i * 10_000 + n * 100 + p,
                    Intent(action).setPackage(app.packageName).putExtra("i", i).putExtra("n", n),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            })
            sms.sendMultipartTextMessage(numbers[i], null, parts, intents, null)
            main.postDelayed({ after(i, batch.silent(i, n)) }, CrashSmsBatch.SILENT_MS)
        } catch (e: Exception) {
            LogBus.log("[CRASH] SMS to contact ${i + 1} refused: ${e.javaClass.simpleName}")
            after(i, batch.part(i, n, false))
        }
        if (tried == 0) onChange(batch)
    }

    private fun after(i: Int, next: CrashSmsBatch.Next) {
        if (closed || next == CrashSmsBatch.Next.NOTHING) return
        if (next == CrashSmsBatch.Next.RETRY) {
            val t = tries.merge(i, 1, Int::plus)!!
            main.postDelayed({ if (!closed) send(i, t) }, CrashSmsBatch.RETRY_MS[(t - 1).coerceAtMost(CrashSmsBatch.RETRY_MS.size - 1)])
        }
        if (batch.done) {
            closed = true
            try { app.unregisterReceiver(receiver) } catch (_: Exception) {}
            LogBus.log("[CRASH] SMS confirmed by the network for ${batch.sent.size} of ${numbers.size} contact(s)")
        }
        onChange(batch)
    }

    private val tries = HashMap<Int, Int>()

    private companion object { var serial = 0 }
}
