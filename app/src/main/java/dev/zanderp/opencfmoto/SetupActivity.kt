// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import java.io.File

/**
 * One-time guided setup + persistent settings. Shows a live checklist of the prerequisites for
 * Android Auto projection (install, permissions, head-unit mode) and the display/battery options.
 * Each selector reflects the saved choice with a highlighted segment so the current setting is
 * always visible. Status is re-evaluated in [onResume] so returning from a permission prompt or the
 * Play Store re-ticks the steps.
 */
class SetupActivity : AppCompatActivity() {

    private lateinit var step1Title: TextView
    private lateinit var step1Btn: MaterialButton
    private lateinit var step2Title: TextView
    private lateinit var step2Btn: MaterialButton
    private lateinit var qualityDesc: TextView
    private lateinit var fitDesc: TextView
    private lateinit var mirrorOrientDesc: TextView
    private lateinit var powerDesc: TextView
    private lateinit var resDesc: TextView
    private lateinit var dpiDesc: TextView
    private lateinit var themeDesc: TextView
    private lateinit var nonTouchDesc: TextView
    private lateinit var forceTouchDesc: TextView
    private lateinit var profileDesc: TextView
    private lateinit var resumeBtn: MaterialButton

    private val importSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        importSettingsFromUri(uri)
    }

    private val fullBackupSaveLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val result = try {
                contentResolver.openOutputStream(uri)?.use { FullBackup.export(this, it) }
                    ?: FullBackup.Result(false, "Can't write the file")
            } catch (e: Exception) { FullBackup.Result(false, "Backup failed: ${e.message}") }
            runOnUiThread { Toast.makeText(this, result.message, Toast.LENGTH_LONG).show() }
        }.start()
    }

    private val fullBackupRestoreLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        // Off the main thread: the file can be in the cloud.
        FullBackup.inspectAsync(this, uri, alive = { !isFinishing && !isDestroyed }) { (manifest, error) ->
            if (manifest == null) Toast.makeText(this, error, Toast.LENGTH_LONG).show() else askRestore(uri, manifest)
        }
    }

    /** Google Play build with the other copy still installed: bring everything from it, without files in between. */
    private fun addMoveButton() {
        if (!MoveInActivity.possible(this)) return
        val restore = findViewById<MaterialButton>(R.id.full_backup_restore)
        val group = restore.parent as? android.widget.LinearLayout ?: return
        val row = if (group.orientation == android.widget.LinearLayout.HORIZONTAL) group else restore
        val into = row.parent as? android.widget.LinearLayout ?: return
        into.addView(
            MaterialButton(this).apply {
                setText(R.string.move_title); isAllCaps = false
                setOnClickListener { startActivity(Intent(this@SetupActivity, MoveInActivity::class.java)) }
            },
            into.indexOfChild(row) + 1,
            android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun askRestore(uri: Uri, manifest: org.json.JSONObject) {
        val made = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(manifest.optLong("exportedAt")))
        AlertDialog.Builder(this)
            .setTitle(R.string.backup_restore_title)
            .setMessage(getString(R.string.backup_restore_message, made, manifest.optString("appVersion")))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.backup_restore_confirm) { _, _ ->
                val wait = AlertDialog.Builder(this).setMessage(R.string.backup_restoring).setCancelable(false).show()
                Thread {
                    val result = try { FullBackup.restore(this, uri) } catch (e: Exception) { FullBackup.Result(false, "Restore failed: ${e.message}") }
                    runOnUiThread {
                        if (!isDestroyed) runCatching { wait.dismiss() }
                        Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
                        if (result.ok) window.decorView.postDelayed({ FullBackup.restart(this) }, 1_500)
                    }
                }.start()
            }
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)

        // Draw content clear of the status/navigation bars (edge-to-edge is enforced on newer Android).
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.setup_root)) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(v.paddingLeft, b.top, v.paddingRight, b.bottom)
            insets
        }

        step1Title = findViewById(R.id.step1_title)
        step1Btn = findViewById(R.id.step1_btn)
        step2Title = findViewById(R.id.step2_title)
        step2Btn = findViewById(R.id.step2_btn)
        qualityDesc = findViewById(R.id.quality_desc)
        fitDesc = findViewById(R.id.fit_desc)
        mirrorOrientDesc = findViewById(R.id.mirror_orient_desc)
        powerDesc = findViewById(R.id.power_desc)
        resDesc = findViewById(R.id.res_desc)
        dpiDesc = findViewById(R.id.dpi_desc)
        themeDesc = findViewById(R.id.theme_desc)
        // App colours: first row of the display card (the picker is ThemeActivity).
        val appColours = ThemeActivity.entry(this)
        ((findViewById<android.view.ViewGroup>(R.id.card_theme).getChildAt(0)) as? android.widget.LinearLayout)?.addView(appColours, 0)
        // "Screen fit" is about the bike: the app's own colours are in the gear.
        if (SettingsSection.fromKey(intent.getStringExtra(SettingsSection.EXTRA)) == SettingsSection.FIT) appColours.visibility = android.view.View.GONE
        nonTouchDesc = findViewById(R.id.nontouch_desc)
        forceTouchDesc = findViewById(R.id.forcetouch_desc)
        profileDesc = findViewById(R.id.profile_desc)
        resumeBtn = findViewById(R.id.resume_perm_btn)

        step1Btn.setOnClickListener { openAndroidAuto() }
        step2Btn.setOnClickListener { requestMissingPermissions() }
        findViewById<MaterialButton>(R.id.step2_settings_btn).setOnClickListener { openAppSettings() }
        findViewById<MaterialButton>(R.id.step3_btn).setOnClickListener { openAndroidAutoSettings() }

        findViewById<MaterialButton>(R.id.quality_smooth).setOnClickListener { setQuality(VideoQuality.SMOOTH) }
        findViewById<MaterialButton>(R.id.quality_balanced).setOnClickListener { setQuality(VideoQuality.BALANCED) }
        findViewById<MaterialButton>(R.id.quality_sharp).setOnClickListener { setQuality(VideoQuality.SHARP) }
        findViewById<MaterialButton>(R.id.fit_fill).setOnClickListener { setFit(ScreenFit.FILL) }
        findViewById<MaterialButton>(R.id.fit_fit).setOnClickListener { setFit(ScreenFit.FIT) }
        findViewById<MaterialButton>(R.id.fit_stretch).setOnClickListener { setFit(ScreenFit.STRETCH) }
        findViewById<MaterialButton>(R.id.mirror_orient_dash).setOnClickListener {
            setMirrorOrientation(MirrorOrientation.MATCH_DASH)
        }
        findViewById<MaterialButton>(R.id.mirror_orient_follow).setOnClickListener {
            setMirrorOrientation(MirrorOrientation.FOLLOW)
        }
        findViewById<MaterialButton>(R.id.mirror_orient_land).setOnClickListener {
            setMirrorOrientation(MirrorOrientation.LANDSCAPE)
        }
        findViewById<MaterialButton>(R.id.mirror_orient_port).setOnClickListener {
            setMirrorOrientation(MirrorOrientation.PORTRAIT)
        }
        findViewById<MaterialButton>(R.id.power_auto).setOnClickListener { setPower(PowerMode.AUTO) }
        findViewById<MaterialButton>(R.id.power_smooth).setOnClickListener { setPower(PowerMode.SMOOTH) }
        findViewById<MaterialButton>(R.id.power_balanced).setOnClickListener { setPower(PowerMode.BALANCED) }
        findViewById<MaterialButton>(R.id.power_saver).setOnClickListener { setPower(PowerMode.SAVER) }
        findViewById<MaterialButton>(R.id.res_auto).setOnClickListener { setResolution(ResolutionMode.AUTO) }
        findViewById<MaterialButton>(R.id.res_land_sd).setOnClickListener { setResolution(ResolutionMode.LANDSCAPE_SD) }
        findViewById<MaterialButton>(R.id.res_land_hd).setOnClickListener { setResolution(ResolutionMode.LANDSCAPE_HD) }
        findViewById<MaterialButton>(R.id.res_port_sd).setOnClickListener { setResolution(ResolutionMode.PORTRAIT_SD) }
        findViewById<MaterialButton>(R.id.res_port_hd).setOnClickListener { setResolution(ResolutionMode.PORTRAIT_HD) }
        findViewById<MaterialButton>(R.id.dpi_auto).setOnClickListener { setAaDpi(null) }
        findViewById<MaterialButton>(R.id.dpi_160).setOnClickListener { setAaDpi(160) }
        findViewById<MaterialButton>(R.id.dpi_180).setOnClickListener { setAaDpi(180) }
        findViewById<MaterialButton>(R.id.dpi_240).setOnClickListener { setAaDpi(240) }
        findViewById<MaterialButton>(R.id.dpi_320).setOnClickListener { setAaDpi(320) }
        findViewById<MaterialButton>(R.id.btn_bt_trigger).setOnClickListener { pickBtTrigger() }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_wait_for_bike).apply {
            isChecked = AppSettings.waitForBike(this@SetupActivity)
            setOnCheckedChangeListener { _, on ->
                AppSettings.setWaitForBike(this@SetupActivity, on)
                if (!on) BikeWatchService.stop(this@SetupActivity)
            }
        }
        // v2.5 video tuning: each option has its own switch; they take effect on the next connect.
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_tune_heat).apply {
            isChecked = AppSettings.heatCap(this@SetupActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setHeatCap(this@SetupActivity, on) }
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_tune_repeat).apply {
            isChecked = AppSettings.repeatFrame100(this@SetupActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setRepeatFrame100(this@SetupActivity, on) }
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_tune_loss).apply {
            isChecked = AppSettings.lossSplit(this@SetupActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setLossSplit(this@SetupActivity, on) }
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_tune_intra).apply {
            isChecked = AppSettings.intraRefresh(this@SetupActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setIntraRefresh(this@SetupActivity, on) }
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_lock_ends_trip).apply {
            isChecked = AppSettings.lockEndsTrip(this@SetupActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setLockEndsTrip(this@SetupActivity, on) }
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_connect_sound).apply {
            isChecked = ConnectSound.enabled(this@SetupActivity)
            setOnCheckedChangeListener { _, on ->
                ConnectSound.setEnabled(this@SetupActivity, on)
                if (on) ConnectSound.preview(this@SetupActivity)
                findViewById<android.view.View>(R.id.btn_connect_sound_style)?.isEnabled = on
            }
        }
        // Which chime: each choice plays as you pick it.
        findViewById<MaterialButton>(R.id.btn_connect_sound_style).apply {
            fun label() { text = getString(R.string.sound_style_button, getString(ConnectSound.style(this@SetupActivity).labelRes)) }
            label()
            isEnabled = ConnectSound.enabled(this@SetupActivity)
            setOnClickListener {
                val styles = ConnectSound.Style.values()
                var picked = styles.indexOf(ConnectSound.style(this@SetupActivity))
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this@SetupActivity)
                    .setTitle(R.string.sound_style_title)
                    .setSingleChoiceItems(styles.map { getString(it.labelRes) }.toTypedArray(), picked) { _, i ->
                        picked = i
                        ConnectSound.preview(this@SetupActivity, styles[i])
                    }
                    .setPositiveButton(android.R.string.ok) { _, _ -> ConnectSound.setStyle(this@SetupActivity, styles[picked]); label() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        findViewById<MaterialButton>(R.id.theme_auto).setOnClickListener { setMapTheme(MapTheme.AUTO) }
        findViewById<MaterialButton>(R.id.theme_day).setOnClickListener { setMapTheme(MapTheme.DAY) }
        findViewById<MaterialButton>(R.id.theme_night).setOnClickListener { setMapTheme(MapTheme.NIGHT) }
        findViewById<MaterialButton>(R.id.autoconnect_on).setOnClickListener { setAutoConnect(true) }
        findViewById<MaterialButton>(R.id.autoconnect_off).setOnClickListener { setAutoConnect(false) }
        findViewById<MaterialButton>(R.id.recovery_on).setOnClickListener { setAutoRecovery(true) }
        findViewById<MaterialButton>(R.id.recovery_off).setOnClickListener { setAutoRecovery(false) }
        findViewById<MaterialButton>(R.id.btclock_on).setOnClickListener { setBtClock(true) }
        findViewById<MaterialButton>(R.id.btclock_off).setOnClickListener { setBtClock(false) }
        findViewById<MaterialButton>(R.id.clocklab_preset_latest).setOnClickListener {
            setClockLabPreset(ClockLabPreset.LATEST)
        }
        findViewById<MaterialButton>(R.id.clocklab_preset_2012).setOnClickListener {
            setClockLabPreset(ClockLabPreset.V2012)
        }
        findViewById<MaterialButton>(R.id.clocklab_preset_zontes).setOnClickListener {
            setClockLabPreset(ClockLabPreset.ZONTES)
        }
        findViewById<MaterialButton>(R.id.clocklab_preset_phone).setOnClickListener {
            setClockLabPreset(ClockLabPreset.PHONE_SYNC)
        }
        findViewById<MaterialButton>(R.id.clocklab_preset_bt).setOnClickListener {
            setClockLabPreset(ClockLabPreset.BT_LISTEN)
        }
        findViewById<MaterialButton>(R.id.clocklab_query_empty).setOnClickListener {
            // On a 37501 the default is the official app's session, so the empty answer has to be a choice of its own.
            setClockLabQuery(if (lastBikeIsQj()) ClockQueryMode.PLAIN else ClockQueryMode.EMPTY)
        }
        findViewById<MaterialButton>(R.id.clocklab_query_carbit).setOnClickListener {
            setClockLabQuery(ClockQueryMode.CARBIT)
        }
        findViewById<MaterialButton>(R.id.clocklab_query_zontes).setOnClickListener {
            setClockLabQuery(ClockQueryMode.ZONTES)
        }
        findViewById<MaterialButton>(R.id.clocklab_query_standard).setOnClickListener {
            setClockLabQuery(ClockQueryMode.STANDARD)
        }
        findViewById<MaterialButton>(R.id.clocklab_query_none).setOnClickListener {
            setClockLabQuery(ClockQueryMode.NO_ACK)
        }
        findViewById<MaterialButton>(R.id.clocklab_query_official).setOnClickListener {
            setClockLabQuery(ClockQueryMode.OFFICIAL)
        }
        findViewById<MaterialButton>(R.id.clocklab_sync_echo).setOnClickListener {
            setClockLabTimeSync(ClockTimeSyncMode.ECHO)
        }
        findViewById<MaterialButton>(R.id.clocklab_sync_phone).setOnClickListener {
            setClockLabTimeSync(ClockTimeSyncMode.PHONE)
        }
        findViewById<MaterialButton>(R.id.btn_crash_settings).setOnClickListener { CrashSettingsActivity.start(this) }
        findViewById<MaterialButton>(R.id.extras_park_on).setOnClickListener { RideExtras.setParking(this, true); refreshOptions() }
        findViewById<MaterialButton>(R.id.extras_park_off).setOnClickListener { RideExtras.setParking(this, false); refreshOptions() }
        findViewById<MaterialButton>(R.id.extras_rain_on).setOnClickListener { RideExtras.setRain(this, true); refreshOptions() }
        findViewById<MaterialButton>(R.id.extras_rain_off).setOnClickListener { RideExtras.setRain(this, false); refreshOptions() }
        findViewById<MaterialButton>(R.id.extras_turn_on).setOnClickListener {
            TurnHaptics.setEnabled(this, true); refreshOptions()
            Toast.makeText(this, R.string.extras_turns_toast, Toast.LENGTH_LONG).show()
        }
        findViewById<MaterialButton>(R.id.extras_turn_off).setOnClickListener { TurnHaptics.setEnabled(this, false); refreshOptions() }
        findViewById<MaterialButton>(R.id.keepwifi_on).setOnClickListener { setKeepWifi(true) }
        findViewById<MaterialButton>(R.id.keepwifi_off).setOnClickListener { setKeepWifi(false) }
        findViewById<MaterialButton>(R.id.clockresync_smart).setOnClickListener { setClockResync(ClockResyncMode.SMART) }
        findViewById<MaterialButton>(R.id.clockresync_once).setOnClickListener { setClockResync(ClockResyncMode.ONCE) }
        findViewById<MaterialButton>(R.id.clockresync_off).setOnClickListener { setClockResync(ClockResyncMode.OFF) }
        for ((id, ms) in smartThresholdButtons) {
            findViewById<MaterialButton>(id).text = Fmt.grouped(ms.toInt())
            findViewById<MaterialButton>(id).setOnClickListener {
                AppSettings.setSmartThresholdMs(this, ms)
                refreshOptions()
                LogBus.log("→ clock SMART threshold ${ms}ms")
            }
        }
        findViewById<MaterialButton>(R.id.logtrips_on).setOnClickListener { setLogTrips(true) }
        findViewById<MaterialButton>(R.id.logtrips_off).setOnClickListener { setLogTrips(false) }
        findViewById<MaterialButton>(R.id.nontouch_on).setOnClickListener { setForceNonTouch(true) }
        findViewById<MaterialButton>(R.id.nontouch_off).setOnClickListener { setForceNonTouch(false) }
        findViewById<MaterialButton>(R.id.forcetouch_on).setOnClickListener { setForceTouch(true) }
        findViewById<MaterialButton>(R.id.forcetouch_off).setOnClickListener { setForceTouch(false) }
        findViewById<MaterialButton>(R.id.profile_auto).setOnClickListener { setProfileOverride(ProfileOverride.AUTO) }
        findViewById<MaterialButton>(R.id.profile_legacy).setOnClickListener { setProfileOverride(ProfileOverride.LEGACY) }
        findViewById<MaterialButton>(R.id.profile_nk800).setOnClickListener { setProfileOverride(ProfileOverride.NK800) }
        findViewById<MaterialButton>(R.id.profile_800mt).setOnClickListener { setProfileOverride(ProfileOverride.CFDL26_LAND) }
        findViewById<MaterialButton>(R.id.profile_1000mtx).setOnClickListener { setProfileOverride(ProfileOverride.CFDL26_PORT) }
        findViewById<MaterialButton>(R.id.profile_nk_adv).setOnClickListener { setProfileOverride(ProfileOverride.NK_ADV) }
        findViewById<MaterialButton>(R.id.profile_clc450).setOnClickListener { setProfileOverride(ProfileOverride.CLC450) }
        findViewById<MaterialButton>(R.id.btn_screen_margins).setOnClickListener { ScreenMarginsActivity.start(this) }
        findViewById<MaterialButton>(R.id.btn_fit_to_dash).setOnClickListener { ScreenFitActivity.start(this) }
        findViewById<MaterialButton>(R.id.btn_custom_resolution).setOnClickListener { CustomResolutionActivity.start(this) }
        findViewById<MaterialButton>(R.id.transport_auto).setOnClickListener { setTransport(WifiTransport.AUTO) }
        findViewById<MaterialButton>(R.id.transport_ap).setOnClickListener { setTransport(WifiTransport.AP) }
        findViewById<MaterialButton>(R.id.transport_p2p).setOnClickListener { setTransport(WifiTransport.P2P) }
        findViewById<MaterialButton>(R.id.secrets_on).setOnClickListener { setSecrets(true) }
        findViewById<MaterialButton>(R.id.secrets_off).setOnClickListener { setSecrets(false) }
        findViewById<MaterialButton>(R.id.telemetry_on).setOnClickListener { setTelemetry(true) }
        findViewById<MaterialButton>(R.id.telemetry_off).setOnClickListener { setTelemetry(false) }
        findViewById<MaterialButton>(R.id.settings_share).setOnClickListener { shareSettingsJson() }
        findViewById<MaterialButton>(R.id.settings_import).setOnClickListener {
            importSettingsLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        }
        findViewById<MaterialButton>(R.id.full_backup_save).setOnClickListener {
            fullBackupSaveLauncher.launch(FullBackup.suggestedFileName())
        }
        findViewById<MaterialButton>(R.id.full_backup_restore).setOnClickListener {
            fullBackupRestoreLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }
        addMoveButton()
        resumeBtn.setOnClickListener { requestOverlayPermission() }

        findViewById<MaterialButton>(R.id.setup_done_btn).setOnClickListener { finish() }

        wireResets()
        wireWatch()
        applySection()
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_RESTORE, false)) {
            findViewById<MaterialButton>(R.id.full_backup_restore).performClick()
        }
    }

    /**
     * Done and Back both end here; a rotation, Android closing the app or a swipe in Recents do not. Until 3.1 only
     * Done counted: a rider who left with Back got this screen again on every launch, without auto-connect or widget.
     */
    override fun finish() {
        markSeen(this)
        super.finish()
    }

    // ── Settings hub (SettingsHubActivity opens this screen with a `section` extra) ───────────────

    /** Watch (Wear OS) card: guide link. The watch-app updater stays in Help (needs MainActivity's launcher). */
    private fun wireWatch() {
        findViewById<MaterialButton>(R.id.btn_watch_guide).setOnClickListener {
            HelpMenu.openUrl(this, HelpMenu.WATCH_GUIDE_URL)
        }
        findViewById<MaterialButton>(R.id.btn_dvr_probe).setOnClickListener { DvrProbe.show(this) }
    }

    /** Show only the cards of the requested section; no extra = the old full screen. */
    private fun applySection() {
        val section = SettingsSection.fromKey(intent.getStringExtra(SettingsSection.EXTRA))
        val cards = listOf(
            SettingsBlock.START to R.id.card_start,
            SettingsBlock.CONNECTION_OPTIONS to R.id.card_connection,
            SettingsBlock.RESUME to R.id.card_resume,
            SettingsBlock.DISPLAY_MAIN to R.id.card_display,
            SettingsBlock.THEME to R.id.card_theme,
            SettingsBlock.POWER to R.id.card_power,
            SettingsBlock.ROUTE_EXTRAS to R.id.card_route,
            SettingsBlock.WATCH to R.id.card_watch,
            SettingsBlock.PRIVACY to R.id.card_privacy,
            SettingsBlock.ADV_PROFILE to R.id.card_adv_profile,
            SettingsBlock.ADV_LAYOUT to R.id.card_adv_layout,
            SettingsBlock.ADV_VIDEO to R.id.card_video_tuning,
            SettingsBlock.ADV_RESOLUTION to R.id.card_adv_res,
            SettingsBlock.ADV_TOUCH to R.id.card_adv_touch,
            SettingsBlock.ADV_TRANSPORT to R.id.card_adv_transport,
            SettingsBlock.ADV_RECOVERY to R.id.card_adv_recovery,
            SettingsBlock.ADV_CLOCKLAB to R.id.card_adv_clocklab,
            SettingsBlock.ADV_DIAGNOSTICS to R.id.card_adv_diag,
            SettingsBlock.ADV_BIKES to R.id.card_adv_bikes,
        )
        for ((block, id) in cards) {
            findViewById<android.view.View>(id).visibility =
                if (SettingsSections.visible(block, section)) android.view.View.VISIBLE else android.view.View.GONE
        }
        val extras = SettingsSections.extrasFor(section)
        fun part(id: Int, on: Boolean) { findViewById<android.view.View>(id).visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE }
        part(R.id.route_title, extras.size == RideExtra.entries.size)
        part(R.id.route_box_log, RideExtra.LOG in extras)
        part(R.id.btn_crash_settings, extras.size == RideExtra.entries.size)
        part(R.id.route_box_parking, RideExtra.PARKING in extras)
        part(R.id.route_box_rain, RideExtra.RAIN in extras)
        part(R.id.route_box_turns, RideExtra.TURNS in extras)
        // The reset buttons only make sense inside Advanced (or the legacy full screen).
        if (section == null) return
        findViewById<TextView>(R.id.setup_title).setText(section.titleRes)
        findViewById<android.view.View>(R.id.setup_subtitle).visibility = android.view.View.GONE
        findViewById<android.view.View>(R.id.setup_done_btn).visibility = android.view.View.GONE
        findViewById<android.view.View>(R.id.adv_notice).visibility =
            if (section == SettingsSection.ADVANCED || section == SettingsSection.LABS) android.view.View.VISIBLE
            else android.view.View.GONE
    }

    /**
     * "Back to defaults" per Advanced block: uses the same setters as the buttons above, with each
     * pref's own default, so only that block's keys change. Asks first.
     */
    private fun wireResets() {
        fun reset(buttonId: Int, action: () -> Unit) {
            findViewById<MaterialButton>(buttonId).setOnClickListener {
                AlertDialog.Builder(this)
                    .setMessage(R.string.settings_reset_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        action()
                        refreshOptions()
                        toast(getString(R.string.settings_reset_done))
                    }
                    .show()
            }
        }
        reset(R.id.reset_profile) { ProfilePrefs.set(this, ProfileOverride.AUTO) }
        reset(R.id.reset_layout) {
            VideoPrefs.setFit(this, ScreenFit.FILL)
            VideoPrefs.setMirrorOrientation(this, MirrorOrientation.MATCH_DASH)
            ScreenMargins.reset(this)
        }
        reset(R.id.reset_res) {
            VideoPrefs.setResolution(this, ResolutionMode.AUTO)
            VideoPrefs.setDpiOverride(this, null)
        }
        reset(R.id.reset_touch) {
            AppSettings.setForceNonTouch(this, false)
            AppSettings.setForceTouch(this, false)
        }
        reset(R.id.reset_transport) { AppSettings.setTransport(this, WifiTransport.AUTO) }
        reset(R.id.reset_recovery) { AppSettings.setAutoRecovery(this, true) }
        reset(R.id.reset_clocklab) {
            AppSettings.applyClockLabPreset(this, ClockLabPreset.LATEST)
            AppSettings.setKeepWifiAfterDisconnect(this, false)
            AppSettings.setClockResyncMode(this, ClockResyncMode.SMART)
            AppSettings.setSmartThresholdMs(this, ClockLab.DEFAULT_SMART_THRESHOLD_MS)
        }
    }

    /** Write the portable settings JSON and open the system share sheet (Discord, Drive, …). */
    private fun shareSettingsJson() {
        try {
            val json = SettingsBackup.exportJson(this)
            val dir = File(cacheDir, "settings").apply { mkdirs() }
            val file = File(dir, SettingsBackup.suggestedFileName(this))
            file.writeText(json, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val profile = ProfilePrefs.get(this).shortLabel
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_SUBJECT, "RideScreen bike tuning — $profile")
                putExtra(
                    Intent.EXTRA_TEXT,
                    "RideScreen bike tuning ($profile) — profile / resolution / margins / buttons " +
                        "(no passwords, no bike name/SSID).\n" +
                        "Import via Setup → Wi‑Fi & logs → Import…",
                )
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = android.content.ClipData.newUri(contentResolver, file.name, uri)
            }
            startActivity(Intent.createChooser(send, getString(R.string.main_share)))
        } catch (e: Exception) {
            LogBus.log("[SETUP] share settings failed: $e")
            Toast.makeText(this, R.string.setup_share_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun importSettingsFromUri(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            if (text.isNullOrBlank()) {
                Toast.makeText(this, R.string.setup_import_empty, Toast.LENGTH_SHORT).show()
                return
            }
            val onto = BikeMemory.lastBikeName(this) ?: getString(R.string.setup_import_selected_bike)
            AlertDialog.Builder(this)
                .setTitle(R.string.setup_import_title)
                .setMessage(getString(R.string.setup_import_message, onto))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.dashcam_import) { _, _ ->
                    val result = SettingsBackup.importJson(this, text)
                    refreshOptions()
                    Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
                }
                .show()
        } catch (e: Exception) {
            LogBus.log("[SETUP] import settings failed: $e")
            Toast.makeText(this, R.string.setup_import_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun setQuality(q: VideoQuality) {
        VideoPrefs.set(this, q)
        refreshOptions()
        toast(getString(R.string.setup_toast_video_quality, getString(q.labelRes)))
    }

    private fun setFit(f: ScreenFit) {
        VideoPrefs.setFit(this, f)
        refreshOptions()
        toast(getString(R.string.setup_toast_screen_fit, getString(f.labelRes)))
    }

    private fun setMirrorOrientation(m: MirrorOrientation) {
        VideoPrefs.setMirrorOrientation(this, m)
        refreshOptions()
        toast(getString(R.string.setup_toast_mirror_orient, getString(m.labelRes)))
    }

    private fun setPower(m: PowerMode) {
        VideoPrefs.setPower(this, m)
        refreshOptions()
        toast(getString(R.string.setup_toast_power_mode, getString(m.labelRes)))
    }

    private fun setResolution(m: ResolutionMode) {
        VideoPrefs.setResolution(this, m)
        refreshOptions()
        toast(getString(R.string.setup_toast_resolution, getString(m.labelRes)))
    }

    private fun setAaDpi(dpi: Int?) {
        VideoPrefs.setDpiOverride(this, dpi)
        refreshOptions()
        toast(
            if (dpi == null) getString(R.string.setup_aa_dpi_auto)
            else getString(R.string.setup_aa_dpi) + ": $dpi",
        )
    }

    private fun pickBtTrigger() {
        val bonded = BluetoothHelper.bondedDevices(this)
        val labels = mutableListOf(getString(R.string.setup_bt_trigger_none))
        val macs = mutableListOf<String?>(null)
        val names = mutableListOf<String?>(null)
        for ((mac, name) in bonded) {
            labels.add("$name ($mac)")
            macs.add(mac)
            names.add(name)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.setup_bt_trigger_pick)
            .setItems(labels.toTypedArray()) { _, which ->
                AppSettings.setBtTrigger(this, macs[which], names[which])
                AppSettings.setBtTriggerChosen(this)   // a deliberate "none" is respected (no auto-adopt)
                refreshOptions()
                val toast = if (macs[which] == null) getString(R.string.setup_bt_trigger_none)
                else getString(R.string.setup_bt_trigger_set, names[which])
                Toast.makeText(this, toast, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Map day/night applies live (no reconnect needed) — push it to any running AA session. */
    private fun setMapTheme(theme: MapTheme) {
        NightPrefs.setTheme(this, theme)
        AaVideoBridge.nightSink?.invoke(NightPrefs.isNightNow(this))
        refreshOptions()
        Toast.makeText(this, getString(R.string.setup_toast_map_theme, getString(theme.labelRes)), Toast.LENGTH_SHORT).show()
    }

    private fun setAutoConnect(on: Boolean) {
        AppSettings.setAutoConnect(this, on)
        refreshOptions()
        sayOnOff(R.string.setup_auto_connect_on_launch, on)
    }

    private fun setAutoRecovery(on: Boolean) {
        AppSettings.setAutoRecovery(this, on)
        refreshOptions()
        sayOnOff(R.string.setup_auto_recovery_watchdog, on)
    }

    private fun setBtClock(on: Boolean) {
        AppSettings.setBluetoothClockSync(this, on)
        refreshOptions()
        sayOnOff(R.string.setup_clock_lab_bt, on)
    }

    private fun setClockLabPreset(preset: ClockLabPreset) {
        AppSettings.applyClockLabPreset(this, preset)
        refreshOptions()
        Toast.makeText(this, "Clock lab: ${preset.name}", Toast.LENGTH_SHORT).show()
    }

    /** The last bike connected has the dash 37501, whose default is [ClockQueryMode.OFFICIAL]. */
    private fun lastBikeIsQj(): Boolean = PxcHandshake.isQj(BikeMemory.lastQr(this)?.modelId)

    private fun setClockLabQuery(mode: ClockQueryMode) {
        AppSettings.setClockLabQuery(this, mode)
        refreshOptions()
        Toast.makeText(this, "QUERY_TIME: ${mode.id}", Toast.LENGTH_SHORT).show()
        if (mode == ClockQueryMode.STANDARD) {
            Toast.makeText(
                this,
                R.string.setup_clock_standard_warning,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun setClockLabTimeSync(mode: ClockTimeSyncMode) {
        AppSettings.setClockLabTimeSync(this, mode)
        refreshOptions()
        Toast.makeText(this, "TIME_SYNC: ${mode.id}", Toast.LENGTH_SHORT).show()
    }

    private fun setKeepWifi(on: Boolean) {
        AppSettings.setKeepWifiAfterDisconnect(this, on)
        refreshOptions()
        sayOnOff(R.string.setup_keep_wifi, on)
    }

    private val smartThresholdButtons = listOf(
        R.id.clockthr_1950 to 1_950L, R.id.clockthr_2100 to 2_100L,
        R.id.clockthr_2200 to 2_200L, R.id.clockthr_2450 to 2_450L,
    )

    private fun setClockResync(mode: ClockResyncMode) {
        AppSettings.setClockResyncMode(this, mode)
        refreshOptions()
        LogBus.log("→ clock resync ${mode.id}")
        Toast.makeText(this, "Clock resync: ${mode.id}", Toast.LENGTH_SHORT).show()
    }

    private fun setLogTrips(on: Boolean) {
        AppSettings.setLogTrips(this, on)
        refreshOptions()
        sayOnOff(R.string.setup_log_trips_automatically, on)
    }

    private fun setForceNonTouch(on: Boolean) {
        AppSettings.setForceNonTouch(this, on)
        refreshOptions()
        toast(onOff(R.string.setup_disable_touchscreen, on))
    }

    private fun setForceTouch(on: Boolean) {
        AppSettings.setForceTouch(this, on)
        refreshOptions()
        toast(onOff(R.string.setup_force_touchscreen, on))
    }

    private fun setProfileOverride(ov: ProfileOverride) {
        ProfilePrefs.set(this, ov)
        refreshOptions()
        toast("${getString(R.string.setup_bike_profile)}: ${ov.shortLabel}")
    }

    private fun setTransport(t: WifiTransport) {
        AppSettings.setTransport(this, t)
        refreshOptions()
        val name = when (t) {
            WifiTransport.AUTO -> R.string.controls_auto
            WifiTransport.AP -> R.string.setup_ap
            WifiTransport.P2P -> R.string.setup_p2p
        }
        toast(getString(R.string.setup_toast_transport, getString(name)))
    }

    private fun setSecrets(on: Boolean) {
        AppSettings.setIncludeSecretsInLogs(this, on)
        refreshOptions()
        Toast.makeText(
            this,
            if (on) R.string.setup_secrets_on else R.string.setup_secrets_off,
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun setTelemetry(on: Boolean) {
        AppSettings.setAnonymousTelemetry(this, on)
        refreshOptions()
        if (on) AnonymousTelemetry.onAppStart(this)
        Toast.makeText(
            this,
            if (on) getString(R.string.setup_anonymous_telemetry_on)
            else getString(R.string.setup_anonymous_telemetry_off),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun toast(msg: String) =
        Toast.makeText(this, getString(R.string.setup_next_connect, msg), Toast.LENGTH_SHORT).show()

    /** "Auto-connect on launch: on", with the name the setting has on this screen. */
    private fun onOff(setting: Int, on: Boolean): String =
        getString(if (on) R.string.setup_option_on else R.string.setup_option_off, getString(setting))

    private fun sayOnOff(setting: Int, on: Boolean) =
        Toast.makeText(this, onOff(setting, on), Toast.LENGTH_SHORT).show()

    /** Update every selector's description + highlight the active segment. */
    private fun refreshOptions() {
        val quality = VideoPrefs.get(this)
        val fit = VideoPrefs.fit(this)
        val mirrorOrient = VideoPrefs.mirrorOrientation(this)
        val power = VideoPrefs.power(this)
        val res = VideoPrefs.resolution(this)
        val theme = NightPrefs.theme(this)
        qualityDesc.text = getString(quality.labelRes)
        fitDesc.text = getString(fit.labelRes)
        mirrorOrientDesc.text = getString(R.string.setup_mirror_orientation_desc) +
            "\n" + getString(mirrorOrient.labelRes)
        powerDesc.text = getString(power.labelRes)
        resDesc.text = getString(res.labelRes)
        val dpi = VideoPrefs.dpiOverride(this)
        dpiDesc.text = if (dpi == null) getString(R.string.setup_aa_dpi_desc)
        else getString(R.string.setup_aa_dpi) + ": $dpi"
        val trigName = AppSettings.btTriggerName(this)
        findViewById<MaterialButton>(R.id.btn_bt_trigger).text =
            if (trigName != null) getString(R.string.setup_bt_trigger_set, trigName)
            else getString(R.string.setup_bt_trigger_none)
        themeDesc.text = getString(theme.labelRes)
        nonTouchDesc.text = if (AppSettings.forceNonTouch(this))
            getString(R.string.setup_nontouch_on_desc)
        else
            getString(R.string.setup_off_use_the_bike_profile_touch_dashes_stay_touch)
        forceTouchDesc.text = if (AppSettings.forceTouch(this))
            getString(R.string.setup_forcetouch_on_desc)
        else
            getString(R.string.setup_off_use_the_bike_profile_1000_mt_x_stays_focus_k)
        val pov = ProfilePrefs.get(this)
        profileDesc.text = "${pov.shortLabel} — ${getString(pov.detailRes)}"

        highlight(quality,
            R.id.quality_smooth to VideoQuality.SMOOTH,
            R.id.quality_balanced to VideoQuality.BALANCED,
            R.id.quality_sharp to VideoQuality.SHARP)
        highlight(fit,
            R.id.fit_fill to ScreenFit.FILL,
            R.id.fit_fit to ScreenFit.FIT,
            R.id.fit_stretch to ScreenFit.STRETCH)
        highlight(mirrorOrient,
            R.id.mirror_orient_dash to MirrorOrientation.MATCH_DASH,
            R.id.mirror_orient_follow to MirrorOrientation.FOLLOW,
            R.id.mirror_orient_land to MirrorOrientation.LANDSCAPE,
            R.id.mirror_orient_port to MirrorOrientation.PORTRAIT)
        highlight(power,
            R.id.power_auto to PowerMode.AUTO,
            R.id.power_smooth to PowerMode.SMOOTH,
            R.id.power_balanced to PowerMode.BALANCED,
            R.id.power_saver to PowerMode.SAVER)
        highlight(res,
            R.id.res_auto to ResolutionMode.AUTO,
            R.id.res_land_sd to ResolutionMode.LANDSCAPE_SD,
            R.id.res_land_hd to ResolutionMode.LANDSCAPE_HD,
            R.id.res_port_sd to ResolutionMode.PORTRAIT_SD,
            R.id.res_port_hd to ResolutionMode.PORTRAIT_HD)
        highlight<Int?>(
            dpi,
            R.id.dpi_auto to null,
            R.id.dpi_160 to 160,
            R.id.dpi_180 to 180,
            R.id.dpi_240 to 240,
            R.id.dpi_320 to 320,
        )
        highlight(theme,
            R.id.theme_auto to MapTheme.AUTO,
            R.id.theme_day to MapTheme.DAY,
            R.id.theme_night to MapTheme.NIGHT)

        highlight(AppSettings.autoConnect(this),
            R.id.autoconnect_on to true,
            R.id.autoconnect_off to false)
        highlight(AppSettings.autoRecovery(this),
            R.id.recovery_on to true,
            R.id.recovery_off to false)
        highlight(AppSettings.bluetoothClockSync(this),
            R.id.btclock_on to true,
            R.id.btclock_off to false)
        highlight(AppSettings.clockLabQuery(this).let {
            if (it == ClockQueryMode.PLAIN) ClockQueryMode.EMPTY
            else if (it == ClockQueryMode.EMPTY && lastBikeIsQj()) ClockQueryMode.OFFICIAL
            else it
        },
            R.id.clocklab_query_empty to ClockQueryMode.EMPTY,
            R.id.clocklab_query_carbit to ClockQueryMode.CARBIT,
            R.id.clocklab_query_zontes to ClockQueryMode.ZONTES,
            R.id.clocklab_query_standard to ClockQueryMode.STANDARD,
            R.id.clocklab_query_none to ClockQueryMode.NO_ACK,
            R.id.clocklab_query_official to ClockQueryMode.OFFICIAL)
        highlight(AppSettings.clockLabTimeSync(this),
            R.id.clocklab_sync_echo to ClockTimeSyncMode.ECHO,
            R.id.clocklab_sync_phone to ClockTimeSyncMode.PHONE)
        highlight(ClockLab.matchingPreset(),
            R.id.clocklab_preset_latest to ClockLabPreset.LATEST,
            R.id.clocklab_preset_2012 to ClockLabPreset.V2012,
            R.id.clocklab_preset_zontes to ClockLabPreset.ZONTES,
            R.id.clocklab_preset_phone to ClockLabPreset.PHONE_SYNC,
            R.id.clocklab_preset_bt to ClockLabPreset.BT_LISTEN)
        highlight(RideExtras.parking(this), R.id.extras_park_on to true, R.id.extras_park_off to false)
        highlight(RideExtras.rain(this), R.id.extras_rain_on to true, R.id.extras_rain_off to false)
        highlight(TurnHaptics.enabled, R.id.extras_turn_on to true, R.id.extras_turn_off to false)
        highlight(AppSettings.keepWifiAfterDisconnect(this),
            R.id.keepwifi_on to true,
            R.id.keepwifi_off to false)
        highlight(AppSettings.clockResyncMode(this),
            R.id.clockresync_smart to ClockResyncMode.SMART,
            R.id.clockresync_once to ClockResyncMode.ONCE,
            R.id.clockresync_off to ClockResyncMode.OFF)
        highlight(AppSettings.smartThresholdMs(this), *smartThresholdButtons.map { it.first to it.second }.toTypedArray())
        highlight(AppSettings.logTrips(this),
            R.id.logtrips_on to true,
            R.id.logtrips_off to false)
        highlight(AppSettings.forceNonTouch(this),
            R.id.nontouch_on to true,
            R.id.nontouch_off to false)
        highlight(AppSettings.forceTouch(this),
            R.id.forcetouch_on to true,
            R.id.forcetouch_off to false)
        highlight(ProfilePrefs.get(this),
            R.id.profile_auto to ProfileOverride.AUTO,
            R.id.profile_legacy to ProfileOverride.LEGACY,
            R.id.profile_nk800 to ProfileOverride.NK800,
            R.id.profile_800mt to ProfileOverride.CFDL26_LAND,
            R.id.profile_1000mtx to ProfileOverride.CFDL26_PORT,
            R.id.profile_nk_adv to ProfileOverride.NK_ADV,
            R.id.profile_clc450 to ProfileOverride.CLC450)
        val transport = AppSettings.transport(this)
        highlight(transport,
            R.id.transport_auto to WifiTransport.AUTO,
            R.id.transport_ap to WifiTransport.AP,
            R.id.transport_p2p to WifiTransport.P2P)
        val secrets = AppSettings.includeSecretsInLogs(this)
        findViewById<android.widget.TextView>(R.id.secrets_desc).text =
            if (secrets) getString(R.string.setup_secrets_on_desc)
            else getString(R.string.setup_off_passwords_and_serials_are_redacted_recommend)
        highlight(secrets, R.id.secrets_on to true, R.id.secrets_off to false)
        val telemetry = AppSettings.anonymousTelemetry(this)
        findViewById<android.widget.TextView>(R.id.telemetry_desc).text =
            getString(R.string.setup_anonymous_telemetry_desc)
        findViewById<android.widget.TextView>(R.id.telemetry_id).text =
            getString(R.string.setup_anonymous_id, AnonymousTelemetry.anonUuidForDisplay(this))
        highlight(telemetry, R.id.telemetry_on to true, R.id.telemetry_off to false)
    }

    /** Paint the segment matching [selected] in brand color; the rest stay neutral tonal. */
    private fun <T> highlight(selected: T, vararg pairs: Pair<Int, T>) {
        val onColor = RideColors.of(this, R.color.brand_orange)
        val onText = RideColors.of(this, R.color.on_brand)
        val offColor = RideColors.of(this, R.color.surface_high)
        val offText = ContextCompat.getColor(this, R.color.text_primary)
        for ((id, value) in pairs) {
            val btn = findViewById<MaterialButton>(id)
            val on = value == selected
            btn.backgroundTintList = ColorStateList.valueOf(if (on) onColor else offColor)
            btn.setTextColor(if (on) onText else offText)
            btn.fitWords()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        refreshOptions()
    }

    private fun refresh() {
        val aaOk = SetupHelper.isAndroidAutoInstalled(this)
        // A phone that cannot have Android Auto: the map takes its place, with nothing to install or to set up in Android Auto.
        val onlyMap = SetupHelper.onlyTheMap(this)
        for (id in intArrayOf(R.id.step1_btn, R.id.step3_title, R.id.step3_desc, R.id.step3_desc_17_4, R.id.step3_btn)) {
            findViewById<android.view.View>(id).visibility = if (onlyMap) android.view.View.GONE else android.view.View.VISIBLE
        }
        if (onlyMap) findViewById<android.view.View>(R.id.setup_subtitle).visibility = android.view.View.GONE   // it is about Android Auto
        step1Title.text = if (onlyMap) tick(true) + " 1. " + getString(R.string.connect_mode_map)
            else tick(aaOk) + " " + getString(R.string.setup_1_android_auto)
        step1Btn.text = if (aaOk) getString(R.string.setup_open_android_auto) else getString(R.string.setup_install_android_auto)
        // Not a dead end on a phone that cannot have it: the RideScreen map needs none of this.
        findViewById<TextView>(R.id.step1_desc).text = if (onlyMap) getString(R.string.setup_only_map)
            else getString(R.string.setup_android_auto_runs_maps_waze_opencfmoto_relays_it) +
                if (aaOk) "" else "\n" + getString(R.string.dep_map_hint)

        val permsOk = SetupHelper.permissionsGranted(this)
        step2Title.text = tick(permsOk) + " " + getString(R.string.setup_2_permissions)
        step2Btn.text = if (permsOk) getString(R.string.setup_all_granted) else getString(R.string.setup_grant_permissions)
        step2Btn.isEnabled = !permsOk

        val resumeOk = SetupHelper.canAutoResume(this)
        resumeBtn.text = if (resumeOk) getString(R.string.setup_seamless_resume_enabled)
            else getString(R.string.setup_enable_seamless_resume)
        resumeBtn.isEnabled = !resumeOk
    }

    /** Deep-link to the "Display over other apps" screen for this app (overlay = seamless auto-resume). */
    private fun requestOverlayPermission() {
        if (SetupHelper.canAutoResume(this)) return
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.fromParts("package", packageName, null)))
            Toast.makeText(this, getString(R.string.setup_overlay_for_seamless_resume),
                Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.setup_overlay_permission_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun tick(ok: Boolean): String = if (ok) "\u2713" else "\u2022"

    private fun requestMissingPermissions() {
        val missing = SetupHelper.missingPermissions(this)
        if (missing.isEmpty()) { refresh(); return }
        fun ask(perms: List<String>) { if (perms.isNotEmpty()) ActivityCompat.requestPermissions(this, perms.toTypedArray(), REQ_PERMS) }
        // "Not now" is about the location: the others are still asked for.
        LocationWhy.before(this, later = { ask(missing - Manifest.permission.ACCESS_FINE_LOCATION) }) { ask(missing) }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
        // If anything is still missing after the prompt, the user likely hit "Don't allow" — point
        // them at the system settings where it can still be granted.
        if (!SetupHelper.permissionsGranted(this)) {
            Toast.makeText(this,
                getString(R.string.setup_some_permissions_still_off),
                Toast.LENGTH_LONG).show()
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)))
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.main_settings_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAndroidAuto() {
        if (SetupHelper.isAndroidAutoInstalled(this)) {
            openAndroidAutoSettings()
            return
        }
        val market = Intent(Intent.ACTION_VIEW,
            Uri.parse("market://details?id=${SetupHelper.GEARHEAD_PACKAGE}"))
        try {
            startActivity(market)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=${SetupHelper.GEARHEAD_PACKAGE}")))
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.setup_play_store_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openAndroidAutoSettings() {
        try {
            startActivity(Intent("android.settings.ANDROID_AUTO_SETTINGS")
                .setPackage(SetupHelper.GEARHEAD_PACKAGE))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_MAIN).setClassName(
                    SetupHelper.GEARHEAD_PACKAGE,
                    "com.google.android.projection.gearhead.companion.settings.DefaultSettingsActivity"))
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.setup_android_auto_settings_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        /** Opens straight in the file picker of "Restore backup" (see [OtherCopy]). */
        const val EXTRA_RESTORE = "restore_backup"
        private const val REQ_PERMS = 42
        private const val PREFS = "opencfmoto_bike"
        private const val KEY_SEEN = "setup_seen"

        fun hasSeen(ctx: android.content.Context): Boolean =
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_SEEN, false)

        fun markSeen(ctx: android.content.Context) {
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SEEN, true).apply()
        }

        fun start(ctx: android.content.Context) {
            ctx.startActivity(Intent(ctx, SetupActivity::class.java))
        }
    }
}
