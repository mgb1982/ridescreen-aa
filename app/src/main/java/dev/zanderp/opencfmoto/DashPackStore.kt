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
        private val tall: Installed? by lazy { pack.portrait?.let { Installed(it, folder) } }
        /** The version for a dash of this size ([DashPack.Pack.on]). */
        fun on(dashW: Int, dashH: Int): Installed = tall?.takeIf { TallLayout.isTall(dashW, dashH) } ?: this
    }

    sealed class Result {
        class Ok(val installed: Installed, val replaced: Boolean) : Result()
        /**
         * [existing] set: from outside only, a design with this id is installed already and nothing was touched (not an error:
         * ask, then import again with `replace = true`). Kept inside [Failed] so every `when` over a [Result] stays complete.
         */
        class Failed(val reason: String, val existing: Installed? = null) : Result()
    }

    fun dir(ctx: Context): File = File(ctx.applicationContext.filesDir, DIR)

    // ── import ──────────────────────────────────────────────────────────────────────────────

    /**
     * Copies [uri] to a temporary file (at most [DashPack.MAX_ZIP_BYTES]) and imports it. Call off the UI thread.
     * 3.2 · it comes from outside, so it never silently takes the place of an installed design: with [replace] false
     * (the first try) that answers [Result.Failed.existing]; the caller asks and, on yes, calls again with [replace] true.
     */
    fun import(ctx: Context, uri: Uri, replace: Boolean = false): Result {
        val tmp = File(ctx.cacheDir, "dashpack-import-${System.nanoTime()}.zip")
        return try {
            val input = ctx.contentResolver.openInputStream(uri) ?: return Result.Failed("can't read the file")
            input.use { inp -> tmp.outputStream().use { out -> copyCapped(inp, out, DashPack.MAX_ZIP_BYTES) } }
            importFile(ctx, tmp, external = true, replace = replace)
        } catch (e: TooBig) {
            Result.Failed("the file is bigger than ${DashPack.MAX_ZIP_BYTES / (1024 * 1024)} MB")
        } catch (e: OutOfMemoryError) {
            Result.Failed("not enough memory to read the file")
        } catch (e: Exception) {
            Result.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            tmp.delete()
        }
    }

    /**
     * [external]: the file came from outside (a chat, the files app), not from the editor or the app's own assets:
     * with [replace] false it doesn't replace an installed one, the group ride design included (a group can share its own).
     * [keepOriginal]: the file itself stays too, to be shared or edited.
     */
    @Synchronized
    fun importFile(ctx: Context, zipFile: File, external: Boolean = false, replace: Boolean = true, keepOriginal: Boolean = true): Result {
        val root = dir(ctx).apply { mkdirs() }
        cleanLeftovers(root)
        val staging = File(root, ".staging-${System.nanoTime()}")
        try {
            val pack: DashPack.Pack
            ZipFile(zipFile).use { zip ->
                // Counted before listing: a zip of hundreds of thousands of tiny entries must not become a list in memory.
                if (DashPackBudget.tooManyListed(zip.size())) return Result.Failed("too many files inside")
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
                val sizes = HashMap<String, Pair<Int, Int>>()
                for (name in pack.images) {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(File(staging, name).path, o)
                    if (o.outWidth <= 0 || o.outHeight <= 0) return Result.Failed("$name is not a picture")
                    if (o.outWidth > DashPack.MAX_IMAGE_SIDE || o.outHeight > DashPack.MAX_IMAGE_SIDE) {
                        return Result.Failed("$name is larger than ${DashPack.MAX_IMAGE_SIDE} px")
                    }
                    sizes[name] = o.outWidth to o.outHeight
                }
                // All the pictures decoded add up in memory (4 bytes a pixel): a small zip can still ask for gigabytes.
                // A dash only ever needs one of the two versions, so each is counted on its own.
                if (listOfNotNull(pack.wideImages, pack.portrait?.images).any { set -> !DashPackBudget.withinBudget(set.mapNotNull { sizes[it] }) }) return Result.Failed("the pictures are too big in total")
            }
            val target = File(root, pack.id)
            if (external && !replace) get(ctx, pack.id)?.let { return Result.Failed("already installed", it) }
            if (keepOriginal) zipFile.copyTo(File(staging, ORIGINAL), overwrite = true)
            val replaced = target.exists()
            // The new one goes in first and the old one is removed after: rename the old aside, the new into place,
            // delete the old; if the new can't be put in place the old comes back.
            val aside = File(root, ".old-${System.nanoTime()}")
            if (replaced && !target.renameTo(aside)) return Result.Failed("can't save the design")
            if (!staging.renameTo(target)) {
                if (replaced) aside.renameTo(target)
                return Result.Failed("can't save the design")
            }
            if (replaced) aside.deleteRecursively()
            target.setLastModified(System.currentTimeMillis())
            invalidate()
            LogBus.log("[DASHPACK] ${if (replaced) "updated" else "imported"} ${pack.id} v${pack.version} (${pack.images.size} pictures)")
            return Result.Ok(Installed(pack, target), replaced)
        } catch (e: TooBig) {
            return Result.Failed("a file inside is too big")
        } catch (e: OutOfMemoryError) {
            return Result.Failed("not enough memory to read the design")
        } catch (e: Exception) {
            return Result.Failed("not a valid design file (${e.javaClass.simpleName})")
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /** What a crash in the middle of an import or a replace left: folders starting with a dot, over a day old. */
    private fun cleanLeftovers(root: File) {
        val now = System.currentTimeMillis()
        root.listFiles()?.filter { it.isDirectory && (it.name.startsWith(".staging-") || it.name.startsWith(".old-")) }
            ?.filter { now - it.lastModified() > 24L * 60 * 60 * 1000 }
            ?.forEach { it.deleteRecursively() }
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
        synchronized(bitmaps) { bitmaps.clear(); failedAt.clear() }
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

    /**
     * A copy of the original file under cache/share/ (served by the FileProvider), named after the pack. Up to 16 MB:
     * call off the UI thread. Older copies of designs (more than an hour) are deleted; the one just made, never.
     */
    fun shareCopy(ctx: Context, id: String): File? {
        val src = File(File(dir(ctx), id), ORIGINAL)
        if (!src.isFile) return null
        val share = File(ctx.cacheDir, "share").apply { mkdirs() }
        val out = File(share, "$id.${DashPack.FILE_EXT}")
        src.copyTo(out, overwrite = true)
        val now = System.currentTimeMillis()
        share.listFiles()?.filter { it.isFile && it.name.endsWith(".${DashPack.FILE_EXT}") }?.forEach {
            if (DashPackBudget.staleShare(it.lastModified(), now, it.name == out.name)) it.delete()
        }
        return out
    }

    // ── pictures ────────────────────────────────────────────────────────────────────────────

    private val bitmaps = HashMap<String, Bitmap?>()

    /** 2.6.1 · memory warning ([MemWatch]): let the decoded pictures go (decoded again when drawn). */
    fun trimMemory() { synchronized(bitmaps) { bitmaps.clear(); failedAt.clear() } }

    private val recent = ArrayList<String>()
    /** The design the dash is drawing ([Installed.stamp]): looking at others does not throw its pictures away. */
    @Volatile var onDash: String? = null
    /** Pictures that failed to decode, and when: tried again after [DashPackBudget.RETRY_MS], not remembered for ever. */
    private val failedAt = HashMap<String, Long>()

    /** Decoded picture of an installed pack (kept while the pack is in use; null when it can't be read). */
    fun bitmap(inst: Installed, name: String): Bitmap? {
        val key = inst.stamp + "/" + name
        synchronized(bitmaps) {
            bitmaps[key]?.let { return it }
            val now = android.os.SystemClock.elapsedRealtime()
            if (!DashPackBudget.mayRetry(failedAt[key], now)) return null
            // The pack on the dash and the one being looked at in the list: drop the pictures of any other.
            if (recent.firstOrNull() != inst.stamp) { recent.remove(inst.stamp); recent.add(0, inst.stamp); while (recent.size > 2) recent.removeAt(2) }
            val keep = DashPackBudget.keep(onDash, recent)
            val other = bitmaps.keys.filter { k -> keep.none { k.startsWith("$it/") } }
            other.forEach { bitmaps.remove(it) }   // not recycled: another thread may still draw with it
            var bmp: Bitmap? = null
            val lowMemory = try { bmp = decode(inst, name); false } catch (_: OutOfMemoryError) { true }
            if (lowMemory) {
                // Low memory: let the other pictures go and try once more before giving up for a while.
                bitmaps.clear()
                bmp = try { decode(inst, name) } catch (_: OutOfMemoryError) { null }
            }
            if (bmp != null) { bitmaps[key] = bmp; failedAt.remove(key) } else failedAt[key] = now
            return bmp
        }
    }

    private fun decode(inst: Installed, name: String): Bitmap? = try {
        BitmapFactory.decodeFile(inst.file(name).path, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    } catch (_: Exception) { null }
}
