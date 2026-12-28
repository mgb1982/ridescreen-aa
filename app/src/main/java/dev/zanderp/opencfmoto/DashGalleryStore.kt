// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.util.LruCache
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads of the design gallery ([DashGallery]): the catalogue, the pictures and the designs. Call off the UI thread.
 * Nothing about the rider is sent: plain GETs to ridescreen.app, no identifiers and no cookies. What ends up installed is
 * counted apart, by its name alone ([AnonymousTelemetry.countDesign]). A design goes through the same import as a file from
 * a chat ([DashPackStore.importFile]) once its size and SHA-256 are the catalogue's.
 */
object DashGalleryStore {
    private const val DIR = "dash_gallery"
    private const val PREFS = "dash_gallery"
    private const val MAX_HOPS = 3
    private const val PICTURES_MAX_BYTES = 30L * 1024 * 1024

    sealed class Loaded {
        /** [offline]: the site didn't answer; this is the last good copy kept on the phone. */
        class Ok(val catalogue: DashGallery.Catalogue, val offline: Boolean) : Loaded()
        object AppTooOld : Loaded()
        object Failed : Loaded()
    }

    sealed class Installed {
        class Done(val result: DashPackStore.Result) : Installed()
        object Network : Installed()
        /** Size or hash different from the catalogue's: nothing was installed. */
        object Mismatch : Installed()
        object Cancelled : Installed()
    }

    private fun dir(ctx: Context) = File(ctx.applicationContext.cacheDir, DIR).apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ── catalogue ───────────────────────────────────────────────────────────────────────────

    fun load(ctx: Context): Loaded {
        val file = File(dir(ctx), "index.json")
        val kept = { (readKept(file) as? DashGallery.Parsed.Ok)?.let { Loaded.Ok(it.catalogue, offline = true) } ?: Loaded.Failed }
        return try {
            val etag = prefs(ctx).getString("etag", null).takeIf { file.isFile }
            val body = java.io.ByteArrayOutputStream()
            val answer = get(ctx, DashGallery.INDEX_URL, DashGallery.MAX_INDEX_BYTES, body, etag)
            if (answer.notModified) {
                (readKept(file) as? DashGallery.Parsed.Ok)?.let { return Loaded.Ok(it.catalogue, offline = false) }
                prefs(ctx).edit().remove("etag").apply()   // the copy is damaged: ask for all of it next time
                return Loaded.Failed
            }
            when (val p = DashGallery.parse(body.toString("UTF-8"))) {
                is DashGallery.Parsed.Ok -> {
                    val tmp = File(file.path + ".tmp")
                    tmp.writeBytes(body.toByteArray())
                    if (tmp.renameTo(file)) prefs(ctx).edit().putString("etag", answer.etag).apply()
                    if (p.catalogue.hiddenByFormat > 0) LogBus.log("[GALLERY] ${p.catalogue.hiddenByFormat} designs hidden (format newer than this app reads)")
                    Loaded.Ok(p.catalogue, offline = false)
                }
                DashGallery.Parsed.TooNew -> Loaded.AppTooOld
                DashGallery.Parsed.Invalid -> kept()
            }
        } catch (e: Exception) {
            LogBus.log("[GALLERY] catalogue not loaded: ${e.javaClass.simpleName}")
            kept()
        }
    }

    private fun readKept(file: File): DashGallery.Parsed? =
        try { if (file.isFile) DashGallery.parse(file.readText()) else null } catch (_: Exception) { null }

    // ── pictures ────────────────────────────────────────────────────────────────────────────

    private val pictures = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 12).coerceAtMost(32L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun trimMemory() = pictures.evictAll()

    private fun key(item: DashGallery.Item) = "${item.previewUrl.substringAfterLast('/')}-${item.sha256.take(12)}"
    fun pictureInMemory(item: DashGallery.Item): Bitmap? = pictures.get(key(item))

    /** The design's picture, from memory, the phone or the site; null when it can't be had. */
    fun picture(ctx: Context, item: DashGallery.Item): Bitmap? {
        val key = key(item)
        pictures.get(key)?.let { return it }
        val file = File(File(dir(ctx), "pictures").apply { mkdirs() }, "$key.jpg")
        return try {
            if (!file.isFile) {
                val tmp = File(file.path + ".${System.nanoTime()}.tmp")
                try {
                    tmp.outputStream().use { get(ctx, item.previewUrl, DashGallery.MAX_PREVIEW_BYTES, it) }
                    tmp.renameTo(file)
                } finally { tmp.delete() }
            } else file.setLastModified(System.currentTimeMillis())
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, size)
            if (size.outWidth !in 1..DashPack.MAX_IMAGE_SIDE || size.outHeight !in 1..DashPack.MAX_IMAGE_SIDE) { file.delete(); return null }
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
                ?.also { pictures.put(key, it) }
        } catch (_: OutOfMemoryError) { pictures.evictAll(); null } catch (_: Exception) { null }
    }

    /** The oldest pictures go when all of them pass 30 MB. Once each time the gallery opens. */
    fun tidy(ctx: Context) {
        val files = File(dir(ctx), "pictures").listFiles() ?: return
        DashGallery.picturesToDelete(files.asList(), { it.name }, { it.length() }, { it.lastModified() }, System.currentTimeMillis(), PICTURES_MAX_BYTES)
            .forEach { it.delete() }
    }

    // ── designs ─────────────────────────────────────────────────────────────────────────────

    /**
     * Downloads, checks and imports. With [replace] false an installed design with the same id is left alone and the
     * answer carries it ([DashPackStore.Result.Failed.existing]): the rider may have edited it, so the caller asks.
     */
    fun install(ctx: Context, item: DashGallery.Item, replace: Boolean, progress: (Int) -> Unit, cancelled: () -> Boolean): Installed {
        if (!replace) DashPackStore.get(ctx, item.id)?.let { return Installed.Done(DashPackStore.Result.Failed("already installed", it)) }
        val tmp = File(dir(ctx), "design-${System.nanoTime()}.tmp")
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var shown = -1
            tmp.outputStream().use { file ->
                val out = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (cancelled()) throw Stopped()
                        file.write(b, off, len)
                        sha.update(b, off, len)
                        done += len
                        val pct = (done * 100 / item.size).toInt().coerceAtMost(100)
                        if (pct != shown) { shown = pct; progress(pct) }
                    }
                }
                get(ctx, item.fileUrl, item.size, out)
            }
            val hash = sha.digest().joinToString("") { "%02x".format(it) }
            if (done != item.size || hash != item.sha256) {
                LogBus.log("[GALLERY] ${item.id}: the file is not the catalogue's ($done of ${item.size} bytes)")
                return Installed.Mismatch
            }
            val r = DashPackStore.importFile(ctx, tmp, external = true, replace = replace)
            if (r is DashPackStore.Result.Ok) {
                DashboardMode.packsChanged()
                prefs(ctx).edit().putString("from_${item.id}", "${item.sha256}|${r.installed.folder.lastModified()}")
                    .putBoolean("english_${item.id}", item.isEnglish).apply()
                AnonymousTelemetry.countDesign(ctx, item.fileUrl)
            }
            return Installed.Done(r)
        } catch (_: Stopped) {
            return Installed.Cancelled
        } catch (_: TooBig) {
            return Installed.Mismatch
        } catch (e: IOException) {
            LogBus.log("[GALLERY] ${item.id} not downloaded: ${e.javaClass.simpleName}")
            return Installed.Network
        } finally {
            tmp.delete()
        }
    }

    /** The catalogue file an installed design came from; null when it was put there, or edited, another way since. */
    private fun installedSha(ctx: Context, inst: DashPackStore.Installed): String? {
        val (sha, at) = prefs(ctx).getString("from_${inst.pack.id}", null)?.split('|')?.takeIf { it.size == 2 } ?: return null
        return sha.takeIf { at == inst.folder.lastModified().toString() }
    }

    /** The labels the rider installed (true: English), so an update keeps them; null when the design isn't here or came another way. */
    fun installedInEnglish(ctx: Context, id: String): Boolean? {
        val key = "english_$id"
        return if (prefs(ctx).contains(key) && DashPackStore.get(ctx, id) != null) prefs(ctx).getBoolean(key, false) else null
    }

    fun state(ctx: Context, item: DashGallery.Item, otherLabels: DashGallery.Item?): DashGallery.State {
        val inst = DashPackStore.get(ctx, item.id)
        return DashGallery.state(item, otherLabels, inst?.pack?.version, inst?.let { installedSha(ctx, it) })
    }

    // ── network ─────────────────────────────────────────────────────────────────────────────

    private class TooBig : Exception()
    private class Stopped : IOException()
    private class Answer(val notModified: Boolean, val etag: String?)

    /** GET of an address of ours into [out], at most [max] bytes. Redirects are followed only within our folder. */
    private fun get(ctx: Context, address: String, max: Long, out: OutputStream, etag: String? = null): Answer {
        var url = address
        repeat(MAX_HOPS) {
            if (!DashGallery.isConfined(url)) throw IOException("address outside the gallery")
            val conn = open(ctx, url)
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.setRequestProperty("User-Agent", AppHttp.USER_AGENT)
                if (etag != null) conn.setRequestProperty("If-None-Match", etag)
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_NOT_MODIFIED && etag != null) return Answer(notModified = true, etag = etag)
                if (code in 300..399) {
                    url = DashGallery.resolve(conn.getHeaderField("Location") ?: throw IOException("redirect to nowhere"), url)
                        ?: throw IOException("redirect outside the gallery")
                    return@repeat
                }
                if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
                conn.inputStream.use { inp ->
                    val buf = ByteArray(64 * 1024)
                    var n = 0L
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        n += r
                        if (n > max) throw TooBig()
                        out.write(buf, 0, r)
                    }
                }
                return Answer(notModified = false, etag = conn.getHeaderField("ETag"))
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    /**
     * While projecting, the app is tied to the bike's Wi‑Fi, which has no internet: then it goes over mobile data. Else the
     * phone's own choice, so a design is not downloaded over mobile data at home.
     */
    private fun open(ctx: Context, url: String): HttpURLConnection {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm?.boundNetworkForProcess == null) return URL(url).openConnection() as HttpURLConnection
        AppHttp.ensureCellularUplink()
        return AppHttp.openUrl(url)
    }
}
