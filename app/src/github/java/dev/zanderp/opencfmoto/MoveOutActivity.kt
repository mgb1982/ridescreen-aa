// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.LocaleManager
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.security.MessageDigest

/**
 * GitHub build: hands everything to the Google Play copy that asks for it ([MoveRules]), once the rider says yes here.
 * Nothing is deleted and nothing leaves the phone: the other copy reads it straight from [MoveOutProvider].
 */
class MoveOutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        if (!MoveOut.mayReceive(this, callingPackage)) {
            LogBus.log("[MOVE] refused: asked by ${callingPackage ?: "nobody"}")
            return say(R.string.move_out_refused)
        }
        val phase = ConnectionState.phase
        if (phase.busy || phase == Phase.STREAMING || phase == Phase.MIRRORING) return say(R.string.move_out_busy)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.move_out_title)
            .setMessage(R.string.move_out_body)
            .setPositiveButton(R.string.move_out_yes) { _, _ ->
                val uri = MoveOut.allow(this)
                setResult(RESULT_OK, Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("", uri) })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { finish() }
            .show()
    }

    private fun say(text: Int) {
        MaterialAlertDialogBuilder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).setOnDismissListener { finish() }.show()
    }
}

internal object MoveOut {
    /**
     * SHA-256 of the certificate Google Play signs the app with (Play Console, "App signing"). Empty until the key exists:
     * meanwhile it is enough that Google Play installed it.
     */
    private val PLAY_CERTS: Set<String> = emptySet()
    private const val WINDOW_MS = 10 * 60_000L

    @Volatile private var until = 0L

    fun mayReceive(ctx: Context, caller: String?): Boolean {
        if (caller != MoveRules.PLAY) return false
        val pm = ctx.packageManager
        val installer = try {
            if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(caller).installingPackageName
            else @Suppress("DEPRECATION") pm.getInstallerPackageName(caller)
        } catch (_: Exception) { null }
        val signed = try {
            pm.getPackageInfo(caller, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners.orEmpty().map { s ->
                MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { b -> "%02x".format(b) }
            }.toSet()
        } catch (_: Exception) { emptySet() }
        return MoveRules.mayReceive(caller, installer, signed, PLAY_CERTS, testBuild = BuildConfig.DEBUG || BuildConfig.VERSION_NAME.contains("-dev"))
    }

    /** The rider said yes: for ten minutes, the one who got this link can read everything. */
    fun allow(ctx: Context): Uri {
        until = SystemClock.elapsedRealtime() + WINDOW_MS
        return Uri.parse("content://${ctx.packageName}.move/all")
    }

    fun allowed(): Boolean = SystemClock.elapsedRealtime() < until

    /** What Android will not hand over, so the other copy knows what to ask for. */
    fun extra(ctx: Context): JSONObject {
        val info: PackageInfo = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
        val granted = info.requestedPermissions.orEmpty().filter { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED && isAsked(ctx, it) }
        val o = JSONObject().put("package", ctx.packageName).put("granted", JSONArray(granted))
            .put("overlay", Settings.canDrawOverlays(ctx))
            .put("sms", Manifest.permission.SEND_SMS in granted && CrashDetector.contacts(ctx).isNotEmpty())
        if (Build.VERSION.SDK_INT >= 33) {
            val l = runCatching { ctx.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags() }.getOrNull()
            if (!l.isNullOrBlank()) o.put("language", l)
        }
        return o
    }

    /** Only the ones the rider is asked about; the rest are given on installing. */
    private fun isAsked(ctx: Context, p: String): Boolean = try {
        val level = ctx.packageManager.getPermissionInfo(p, 0).protection
        level == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS
    } catch (_: Exception) { true }   // unknown to this Android: the other copy skips what it already has
}

/** Not exported: only whoever [MoveOutActivity] gave the link to can read it, and only for a while. Written as it is read. */
class MoveOutProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException()
        if (mode != "r" || uri.path != "/all" || !MoveOut.allowed()) throw FileNotFoundException("not now")
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        Thread({
            val out = ParcelFileDescriptor.AutoCloseOutputStream(write)
            try {
                FullBackup.handOver(ctx.applicationContext, out, MoveOut.extra(ctx.applicationContext))
            } catch (e: Throwable) {
                LogBus.log("[MOVE] stopped: ${e.javaClass.simpleName} ${e.message}")
                runCatching { write.closeWithError(e.message ?: "stopped") }
            }
        }, "move-out").start()
        return read
    }

    override fun getType(uri: Uri) = "application/zip"
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
}
