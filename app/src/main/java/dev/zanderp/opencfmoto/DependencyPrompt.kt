// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Lists what RideScreen AA needs and offers Install / Grant / Settings actions.
 *
 * Kept deliberately light on launch: we must not block auto-connect or reconnect just because
 * Camera isn't granted (only needed to scan a new QR). Wi‑Fi-off is handled by [WifiGate], not here.
 */
object DependencyPrompt {

    private const val REQ_PERMS = 91
    @Volatile private var shownThisProcess = false

    data class Issue(
        val id: String,
        val title: String,
        val detail: String,
        val required: Boolean,
        val action: Action,
    )

    enum class Action {
        INSTALL_ANDROID_AUTO,
        INSTALL_PLAY_SERVICES,
        GRANT_PERMISSIONS,
        ENABLE_WIFI,
        OPEN_OVERLAY,
        OPEN_SETUP,
    }

    /**
     * What stands between the rider and Connect / Scan. Google's two apps are only asked for when what is about to start
     * is Android Auto ([needsAndroidAuto]; by default, what Connect is set to show). The RideScreen map runs without them:
     * a phone sold with no Google services at all could neither scan the dash nor connect, whatever it had chosen.
     */
    fun audit(
        ctx: android.content.Context,
        forScan: Boolean = false,
        needsAndroidAuto: Boolean = ConnectMode.load(ctx) == ConnectMode.ANDROID_AUTO,
    ): List<Issue> = buildList {
        val apps = GoogleApps.missing(
            needsAndroidAuto, SetupHelper.isAndroidAutoInstalled(ctx), SetupHelper.isPlayServicesPresent(ctx),
        )
        if (Action.INSTALL_ANDROID_AUTO in apps) {
            add(
                Issue(
                    id = "aa",
                    title = ctx.getString(R.string.dep_aa_title),
                    detail = ctx.getString(R.string.dep_aa_detail),
                    required = true,
                    action = Action.INSTALL_ANDROID_AUTO,
                ),
            )
        }
        if (Action.INSTALL_PLAY_SERVICES in apps) {
            add(
                Issue(
                    id = "gms",
                    title = ctx.getString(R.string.dep_gms_title),
                    detail = ctx.getString(R.string.dep_gms_detail),
                    required = true,
                    action = Action.INSTALL_PLAY_SERVICES,
                ),
            )
        }
        val missingPerms = SetupHelper.missingConnectPermissions(ctx).toMutableList()
        if (forScan || !BikeMemory.hasSaved(ctx)) {
            missingPerms += SetupHelper.missingScanPermissions(ctx)
        }
        val missing = missingPerms.distinct()
        if (missing.isNotEmpty()) {
            add(
                Issue(
                    id = "perms",
                    title = ctx.getString(R.string.dep_perms_title),
                    detail = ctx.getString(R.string.dep_perms_detail, missing.joinToString(", ") { permLabel(ctx, it) }),
                    required = true,
                    action = Action.GRANT_PERMISSIONS,
                ),
            )
        }
        // Wi‑Fi is advisory here only — [WifiGate] already prompts when Connect actually runs.
        if (!WifiGate.isWifiEnabled(ctx)) {
            add(
                Issue(
                    id = "wifi",
                    title = ctx.getString(R.string.dep_wifi_title),
                    detail = ctx.getString(R.string.dep_wifi_detail),
                    required = false,
                    action = Action.ENABLE_WIFI,
                ),
            )
        }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            add(
                Issue(
                    id = "mic",
                    title = ctx.getString(R.string.dep_mic_title),
                    detail = ctx.getString(R.string.dep_mic_detail),
                    required = false,
                    action = Action.GRANT_PERMISSIONS,
                ),
            )
        }
        if (!SetupHelper.canAutoResume(ctx)) {
            add(
                Issue(
                    id = "overlay",
                    title = ctx.getString(R.string.dep_overlay_title),
                    detail = ctx.getString(R.string.dep_overlay_detail),
                    required = false,
                    action = Action.OPEN_OVERLAY,
                ),
            )
        }
    }

    fun requiredMissing(
        ctx: android.content.Context,
        forScan: Boolean = false,
        needsAndroidAuto: Boolean = ConnectMode.load(ctx) == ConnectMode.ANDROID_AUTO,
    ): List<Issue> = audit(ctx, forScan, needsAndroidAuto).filter { it.required }

    /**
     * Soft launch hint — only for hard blockers (AA / Play services), and never while a connect
     * is already starting. Permissions are handled on Connect / Scan so we don't race auto-connect.
     * [onUseMap]: the rider picked the RideScreen map instead of installing them.
     */
    fun showOnLaunchIfNeeded(activity: Activity, onUseMap: () -> Unit): Boolean {
        if (shownThisProcess) return false
        if (ConnectionState.phase.busy) return false
        val missing = requiredMissing(activity, forScan = false).filter {
            it.action == Action.INSTALL_ANDROID_AUTO || it.action == Action.INSTALL_PLAY_SERVICES
        }
        if (missing.isEmpty()) return false
        show(activity, missing, alsoOptional = false, onUseMap = onUseMap)
        return true
    }

    /**
     * Block Connect / Scan when something truly required is missing. Whoever starts the app's own map passes
     * [needsAndroidAuto] = false. [onUseMap]: the rider picked the RideScreen map instead of installing Android Auto.
     */
    fun showForConnect(
        activity: Activity,
        forScan: Boolean = false,
        needsAndroidAuto: Boolean = ConnectMode.load(activity) == ConnectMode.ANDROID_AUTO,
        onUseMap: (() -> Unit)? = null,
    ): Boolean {
        val missing = requiredMissing(activity, forScan, needsAndroidAuto)
        if (missing.isEmpty()) return false
        show(activity, missing, alsoOptional = false, onUseMap = onUseMap)
        return true
    }

    private fun show(activity: Activity, required: List<Issue>, alsoOptional: Boolean, onUseMap: (() -> Unit)?) {
        shownThisProcess = true   // Connect tapped in the first two seconds: the launch hint came on top, saying the same
        val actions = required.map { it.action }
        // Android Auto (or what it needs) is missing: the app's own map is the way out that needs no installing.
        val useMap = onUseMap?.takeIf { GoogleApps.mapIsAnOption(actions) }
        val store = SetupHelper.hasPlayStore(activity)
        val optional = if (alsoOptional) {
            audit(activity).filter { !it.required }
        } else {
            emptyList()
        }
        val body = buildString {
            append(activity.getString(R.string.dep_header)).append("\n")
            for (issue in required) {
                append("\n• ").append(issue.title)
                append("\n  ").append(issue.detail)
            }
            if (useMap != null) append("\n\n").append(activity.getString(R.string.dep_map_hint))
            if (optional.isNotEmpty()) {
                append("\n\n").append(activity.getString(R.string.dep_recommended))
                for (issue in optional) {
                    append("\n• ").append(issue.title)
                    append("\n  ").append(issue.detail)
                }
            }
        }
        val primary = required.firstOrNull() ?: optional.firstOrNull()
        val positiveLabel = when (primary?.action) {
            Action.INSTALL_ANDROID_AUTO -> activity.getString(R.string.dep_btn_install_aa)
            Action.INSTALL_PLAY_SERVICES -> activity.getString(R.string.dep_btn_install_gms)
            Action.GRANT_PERMISSIONS -> activity.getString(R.string.dep_btn_grant)
            Action.ENABLE_WIFI -> activity.getString(R.string.dep_btn_wifi)
            Action.OPEN_OVERLAY -> activity.getString(R.string.dep_btn_overlay)
            Action.OPEN_SETUP, null -> activity.getString(R.string.dep_btn_open_setup)
        }
        try {
            val dialog = AlertDialog.Builder(activity)
                .setTitle(R.string.dep_dialog_title)
                .setMessage(body)
                .setNegativeButton(R.string.dep_btn_later, null)
            fun fixIt() { primary?.let { fix(activity, it) } ?: SetupActivity.start(activity) }
            when {
                useMap == null -> dialog.setPositiveButton(positiveLabel) { _, _ -> fixIt() }
                    .setNeutralButton(R.string.dep_btn_open_setup) { _, _ -> SetupActivity.start(activity) }
                // No shop to install it from: no button for that, it led nowhere.
                !store -> dialog.setPositiveButton(R.string.dep_btn_use_map) { _, _ -> useMap() }
                GoogleApps.mapFirst(actions) -> dialog.setPositiveButton(R.string.dep_btn_use_map) { _, _ -> useMap() }
                    .setNeutralButton(positiveLabel) { _, _ -> fixIt() }
                else -> dialog.setPositiveButton(positiveLabel) { _, _ -> fixIt() }
                    .setNeutralButton(R.string.dep_btn_use_map) { _, _ -> useMap() }
            }
            dialog.show()
        } catch (e: Exception) {
            LogBus.log("[deps] dialog failed: $e")
            Toast.makeText(activity, R.string.dep_toast_open_setup, Toast.LENGTH_LONG).show()
            SetupActivity.start(activity)
        }
    }

    fun fix(activity: Activity, issue: Issue) {
        when (issue.action) {
            Action.INSTALL_ANDROID_AUTO -> openPlay(activity, SetupHelper.GEARHEAD_PACKAGE)
            Action.INSTALL_PLAY_SERVICES -> openPlay(activity, SetupHelper.PLAY_SERVICES_PACKAGE)
            Action.GRANT_PERMISSIONS -> {
                val mic = Manifest.permission.RECORD_AUDIO
                val needMic = ContextCompat.checkSelfPermission(activity, mic) !=
                    PackageManager.PERMISSION_GRANTED
                val missing = (
                    SetupHelper.missingConnectPermissions(activity) +
                        SetupHelper.missingScanPermissions(activity) +
                        if (needMic) listOf(mic) else emptyList()
                    ).distinct()
                // Denied for good, Android shows nothing when asked again: the button seemed dead. Then, the app's settings.
                val prefs = activity.getSharedPreferences("dependency_prompt", android.content.Context.MODE_PRIVATE)
                val deadEnd = prefs.getBoolean("asked", false) &&
                    missing.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
                if (missing.isEmpty() || deadEnd) {
                    openAppSettings(activity)
                } else {
                    LocationWhy.before(activity) {
                        prefs.edit().putBoolean("asked", true).apply()
                        ActivityCompat.requestPermissions(activity, missing.toTypedArray(), REQ_PERMS)
                    }
                }
            }
            Action.ENABLE_WIFI -> WifiGate.openWifiSettings(activity)
            Action.OPEN_OVERLAY -> openOverlaySettings(activity)
            Action.OPEN_SETUP -> SetupActivity.start(activity)
        }
    }

    private fun permLabel(ctx: android.content.Context, perm: String): String = when (perm) {
        Manifest.permission.CAMERA -> ctx.getString(R.string.dep_perm_camera)
        Manifest.permission.ACCESS_FINE_LOCATION -> ctx.getString(R.string.dep_perm_location)
        Manifest.permission.POST_NOTIFICATIONS -> ctx.getString(R.string.dep_perm_notifications)
        Manifest.permission.RECORD_AUDIO -> ctx.getString(R.string.dep_perm_microphone)
        else -> perm.substringAfterLast('.')
    }

    private fun openPlay(activity: Activity, pkg: String) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
        try {
            activity.startActivity(market)
        } catch (_: Exception) {
            try {
                activity.startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=$pkg"),
                    ),
                )
            } catch (_: Exception) {
                Toast.makeText(activity, R.string.dep_toast_no_play, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openAppSettings(activity: Activity) {
        try {
            activity.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null),
                ),
            )
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.dep_toast_no_app_settings, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openOverlaySettings(activity: Activity) {
        try {
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.fromParts("package", activity.packageName, null),
                ),
            )
        } catch (_: Exception) {
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: Exception) {
                Toast.makeText(activity, R.string.dep_toast_no_overlay_settings, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/** Pure part (JVM-tested): Google's apps and when they really are in the way. */
internal object GoogleApps {
    fun missing(needsAndroidAuto: Boolean, androidAuto: Boolean, playServices: Boolean): List<DependencyPrompt.Action> {
        if (!needsAndroidAuto) return emptyList()
        return buildList {
            if (!androidAuto) add(DependencyPrompt.Action.INSTALL_ANDROID_AUTO)
            if (!playServices) add(DependencyPrompt.Action.INSTALL_PLAY_SERVICES)
        }
    }

    /** Neither Android Auto nor the shop it comes from: nothing to choose, the bike shows the RideScreen map. */
    fun onlyTheMap(androidAuto: Boolean, playStore: Boolean): Boolean = !androidAuto && !playStore

    /** The notice is about Android Auto (not only about permissions), so the RideScreen map gets the rider going. */
    fun mapIsAnOption(missing: List<DependencyPrompt.Action>): Boolean =
        DependencyPrompt.Action.INSTALL_ANDROID_AUTO in missing || DependencyPrompt.Action.INSTALL_PLAY_SERVICES in missing

    /** With no Play services, installing Android Auto leads nowhere: the map is the main button. */
    fun mapFirst(missing: List<DependencyPrompt.Action>): Boolean = DependencyPrompt.Action.INSTALL_PLAY_SERVICES in missing
}
