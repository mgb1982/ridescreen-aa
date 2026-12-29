// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Google Play build: brings everything from the copy installed outside Google Play, then goes through what Android does not
 * let an app hand over (the permissions) and offers to uninstall the other copy. See [MoveRules].
 */
class MoveInActivity : AppCompatActivity() {
    private lateinit var box: LinearLayout
    private var removing = false

    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == RESULT_OK && uri != null) bring(uri) else if (!busy.get()) showOffer(null)
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { show() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(24)) }
        val scroll = ScrollView(this).apply { setBackgroundColor(color(R.color.bg)); addView(box) }
        setContentView(scroll)
        onBackPressedDispatcher.addCallback(this) { leave() }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
    }

    override fun onResume() { super.onResume(); show(); watchRemoval() }

    /** Android answers before the other copy is really gone: look again for a while after its uninstall screen. */
    private fun watchRemoval(left: Int = 20) {
        if (!removing || isDestroyed) return
        if (OtherCopy.installed(this) == null) { removing = false; if (note(this) != null) show() }
        else if (left > 0) box.postDelayed({ watchRemoval(left - 1) }, 500)
        else removing = false
    }

    private fun show() = when {
        busy.get() -> showWorking()
        note(this) != null -> showSteps(note(this)!!)
        else -> showOffer(null)
    }

    private fun showOffer(problem: String?) {
        val other = OtherCopy.installed(this) ?: return finish()
        box.removeAllViews()
        title(getString(R.string.move_title))
        if (problem != null) text(problem, R.color.status_error)
        text(getString(R.string.move_body, other))
        text(getString(R.string.move_replaces))
        button(getString(R.string.move_start), filled = true) {
            try {
                ask.launch(Intent(MoveRules.ACTION).setPackage(MoveRules.OUTSIDE))
            } catch (e: Exception) {
                LogBus.log("[MOVE] the other copy did not open: ${e.message}")
                showOffer(getString(R.string.move_failed))
            }
        }
        button(getString(R.string.move_not_now)) { leave() }
    }

    /** Without bringing anything, a new install goes on to its first steps as always. */
    private fun leave() {
        if (busy.get()) return
        if (note(this) == null && !SetupActivity.hasSeen(this)) SetupActivity.start(this)
        finish()
    }

    private fun showWorking() {
        box.removeAllViews()
        title(getString(R.string.move_title))
        text(getString(R.string.move_working))
        box.addView(ProgressBar(this), LinearLayout.LayoutParams(dp(56), dp(56)).apply { topMargin = dp(24); gravity = Gravity.CENTER_HORIZONTAL })
    }

    private fun bring(uri: Uri) {
        if (!busy.compareAndSet(false, true)) return
        showWorking()
        val app = applicationContext
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Thread({
            var problem: String? = null
            var language: String? = null
            try {
                val data = File(app.applicationInfo.dataDir).canonicalFile
                var kept: MoveRules.Note? = null
                val files = (contentResolver.openInputStream(uri) ?: throw IOException("nothing to read")).use { input ->
                    FullBackup.stage(
                        input, data, whole = true,
                        onManifest = { m ->
                            kept = MoveRules.noteOf(m)
                            language = m.optString("language").ifBlank { null }
                            val needs = m.optLong("bytes")
                            if (!MoveRules.enoughRoom(data.usableSpace, needs)) throw NoRoom(needs + MoveRules.SPARE_BYTES)
                        },
                        note = { kept?.let { NOTE to it.toJson() } },
                    )
                }
                LogBus.log("[MOVE] everything is here: $files files (from ${kept?.fromVersion})")
            } catch (e: NoRoom) {
                problem = app.getString(R.string.move_no_room, android.text.format.Formatter.formatShortFileSize(app, e.bytes))
            } catch (e: Throwable) {
                LogBus.log("[MOVE] not brought: ${e.javaClass.simpleName} ${e.message}")
                problem = app.getString(R.string.move_failed)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                busy.set(false)
                if (problem != null) { if (!isDestroyed) showOffer(problem); return@post }
                val tag = language
                if (Build.VERSION.SDK_INT >= 33 && tag != null) {
                    runCatching { app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag) }
                }
                restart(app)
            }
        }, "move-in").start()
    }

    private class NoRoom(val bytes: Long) : IOException()

    // ---------------------------------------------------------------- once everything is in place

    private fun showSteps(note: MoveRules.Note) {
        box.removeAllViews()
        title(getString(R.string.move_done_title))
        val declared = packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val missing = MoveRules.toAsk(note, declared, ::has)
        val background = MoveRules.BACKGROUND_LOCATION in note.granted && BackgroundLocationAsk.missing(this)
        val overlay = note.overlay && !Settings.canDrawOverlays(this)
        val other = OtherCopy.installed(this)
        if (missing.isNotEmpty() || background || overlay) {
            text(getString(R.string.move_done_permissions))
            if (missing.isNotEmpty()) button(getString(R.string.move_permissions), filled = true) {
                // Refused twice, Android does not ask any more: its own screen is the only way.
                if (asked && missing.none { shouldShowRequestPermissionRationale(it) }) open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                else {
                    fun ask(perms: List<String>) { if (perms.isNotEmpty()) { asked = true; permissions.launch(perms.toTypedArray()) } }
                    LocationWhy.before(this, later = {
                        ask(missing - setOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }) { ask(missing) }
                }
            }
            if (background) button(getString(R.string.move_background)) { BackgroundLocationAsk.showFromSettings(this) }
            if (overlay) button(getString(R.string.move_overlay)) { open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        }
        if (other != null) {
            text(getString(R.string.move_done_uninstall, other))
            button(getString(R.string.move_uninstall), filled = missing.isEmpty()) {
                removing = true
                open(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", MoveRules.OUTSIDE, null)))
            }
        }
        if (note.sms && !CrashDetector.smsSupported) text(getString(R.string.move_done_call), R.color.status_busy)
        text(getString(R.string.move_done_rest))
        button(getString(R.string.move_finish), filled = missing.isEmpty() && other == null) {
            OtherCopy.moved(this)
            File(filesDir, NOTE).delete()
            finish()
        }
    }

    private fun open(i: Intent) = try { startActivity(i) } catch (e: Exception) { LogBus.log("[MOVE] could not open ${i.action}: ${e.message}") }

    private fun title(s: String) = box.addView(TextView(this).apply {
        text = s; textSize = 24f; setTextColor(color(R.color.text_primary)); typeface = android.graphics.Typeface.DEFAULT_BOLD
        ViewCompat.setAccessibilityHeading(this, true)
    })

    private fun text(s: String, colour: Int = R.color.text_secondary) = box.addView(TextView(this).apply {
        text = s; textSize = 16f; setTextColor(color(colour)); setPadding(0, dp(16), 0, 0)
    })

    private fun button(s: String, filled: Boolean = false, onClick: () -> Unit) = box.addView(
        (if (filled) MaterialButton(this) else MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)).apply {
            text = s; isAllCaps = false; minHeight = dp(56); setOnClickListener { onClick() }
        },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) },
    )

    private fun color(id: Int) = RideColors.of(this, id)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        internal const val NOTE = "move_in.json"
        private val busy = AtomicBoolean(false)
        private var asked = false
        /** Ends the process: a test puts something else here. */
        internal var restart: (Context) -> Unit = { FullBackup.restart(it) }

        internal fun note(ctx: Context): MoveRules.Note? =
            if (BuildConfig.STORE != "play") null
            else MoveRules.noteFrom(File(ctx.filesDir, NOTE).takeIf { it.exists() }?.let { f -> runCatching { f.readText() }.getOrNull() })

        /** Everything has just been brought: the steps that are left open by themselves until the rider says they are done. */
        fun resume(a: android.app.Activity): Boolean {
            if (note(a) == null) return false
            a.startActivity(Intent(a, MoveInActivity::class.java))
            return true
        }

        /** The other copy is there and can hand everything over. */
        fun possible(ctx: Context): Boolean = OtherCopy.installed(ctx) != null &&
            ctx.packageManager.resolveActivity(Intent(MoveRules.ACTION).setPackage(MoveRules.OUTSIDE), 0) != null
    }
}
