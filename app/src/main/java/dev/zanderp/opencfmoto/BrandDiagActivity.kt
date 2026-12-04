// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * «Diagnóstico de marca»: pantalla para un tester con moto. No proyecta nada por defecto; registra
 * (ver [BrandDiag]) y permite lanzar el intento SDL.
 */
class BrandDiagActivity : Activity() {

    private var brand: BrandDiag.Brand? = null
    private var model: YamahaDiag.Model = YamahaDiag.Model.OTHER
    private var year: Int? = null
    private var running = false
    private lateinit var hint: TextView
    private lateinit var modelBtn: Button
    private lateinit var yearBtn: Button
    private lateinit var projectBtn: Button
    private lateinit var linkboxBtn: Button
    private lateinit var toggle: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val title = TextView(this).apply {
            text = getString(R.string.brand_diag_title); textSize = 18f
            setTypeface(null, Typeface.BOLD); setPadding(dp(16), dp(12), dp(16), dp(4))
        }
        val intro = TextView(this).apply {
            text = getString(R.string.brand_diag_intro); textSize = 14f
            setPadding(dp(16), 0, dp(16), dp(8))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(title); addView(intro)
        }
        for (b in BrandDiag.Brand.values()) {
            val btn = Button(this).apply {
                text = b.label; isAllCaps = false; setOnClickListener { select(b) }
            }
            content.addView(btn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        modelBtn = Button(this).apply {
            text = getString(R.string.brand_diag_model) + ": " + modelSummary()
            isAllCaps = false; visibility = View.GONE
            setOnClickListener { pickModel() }
        }
        content.addView(modelBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        yearBtn = Button(this).apply {
            text = getString(R.string.brand_diag_year) + ": " + (year?.toString() ?: "—")
            isAllCaps = false; visibility = View.GONE
            setOnClickListener { pickYear() }
        }
        content.addView(yearBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        projectBtn = Button(this).apply {
            text = getString(R.string.brand_diag_project); isAllCaps = false; visibility = View.GONE
            setOnClickListener { tryProject() }
        }
        content.addView(projectBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        linkboxBtn = Button(this).apply {
            text = getString(R.string.brand_diag_linkbox); isAllCaps = false; visibility = View.GONE
            setOnClickListener {
                Toast.makeText(this@BrandDiagActivity, R.string.brand_diag_running, Toast.LENGTH_LONG).show()
                LinkBoxAuto.connect(this@BrandDiagActivity) { LogBus.log(it) }
            }
        }
        content.addView(linkboxBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        hint = TextView(this).apply {
            textSize = 14f; setPadding(dp(16), dp(12), dp(16), dp(4)); visibility = View.GONE
        }
        content.addView(hint)

        toggle = Button(this).apply {
            text = getString(R.string.brand_diag_start); isAllCaps = false; visibility = View.GONE
            setOnClickListener {
                if (running) {
                    BrandDiag.stop(); running = false
                    text = getString(R.string.brand_diag_start)
                    Toast.makeText(this@BrandDiagActivity, R.string.brand_diag_stopped, Toast.LENGTH_LONG).show()
                } else {
                    val b = brand ?: return@setOnClickListener
                    BrandDiag.start(applicationContext, b, profileFor(b)) { LogBus.log(it) }
                    running = true
                    text = getString(R.string.brand_diag_stop)
                    Toast.makeText(this@BrandDiagActivity, R.string.brand_diag_running, Toast.LENGTH_LONG).show()
                }
            }
        }
        content.addView(toggle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this).apply { addView(content) }
        setContentView(scroll)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val top = if (android.os.Build.VERSION.SDK_INT >= 30)
                insets.getInsets(android.view.WindowInsets.Type.systemBars()).top
            else
                @Suppress("DEPRECATION") insets.systemWindowInsetTop
            v.setPadding(0, top, 0, 0); insets
        }
        scroll.requestApplyInsets()
    }

    private fun profileFor(b: BrandDiag.Brand): YamahaDiag.Profile? =
        if (b == BrandDiag.Brand.YAMAHA_OTHER) YamahaDiag.Profile(model, year) else null

    private fun modelSummary() = model.label + (year?.let { " ($it)" } ?: "")

    private fun pickModel() {
        val models = YamahaDiag.Model.values()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.brand_diag_model)
            .setItems(models.map { it.label }.toTypedArray()) { _, i -> model = models[i]; modelBtn.text = getString(R.string.brand_diag_model) + ": " + modelSummary() }
            .show()
    }

    private fun pickYear() {
        val years = (2020..2026).toList()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.brand_diag_year)
            .setItems(years.map { it.toString() }.toTypedArray()) { _, i ->
                year = years[i]
                yearBtn.text = getString(R.string.brand_diag_year) + ": " + years[i]
            }
            .show()
    }

    private fun select(b: BrandDiag.Brand) {
        brand = b
        hint.text = when (b) {
            BrandDiag.Brand.BMW -> getString(R.string.brand_diag_hint_bmw)
            BrandDiag.Brand.YAMAHA_LINKBOX -> getString(R.string.brand_diag_hint_linkbox)
            BrandDiag.Brand.YAMAHA_YCONNECT -> getString(R.string.brand_diag_hint_yconnect)
            BrandDiag.Brand.YAMAHA_OTHER -> getString(R.string.brand_diag_hint_other)
        }
        hint.visibility = View.VISIBLE
        modelBtn.visibility = if (b == BrandDiag.Brand.YAMAHA_OTHER) View.VISIBLE else View.GONE
        yearBtn.visibility = if (b == BrandDiag.Brand.YAMAHA_OTHER) View.VISIBLE else View.GONE
        projectBtn.visibility = View.VISIBLE
        linkboxBtn.visibility = View.VISIBLE
        toggle.visibility = View.VISIBLE
    }

    private fun tryProject() {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        val info = wm?.connectionInfo
        val onWifi = info != null && info.ipAddress != 0
        val gw = wm?.dhcpInfo?.gateway ?: 0
        val gateway = if (gw != 0) java.net.InetAddress.getByAddress(
            byteArrayOf((gw and 0xff).toByte(), (gw shr 8 and 0xff).toByte(), (gw shr 16 and 0xff).toByte(), (gw shr 24 and 0xff).toByte()),
        ).hostAddress ?: "" else ""
        if (YamahaDiag.mayConnectSdl(onWifi, gateway)) {
            SdlProjection.connectTcp(applicationContext, gateway, 12345) { LogBus.log(it) }
            Toast.makeText(this, getString(R.string.brand_diag_projecting, gateway), Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, R.string.brand_diag_not_on_bike_wifi, Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (running) BrandDiag.stop()
    }
}
