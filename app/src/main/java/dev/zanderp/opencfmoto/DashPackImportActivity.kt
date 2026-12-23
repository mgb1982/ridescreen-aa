// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle

/**
 * Opens a shared or downloaded `.rsdash` (WhatsApp, Telegram, Files…: "Open with" or "Share" ▸ RideScreen AA),
 * imports it and offers to use it. Chat apps rarely know the type, so the filters take zip and octet-stream
 * files and the import itself decides; anything that isn't a design gets a short reason and nothing changes.
 */
class DashPackImportActivity : Activity() {
    /**
     * The import, kept across a rotation ([onRetainNonConfigurationInstance]): the new activity picks it up instead of
     * importing the file again, and the thread only talks to whichever activity is alive when it ends.
     */
    private class Job(val uri: Uri) {
        @Volatile var result: DashPackStore.Result? = null
        @Volatile var running = false
        @Volatile var owner: DashPackImportActivity? = null
    }

    private var job: Job? = null
    private var dialog: AlertDialog? = null

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kept = lastNonConfigurationInstance as? Job
        val j = kept ?: run {
            val uri = incoming(intent)
            if (uri == null) { finish(); return }
            Job(uri)
        }
        job = j
        j.owner = this
        if (kept == null) start(j, replace = false) else showIfReady(j)
    }

    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any? = job

    private fun start(j: Job, replace: Boolean) {
        if (j.running) return
        j.running = true
        j.result = null
        val app = applicationContext
        Thread({
            val result = try {
                DashPackStore.import(app, j.uri, replace)
            } catch (e: OutOfMemoryError) {
                DashPackStore.Result.Failed("not enough memory to read the design")
            } catch (e: Exception) {
                DashPackStore.Result.Failed(e.message ?: e.javaClass.simpleName)
            }
            if (result is DashPackStore.Result.Ok) DashboardMode.packsChanged()
            j.result = result
            j.running = false
            // Whichever activity is alive now (the first one, or the one a rotation made).
            android.os.Handler(android.os.Looper.getMainLooper()).post { j.owner?.showIfReady(j) }
        }, "dash-pack-open").start()
    }

    private fun showIfReady(j: Job) {
        val r = j.result ?: return
        if (j !== job || isFinishing || isDestroyed || dialog?.isShowing == true) return
        show(j, r)
    }

    override fun onDestroy() {
        job?.let { if (it.owner === this) it.owner = null }
        dialog?.setOnDismissListener(null)   // dismissing it for a rotation must not end the screen
        dialog?.dismiss()
        dialog = null
        super.onDestroy()
    }

    private fun incoming(i: Intent?): Uri? = when (i?.action) {
        Intent.ACTION_VIEW -> i.data
        Intent.ACTION_SEND ->
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") (i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        else -> null
    }

    private fun show(j: Job, result: DashPackStore.Result) {
        val b = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.dash_pack_title)
            .setMessage(DashPackUi.resultText(this, result))
            .setOnDismissListener { finish() }
        if (result is DashPackStore.Result.Failed && result.existing != null) {
            // An installed design with this id: nothing was touched; replacing is the rider's call.
            b.setPositiveButton(R.string.dash_pack_replace) { _, _ -> start(j, replace = true) }
            b.setNegativeButton(android.R.string.cancel, null)
            // Replace keeps the screen open for the next answer: don't finish on this dismissal.
            b.setOnDismissListener { if (!j.running) finish() }
        } else if (result is DashPackStore.Result.Ok && DashPackUi.availableToday(result.installed)) {
            b.setPositiveButton(R.string.dash_pack_use_now) { _, _ ->
                DashboardMode.setPack(this, result.installed.pack.id)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            b.setNegativeButton(R.string.dash_pack_later, null)
        } else {
            b.setPositiveButton(android.R.string.ok, null)
        }
        dialog = b.show()
    }
}
