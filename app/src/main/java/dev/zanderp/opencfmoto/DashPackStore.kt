// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipFile

/**
 * Imported dash packs ([DashPack]) in the app's private storage: `filesDir/dash_packs/<id>/` holds `dash.json`,
 * the pictures and the original `pack.rsdash` (what "Share" sends on). Excluded from backups like the
 * dashboard picture.
 *
 * An import is all or nothing: the file is copied (with a size cap), every entry is checked
 * ([DashPack.isAllowedEntry], sizes counted on the bytes actually read, pictures decoded only for their size),
 * unpacked into a temporary folder and only then put in place of an older copy with the same id.
 */
object DashPackStore {
    const val DIR = "dash_packs"
    private const val ORIGINAL = "pack.rsdash"

    class Installed(val pack: DashPack.Pack, val folder: File) {
        /** Changes when the pack is re-imported: part of every cache key. */
        val stamp: String get() = "${pack.id}@${pack.version}@${folder.lastModified()}"
        fun file(name: String) = File(folder, name)
    }

    sealed class Result {
        class Ok(val installed: Installed, val replaced: Boolean) : Result()
        class Failed(val reason: String) : Result()
    }

    fun dir(ctx: Context): File = File(ctx.applicationContext.filesDir, DIR)

    // ── import ──────────────────────────────────────────────────────────────────────────────

    /** Copies [uri] to a temporary file (at most [DashPack.MAX_ZIP_BYTES]) and imports it. Call off the UI thread. */
    fun import(ctx: Context, uri: Uri): Result {
        val tmp = File(ctx.cacheDir, "dashpack-import-${System.nanoTime()}.zip")
        return try {
            val input = ctx.contentResolver.openInputStream(uri) ?: return Result.Failed("can't read the file")
            input.use { inp -> tmp.outputStream().use { out -> copyCapped(inp, out, DashPack.MAX_ZIP_BYTES) } }
            importFile(ctx, tmp)
        } catch (e: TooBig) {
            Result.Failed("the file is bigger than ${DashPack.MAX_ZIP_BYTES / (1024 * 1024)} MB")
        } catch (e: Exception) {
            Result.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            tmp.delete()
        }
    }

    @Synchronized
    fun importFile(ctx: Context, zipFile: File): Result {
        val root = dir(ctx).apply { mkdirs() }
        val staging = File(root, ".staging-${System.nanoTime()}")
        try {
            val pack: DashPack.Pack
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries().toList().filterNot { ignorable(it.name) }
                if (entries.size > DashPack.MAX_ENTRIES) return Result.Failed("too many files inside")
                for (e in entries) {
                    if (e.isDirectory) continue
                    if (!DashPack.isAllowedEntry(e.name)) return Result.Failed("unexpected file inside: ${e.name.take(60)}")
                }
                val manifest = zip.getEntry(DashPack.MANIFEST) ?: return Result.Failed("no ${DashPack.MANIFEST} inside")
                val json = zip.getInputStream(manifest).use { readCapped(it, DashPack.MAX_JSON_BYTES.toLong()) }
                pack = try {
                    DashPack.parse(String(json, Charsets.UTF_8))
                } catch (e: DashPack.Invalid) {
                    return Result.Failed(e.message ?: "invalid")
                }
                val names = entries.filter { !it.isDirectory }.map { it.name }.toSet()
                pack.images.firstOrNull { it !in names }?.let { return Result.Failed("missing picture $it") }
                staging.mkdirs()
                var total = 0L
                for (e in entries) {
                    if (e.isDirectory) continue
                    val out = File(staging, e.name)
                    if (!out.canonicalPath.startsWith(staging.canonicalPath + File.separator)) return Result.Failed("bad path inside")
                    out.parentFile?.mkdirs()
                    val cap = if (e.name == DashPack.MANIFEST) DashPack.MAX_JSON_BYTES.toLong() else DashPack.MAX_IMAGE_BYTES
                    val n = zip.getInputStream(e).use { inp -> out.outputStream().use { o -> copyCapped(inp, o, cap) } }
                    total += n
                    if (total > DashPack.MAX_UNZIPPED_BYTES) return Result.Failed("the pictures are too big in total")
                }
                for (name in pack.images) {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(File(staging, name).path, o)
                    if (o.outWidth <= 0 || o.outHeight <= 0) return Result.Failed("$name is not a picture")
                    if (o.outWidth > DashPack.MAX_IMAGE_SIDE || o.outHeight > DashPack.MAX_IMAGE_SIDE) {
                        return Result.Failed("$name is larger than ${DashPack.MAX_IMAGE_SIDE} px")
                    }
                }
            }
            zipFile.copyTo(File(staging, ORIGINAL), overwrite = true)
            val target = File(root, pack.id)
            val replaced = target.exists()
            if (replaced) target.deleteRecursively()
            if (!staging.renameTo(target)) return Result.Failed("can't save the design")
            target.setLastModified(System.currentTimeMillis())
            invalidate()
            LogBus.log("[DASHPACK] ${if (replaced) "updated" else "imported"} ${pack.id} v${pack.version} (${pack.images.size} pictures)")
            return Result.Ok(Installed(pack, target), replaced)
        } catch (e: TooBig) {
            return Result.Failed("a file inside is too big")
        } catch (e: Exception) {
            return Result.Failed("not a valid design file (${e.javaClass.simpleName})")
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /** macOS and Windows zip tools add these; they are skipped rather than refused. */
    private fun ignorable(name: String) = name.startsWith("__MACOSX/") || name.endsWith(".DS_Store") || name.endsWith("Thumbs.db")

    private class TooBig : Exception()

    private fun copyCapped(inp: InputStream, out: OutputStream, cap: Long): Long {
        val buf = ByteArray(64 * 1024)
        var n = 0L
        while (true) {
            val r = inp.read(buf)
            if (r < 0) break
            n += r
            if (n > cap) throw TooBig()
            out.write(buf, 0, r)
        }
        return n
    }

    private fun readCapped(inp: InputStream, cap: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        copyCapped(inp, out, cap)
        return out.toByteArray()
    }

    // ── installed packs ─────────────────────────────────────────────────────────────────────

    @Volatile private var cache: List<Installed>? = null

    private fun invalidate() {
        cache = null
        // Dropped, not recycled: a preview thread may still be drawing with one.
        synchronized(bitmaps) { bitmaps.clear() }
    }

    /** Every valid installed pack, by name. A folder whose dash.json no longer parses (older app) is skipped. */
    fun list(ctx: Context): List<Installed> {
        cache?.let { return it }
        val found = (dir(ctx).listFiles() ?: emptyArray())
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .mapNotNull { folder ->
                try {
                    val pack = DashPack.parse(File(folder, DashPack.MANIFEST).readText())
                    if (pack.id == folder.name) Installed(pack, folder) else null
                } catch (_: Exception) { null }
            }
            .sortedBy { it.pack.name.lowercase() }
        cache = found
        return found
    }

    fun get(ctx: Context, id: String): Installed? = list(ctx).firstOrNull { it.pack.id == id }

    fun delete(ctx: Context, id: String) {
        val f = File(dir(ctx), id)
        if (f.isDirectory && f.parentFile?.canonicalPath == dir(ctx).canonicalPath) f.deleteRecursively()
        invalidate()
        LogBus.log("[DASHPACK] deleted $id")
    }

    /** A copy of the original file under cache/share/ (served by the FileProvider), named after the pack. */
    fun shareCopy(ctx: Context, id: String): File? {
        val src = File(File(dir(ctx), id), ORIGINAL)
        if (!src.isFile) return null
        val out = File(File(ctx.cacheDir, "share").apply { mkdirs() }, "$id.${DashPack.FILE_EXT}")
        src.copyTo(out, overwrite = true)
        return out
    }

    // ── pictures ────────────────────────────────────────────────────────────────────────────

    private val bitmaps = HashMap<String, Bitmap?>()

    /** 2.6.1 · memory warning ([MemWatch]): let the decoded pictures go (decoded again when drawn). */
    fun trimMemory() { synchronized(bitmaps) { bitmaps.clear() } }

    private val recent = ArrayList<String>()

    /** Decoded picture of an installed pack (kept while the pack is in use; null when it can't be read). */
    fun bitmap(inst: Installed, name: String): Bitmap? {
        val key = inst.stamp + "/" + name
        synchronized(bitmaps) {
            if (bitmaps.containsKey(key)) return bitmaps[key]
            // The pack on the dash and the one being looked at in the list: drop the pictures of any other.
            if (recent.firstOrNull() != inst.stamp) { recent.remove(inst.stamp); recent.add(0, inst.stamp); while (recent.size > 2) recent.removeAt(2) }
            val other = bitmaps.keys.filter { k -> recent.none { k.startsWith("$it/") } }
            other.forEach { bitmaps.remove(it) }   // not recycled: another thread may still draw with it
            val bmp = try {
                BitmapFactory.decodeFile(inst.file(name).path, BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } catch (_: Throwable) { null }
            bitmaps[key] = bmp
            return bmp
        }
    }
}
