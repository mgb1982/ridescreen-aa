// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Where the rider's photo for group rides comes from. */
enum class GroupPhotoSource { BIKE, CUSTOM, NONE }

/**
 * Pure rules of the nickname and photo a rider shows in a group ride (server: docs/GROUP-RIDES.md, "Nickname and
 * photo"). The two routes exist only on a server that lists them in `caps`; on any other they answer 404, and 404s
 * count against this phone as failed attempts, so nothing here is sent before `caps` says so.
 */
object GroupProfileLogic {
    const val CAP_ME = "me"
    const val CAP_AV = "av"
    /** Longest photo the server takes, in base64 characters. */
    const val AV_MAX_B64 = 8000
    /** Side of the square photo sent (px). */
    const val AV_SIDE = 96
    /** The server takes one profile change every 5 s; a little more, for the clocks. */
    const val ME_GAP_MS = 6_000L

    /** Body of /me: only what changes. `avatarB64` "" removes the photo, null leaves it as it is. */
    fun meBody(display: String?, avatarB64: String?): JSONObject = JSONObject().apply {
        if (display != null) put("display", display)
        if (avatarB64 != null) put("av", avatarB64)
    }

    fun avBody(id: String): JSONObject = JSONObject().put("id", id)

    /** A photo as the server takes it: base64 of a JPEG, within the size. */
    fun isSendable(b64: String): Boolean = b64.length in 16..AV_MAX_B64 && b64.length % 4 == 0 && b64.startsWith("/9j/")

    /** Answer of /av: (revision, base64), or null when that rider has no photo or the answer is not what we expect. */
    fun parseAv(text: String?): Pair<String, String>? {
        val o = try { JSONObject(text ?: return null) } catch (_: Exception) { return null }
        val rev = o.opt("rev") as? String ?: return null
        val av = o.opt("av") as? String ?: return null
        return if (isSendable(av)) rev to av else null
    }

    /** What identifies my profile as last sent: a change in it means /me has to be called again. */
    fun signature(display: String, source: GroupPhotoSource, photoStamp: Long): String = "$display|$source|$photoStamp"

    /**
     * The next member whose photo has to be fetched: one whose revision is not the one held, never me (mine is on this
     * phone), never one that already failed for that revision.
     */
    fun nextToFetch(members: List<GroupMember>, you: String?, held: Map<String, String>, failed: Set<String>): GroupMember? =
        members.firstOrNull { m ->
            val rev = m.avatarRev
            m.id != you && m.state != GroupMemberState.LEFT && rev != null && held[m.id] != rev && "${m.id}|$rev" !in failed
        }

    /** The largest side a photo from another rider may claim (px): ours are 96. */
    const val AV_MAX_SIDE = 512

    fun isSmallPicture(width: Int, height: Int): Boolean = width in 1..AV_MAX_SIDE && height in 1..AV_MAX_SIDE

    enum class MeNext { DONE, RETRY, STOP }

    /**
     * What to do after /me. A photo the server refuses or that does not fit is not sent again (DONE: until the rider
     * changes something); a group that has used up its profile changes gets no more (STOP); anything else is tried
     * again later.
     */
    fun afterMe(status: Int, error: String?): MeNext = when {
        status in 200..299 || status == 400 || status == 413 -> MeNext.DONE
        status == 429 && error == "profile_limit" -> MeNext.STOP
        else -> MeNext.RETRY
    }

    /** JPEG quality steps tried until the photo fits. */
    val QUALITIES = listOf(75, 60, 45, 30)
}

/** The rider's own choice (kept on this phone) and the pictures of the others (memory only, for the life of the group). */
object GroupProfile {
    private const val PREFS = "group_ride_ui"
    private const val KEY_SOURCE = "photo_source"
    private const val FILE = "group_avatar.jpg"

    /**
     * No photo until the rider picks one: the privacy text says the photo is sent "only if you choose it". The choice
     * is remembered for the next rides.
     */
    fun source(ctx: Context): GroupPhotoSource =
        runCatching { GroupPhotoSource.valueOf(prefs(ctx).getString(KEY_SOURCE, null) ?: "NONE") }.getOrDefault(GroupPhotoSource.NONE)

    fun setSource(ctx: Context, s: GroupPhotoSource) = prefs(ctx).edit().putString(KEY_SOURCE, s.name).apply()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun customFile(ctx: Context) = File(ctx.filesDir, FILE)

    /** The photo of the bike in use in the garage, else of the first bike that has one. */
    fun bikePhotoPath(ctx: Context): String? {
        val bikes = BikeMemory.devices(ctx)
        val current = BikeMemory.lastRaw(ctx)
        return (bikes.firstOrNull { it.raw == current }?.photoPath ?: bikes.firstOrNull { it.photoPath != null }?.photoPath)
            ?.takeIf { File(it).exists() }
    }

    /** The file my photo comes from now, or null for none. */
    private fun ownFile(ctx: Context): File? = when (source(ctx)) {
        GroupPhotoSource.NONE -> null
        GroupPhotoSource.CUSTOM -> customFile(ctx).takeIf { it.exists() }
        GroupPhotoSource.BIKE -> bikePhotoPath(ctx)?.let { File(it) }
    }

    /** Changes when the picture behind my choice changes (another file, or the same one rewritten). */
    fun stamp(ctx: Context): Long = ownFile(ctx)?.let { it.lastModified() xor it.path.hashCode().toLong() } ?: 0L

    /** A picture picked by the rider becomes the custom photo (already cut to a small square: nothing bigger is kept). */
    fun importCustom(ctx: Context, uri: Uri): Boolean = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        val decoded = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
        val degrees = try {
            ctx.contentResolver.openInputStream(uri)?.use {
                when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        if (decoded == null) false else {
            val square = square(decoded, 384, degrees)
            // Written to a temp file and renamed, so a reader never sees a half-written photo.
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            val saved = tmp.renameTo(customFile(ctx)) || run { customFile(ctx).delete(); tmp.renameTo(customFile(ctx)) }
            if (saved) setSource(ctx, GroupPhotoSource.CUSTOM)
            saved
        }
    } catch (_: Exception) { false }

    /** My photo as shown on this phone, or null. */
    fun ownBitmap(ctx: Context): Bitmap? = ownFile(ctx)?.let { f ->
        runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull()?.let { square(it, GroupProfileLogic.AV_SIDE * 2, 0f) }
    }

    /** My photo as it is sent: a 96 px JPEG in base64 that fits the server's limit; "" for none. */
    fun ownBase64(ctx: Context): String {
        val f = ownFile(ctx) ?: return ""
        val bmp = runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() ?: return ""
        val small = square(bmp, GroupProfileLogic.AV_SIDE, 0f)
        for (q in GroupProfileLogic.QUALITIES) {
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, q, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            if (GroupProfileLogic.isSendable(b64)) return b64
        }
        return ""
    }

    fun decode(b64: String): Bitmap? = try {
        // Bytes from another rider through the server, which only checks how they begin and end: look at the size
        // the picture claims before decoding it, and decode nothing that is not a small one.
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (GroupProfileLogic.isSmallPicture(bounds.outWidth, bounds.outHeight)) BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
    } catch (_: Exception) { null }

    /** Centre square of [src] scaled to [side], turned by [degrees]. */
    private fun square(src: Bitmap, side: Int, degrees: Float): Bitmap {
        val s = minOf(src.width, src.height)
        val m = Matrix().apply { postScale(side.toFloat() / s, side.toFloat() / s); if (degrees != 0f) postRotate(degrees) }
        return Bitmap.createBitmap(src, (src.width - s) / 2, (src.height - s) / 2, s, s, m, true)
    }

    /** [src] cut to a circle of [px] pixels, for the list and the map. */
    fun circle(src: Bitmap, px: Int): Bitmap {
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(px.toFloat() / src.width, px.toFloat() / src.height) })
        }
        Canvas(out).drawCircle(px / 2f, px / 2f, px / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
        return out
    }
}
