// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (OpenCfMoto fork). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * v2.4 · Full backup of this phone's RideScreen AA: every setting (all SharedPreferences), trips,
 * places, garage, and the rest of the app's files and databases — one .zip the rider keeps
 * (before a system update, a reset or a new phone). Unlike [SettingsBackup] it is personal and
 * complete: it **does include** the bike Wi‑Fi password, keyless code/McuID and contacts, so it
 * must stay with the rider. Files over [MAX_FILE] (offline map packs) are skipped and counted.
 *
 * Restore overwrites the app's data with the zip and restarts the app.
 */
object FullBackup {
    private const val FORMAT = "ridescreen.fullbackup"
    private const val VERSION = 1
    private const val MAX_FILE = 100L * 1024 * 1024
    private const val MAX_MANIFEST = 256 * 1024
    private val ROOTS = listOf("shared_prefs", "files", "databases")

    data class Result(val ok: Boolean, val message: String)

    fun suggestedFileName(): String =
        "RideScreenAA-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".zip"

    fun export(ctx: Context, out: OutputStream): Result {
        val data = File(ctx.applicationInfo.dataDir)
        var files = 0; var bytes = 0L; var skipped = 0
        ZipOutputStream(out.buffered()).use { zip ->
            val manifest = JSONObject()
                .put("format", FORMAT).put("version", VERSION)
                .put("appVersion", BuildConfig.VERSION_NAME).put("versionCode", BuildConfig.VERSION_CODE)
                .put("exportedAt", System.currentTimeMillis())
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (root in ROOTS) {
                val dir = File(data, root)
                if (!dir.isDirectory) continue
                dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    if (f.length() > MAX_FILE) { skipped++; return@forEach }
                    val rel = root + "/" + f.relativeTo(dir).invariantSeparatorsPath
                    zip.putNextEntry(ZipEntry(rel).apply { time = f.lastModified() })
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    files++; bytes += f.length()
                }
            }
        }
        LogBus.log("[BACKUP] full backup written: $files files, ${bytes / 1024} KB" + if (skipped > 0) ", $skipped large file(s) skipped" else "")
        val mb = String.format(Locale.getDefault(), "%.1f", bytes / 1048576.0)
        val res = ctx.resources
        return Result(true, res.getQuantityString(R.plurals.fmt_backup_saved, files, files, mb) +
            if (skipped > 0) " " + res.getQuantityString(R.plurals.fmt_backup_skipped, skipped, skipped) else "")
    }

    /** At most [max] bytes of the current zip entry (a manifest is a few hundred bytes; a bogus one must not fill the memory). */
    private fun readCapped(zip: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (out.size() < max) {
            val n = zip.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private val inspectIo = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "backup-inspect").apply { isDaemon = true } }

    /**
     * [inspect] off the main thread (the picked file can be on a cloud provider and slow or hang).
     * [onDone] runs on the main thread, and only while [alive] says the screen is still there.
     */
    fun inspectAsync(ctx: Context, uri: Uri, alive: () -> Boolean, onDone: (Pair<JSONObject?, String?>) -> Unit) {
        val app = ctx.applicationContext
        inspectIo.execute {
            val r = try { inspect(app, uri) } catch (e: Throwable) { null to "Can't read the backup: ${e.message}" }
            android.os.Handler(android.os.Looper.getMainLooper()).post { if (alive()) onDone(r) }
        }
    }

    /** Checks the zip is one of ours and returns its manifest (or an error). */
    fun inspect(ctx: Context, uri: Uri): Pair<JSONObject?, String?> = try {
        ctx.contentResolver.openInputStream(uri).use { input ->
            if (input == null) return null to "Can't open the file"
            ZipInputStream(input.buffered()).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    if (e.name == "manifest.json") {
                        val m = JSONObject(readCapped(zip, MAX_MANIFEST).toString(Charsets.UTF_8))
                        return if (m.optString("format") == FORMAT) m to null else null to "Not a RideScreen AA full backup"
                    }
                    e = zip.nextEntry
                }
            }
        }
        null to "Not a RideScreen AA full backup (no manifest)"
    } catch (e: Exception) { null to "Can't read the backup: ${e.message}" }

    /**
     * Unpacks the whole backup aside; nothing of the app changes yet, so a broken or cut zip leaves it as it was.
     * The caller restarts the app, and [applyPending] puts everything in place before any setting is read.
     * Off the main thread.
     */
    fun restore(ctx: Context, uri: Uri): Result {
        val data = File(ctx.applicationInfo.dataDir).canonicalFile
        val (manifest, error) = inspect(ctx, uri)
        if (manifest == null) return Result(false, error ?: "Not a backup")
        val files = ctx.contentResolver.openInputStream(uri).use { input ->
            stage(input ?: return Result(false, "Can't open the file"), data)
        }
        LogBus.log("[BACKUP] full backup ready to restore: $files files (from ${manifest.optString("appVersion")})")
        return Result(true, "Restored $files files from the backup of ${manifest.optString("appVersion")}. The app restarts now.")
    }

    private const val STAGE = "restore_new"
    private const val READY = "READY"

    /** Unpacks the zip next to the app's data and marks it as complete. Throws, leaving nothing, if anything fails. */
    internal fun stage(input: java.io.InputStream, data: File): Int {
        val dir = File(data, STAGE)
        dir.deleteRecursively()
        var files = 0
        try {
            ZipInputStream(input.buffered()).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    val name = e.name
                    if (!e.isDirectory && ROOTS.any { name.startsWith("$it/") }) {
                        val target = File(dir, name).canonicalFile
                        // Never write outside the folder.
                        if (target.path.startsWith(dir.canonicalPath + File.separator)) {
                            target.parentFile?.mkdirs()
                            target.outputStream().use { zip.copyTo(it) }
                            files++
                        }
                    }
                    e = zip.nextEntry
                }
            }
            if (files == 0) throw java.io.IOException("empty backup")
            File(dir, READY).writeText("1")
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        return files
    }

    /**
     * At the start of the app, before any setting is read: puts a complete unpacked backup in place, file by file.
     * If the phone dies half way, the next start goes on with the files that are left.
     */
    fun applyPending(data: File) {
        val dir = File(data, STAGE)
        if (!dir.isDirectory) return
        if (!File(dir, READY).exists()) { dir.deleteRecursively(); return }
        for (root in ROOTS) File(dir, root).walkTopDown().filter { it.isFile }.toList().forEach { f ->
            val target = File(data, f.relativeTo(dir).path)
            target.parentFile?.mkdirs()
            // The journal of the database being replaced must not be applied to the new one.
            if (root == "databases" && SIDE.none { f.name.endsWith(it) }) {
                for (x in SIDE) if (!File(f.path + x).exists()) File(target.path + x).delete()
            }
            if (root == "shared_prefs") File(target.path + ".bak").delete()
            java.nio.file.Files.move(f.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        File(dir, READY).delete()
        dir.deleteRecursively()
    }

    private val SIDE = listOf("-wal", "-shm", "-journal")

    /** Restart cleanly so every screen and service reads the restored data. */
    fun restart(ctx: Context) {
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let { i ->
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ctx.startActivity(i)
        }
        Runtime.getRuntime().exit(0)
    }
}
