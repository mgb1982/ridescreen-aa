package dev.zanderp.opencfmoto

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Readiness checks for the guided setup ([SetupActivity]).
 *
 * Some prerequisites are programmatically detectable (is Android Auto installed, are runtime
 * permissions granted); others are not (Android Auto "developer mode" + unknown head-unit
 * projection is buried in Gearhead's own settings with no public API), so for those we can only
 * deep-link the user to the right screen and explain what to toggle.
 */
object SetupHelper {
    const val GEARHEAD_PACKAGE = "com.google.android.projection.gearhead"
    const val PLAY_SERVICES_PACKAGE = "com.google.android.gms"
    const val PLAY_STORE_PACKAGE = "com.android.vending"

    fun isAndroidAutoInstalled(ctx: Context): Boolean = packageInstalled(ctx, GEARHEAD_PACKAGE)

    /** Switched off counts as missing: phones sold in China often carry Google's services turned off. */
    fun isPlayServicesPresent(ctx: Context): Boolean = packageInstalled(ctx, PLAY_SERVICES_PACKAGE, on = true)

    /** Android Auto and what it needs, both there and switched on: this phone could use the normal app. */
    fun canRunAndroidAuto(ctx: Context): Boolean = packageInstalled(ctx, GEARHEAD_PACKAGE, on = true) && isPlayServicesPresent(ctx)

    fun hasPlayStore(ctx: Context): Boolean = packageInstalled(ctx, PLAY_STORE_PACKAGE, on = true)

    /**
     * This phone has no Android Auto nor a shop to get it from (Huawei, phones sold in China), or this is the edition
     * without Google: the RideScreen map is what it can show.
     */
    fun onlyTheMap(ctx: Context): Boolean =
        Edition.noGoogle || GoogleApps.onlyTheMap(isAndroidAutoInstalled(ctx), hasPlayStore(ctx))

    /** [on]: installed is not enough, it must not be switched off. */
    private fun packageInstalled(ctx: Context, pkg: String, on: Boolean = false): Boolean = try {
        val info = ctx.packageManager.getPackageInfo(pkg, 0)
        !on || info.applicationInfo?.enabled != false
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Exception) {
        false
    }

    /**
     * Permissions without which the bike cannot be joined. Notifications are not one of them: the services run the same
     * without, and whoever said no to them on installing could never press Connect (audit of 15 Dec 2026).
     */
    fun connectPermissions(): List<String> = listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    /** Asked for and shown in the Setup checklist, but never in the way of connecting. */
    private fun notificationPermission(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    /** Camera is only required when scanning a new QR — not for Connect to a saved bike. */
    fun scanPermissions(): List<String> = listOf(Manifest.permission.CAMERA)

    /** Full first-run checklist (Setup screen). */
    fun requiredPermissions(): List<String> = (connectPermissions() + notificationPermission() + scanPermissions()).distinct()

    fun missingPermissions(ctx: Context): List<String> = requiredPermissions().filter {
        ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
    }

    fun missingConnectPermissions(ctx: Context): List<String> = connectPermissions().filter {
        ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
    }

    fun missingScanPermissions(ctx: Context): List<String> = scanPermissions().filter {
        ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
    }

    fun permissionsGranted(ctx: Context): Boolean = missingPermissions(ctx).isEmpty()

    /**
     * "Display over other apps" (overlay) is granted. Not required for normal use, but it exempts the
     * app from Android's background-activity-launch limits, so [AndroidAutoService] can relaunch Google
     * Android Auto by itself after a long outage — a fully seamless auto-resume with the phone stowed.
     * Without it, resume falls back to a tap-to-resume notification.
     */
    fun canAutoResume(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

    /** Everything we can verify is in place. Head-unit mode can't be verified, so it isn't gated. */
    fun coreReady(ctx: Context): Boolean =
        isAndroidAutoInstalled(ctx) && isPlayServicesPresent(ctx) && permissionsGranted(ctx)
}
