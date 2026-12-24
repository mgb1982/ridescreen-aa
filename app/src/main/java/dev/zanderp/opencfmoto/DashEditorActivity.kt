// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Style ▸ "Create…" / "Edit": the dash pack editor. The same page as ridescreen.app/editor (`assets/editor/`),
 * served from inside the app (offline: every request outside [HOST]/editor/ is refused) with the app's own fonts.
 * Saving hands the .rsdash to [DashPackStore] through `window.RideScreenApp`, so it lands in the rider's list,
 * checked by the same reader as an imported file.
 */
class DashEditorActivity : AppCompatActivity() {
    private lateinit var web: WebView
    @Volatile private var dirty = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        fileCallback?.onReceiveValue(uri?.let { arrayOf(it) })
        fileCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        web = WebView(this).apply {
            setBackgroundColor(RideColors.of(context, R.color.bg))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                    serve(request.url)
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.url.host != HOST   // stays inside the editor
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams,
                ): Boolean {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = callback
                    val images = params.acceptTypes.any { it.startsWith("image") }
                    return try {
                        pickFile.launch(if (images) arrayOf("image/*") else arrayOf("*/*"))
                        true
                    } catch (_: Exception) {
                        fileCallback = null
                        false
                    }
                }
            }
            addJavascriptInterface(Bridge(), "RideScreenApp")
        }
        setContentView(web)
        ViewCompat.setOnApplyWindowInsetsListener(web) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        onBackPressedDispatcher.addCallback(this) {
            if (!dirty) finish() else AlertDialog.Builder(this@DashEditorActivity)
                .setMessage(R.string.dash_editor_leave)
                .setPositiveButton(R.string.dash_editor_leave_yes) { _, _ -> finish() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        if (savedInstanceState == null) {
            val lang = resources.configuration.locales[0].language
            val pack = intent.getStringExtra(EXTRA_PACK)?.let { "&pack=" + Uri.encode(it) } ?: ""
            web.loadUrl("https://$HOST/editor/index.html?lang=$lang$pack")
        } else {
            web.restoreState(savedInstanceState)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        web.destroy()
        super.onDestroy()
    }

    private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** Only the editor's own files and the app's fonts; nothing from the network. */
    private fun serve(url: Uri): WebResourceResponse {
        if (url.host != HOST) return notFound()
        val path = url.path?.removePrefix("/") ?: return notFound()
        if (!path.startsWith("editor/") || ".." in path) return notFound()
        return try {
            if (path.startsWith("editor/fonts/")) {
                val id = FONTS[path.removePrefix("editor/fonts/").removeSuffix(".ttf")] ?: return notFound()
                WebResourceResponse("font/ttf", null, resources.openRawResource(id))
            } else {
                val mime = when (path.substringAfterLast('.')) {
                    "html" -> "text/html"; "js" -> "text/javascript"; "css" -> "text/css"; else -> return notFound()
                }
                WebResourceResponse(mime, "utf-8", assets.open(path))
            }
        } catch (_: Exception) { notFound() }
    }

    /** `window.RideScreenApp`. Runs on the WebView's bridge thread. */
    private inner class Bridge {
        @JavascriptInterface
        fun savePack(base64: String): String {
            val app = applicationContext
            val tmp = File(cacheDir, "dashpack-editor-${System.nanoTime()}.rsdash")
            return try {
                tmp.writeBytes(Base64.decode(base64, Base64.DEFAULT))
                if (tmp.length() > DashPack.MAX_ZIP_BYTES) return JSONObject().put("ok", false).put("error", "too big").toString()
                when (val r = DashPackStore.importFile(app, tmp)) {
                    is DashPackStore.Result.Ok -> {
                        DashPackUi.useIfAvailable(app, r.installed)
                        DashboardMode.packsChanged()
                        dirty = false
                        JSONObject().put("ok", true).put("name", DashPackUi.name(app, r.installed)).toString()
                    }
                    is DashPackStore.Result.Failed -> JSONObject().put("ok", false).put("error", r.reason).toString()
                }
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.javaClass.simpleName).toString()
            } finally {
                tmp.delete()
            }
        }

        @JavascriptInterface
        fun listPacks(): String = JSONArray().apply {
            for (p in DashPackStore.list(applicationContext)) put(JSONObject().put("id", p.pack.id).put("name", DashPackUi.name(applicationContext, p)))
        }.toString()

        /** The installed pack's original file, base64; empty when there is none. */
        @JavascriptInterface
        fun readPack(id: String): String {
            val f = DashPackStore.get(applicationContext, id)?.file("pack.rsdash") ?: return ""
            return if (f.isFile) Base64.encodeToString(f.readBytes(), Base64.NO_WRAP) else ""
        }

        /** A step of picking a picture, for the report: its type and size, never its name or its contents. */
        @JavascriptInterface
        fun notePicture(step: String?, detail: String?) {
            LogBus.log("[editor] picture ${oneLine(step, 20)} ${oneLine(detail, 120)}".trimEnd())
        }

        @JavascriptInterface
        fun setDirty(d: Boolean) { dirty = d }

        @JavascriptInterface
        fun close() { runOnUiThread { finish() } }
    }

    companion object {
        /** Text from the page as one short line of the report. */
        internal fun oneLine(s: String?, max: Int): String = s.orEmpty().take(max).map { if (it.isISOControl()) ' ' else it }.joinToString("")

        const val EXTRA_PACK = "pack"
        /** A name that never reaches the network: every request to it is answered by [serve]. */
        private const val HOST = "appassets.androidplatform.net"
        private val FONTS = mapOf(
            "archivo_black" to R.font.archivo_black, "archivo_extrabold" to R.font.archivo_extrabold,
            "archivo_semibold" to R.font.archivo_semibold, "archivo_medium" to R.font.archivo_medium,
            "archivo_regular" to R.font.archivo_regular, "barlow_condensed_bold" to R.font.barlow_condensed_bold,
            "barlow_condensed_bold_italic" to R.font.barlow_condensed_bold_italic,
            "barlow_condensed_semibold_italic" to R.font.barlow_condensed_semibold_italic,
            "barlow_condensed_medium" to R.font.barlow_condensed_medium,
        ) + DashFonts.SPECS.associate { it.id.replace('-', '_') to it.res }

        fun open(ctx: Context, packId: String? = null) {
            ctx.startActivity(Intent(ctx, DashEditorActivity::class.java).apply { packId?.let { putExtra(EXTRA_PACK, it) } })
        }
    }
}
