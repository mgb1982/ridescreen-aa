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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = incoming(intent)
        if (uri == null) { finish(); return }
        val app = applicationContext
        Thread({
            val result = DashPackStore.import(app, uri)
            DashboardMode.packsChanged()
            runOnUiThread { if (!isFinishing) show(result) }
        }, "dash-pack-open").start()
    }

    private fun incoming(i: Intent?): Uri? = when (i?.action) {
        Intent.ACTION_VIEW -> i.data
        Intent.ACTION_SEND ->
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") (i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        else -> null
    }

    private fun show(result: DashPackStore.Result) {
        val b = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.dash_pack_title)
            .setMessage(DashPackUi.resultText(this, result))
            .setOnDismissListener { finish() }
        if (result is DashPackStore.Result.Ok && DashPackUi.availableToday(result.installed)) {
            b.setPositiveButton(R.string.dash_pack_use_now) { _, _ ->
                DashboardMode.setPack(this, result.installed.pack.id)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            b.setNegativeButton(R.string.dash_pack_later, null)
        } else {
            b.setPositiveButton(android.R.string.ok, null)
        }
        b.show()
    }
}
