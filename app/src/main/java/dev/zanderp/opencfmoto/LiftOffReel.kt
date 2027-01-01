// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.Canvas
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * The pictures of a reel on their way to the dash, in order and each at its time. Painted one for each that the dash asks
 * for, "Lift-off" reached it 8 or 9 times a second, because every picture had to go through the whole phone before the next;
 * taken from here it gets all that it asks for. No Android types, so that it can be tested.
 */
internal class ReelFeed(val fps: Int, private val clock: () -> Long) {
    private val lock = Object()
    private val units = ArrayList<ByteArray>()
    private val at = ArrayList<Long>()
    /** A dash that asks a little faster than the reel goes is not made to wait. */
    private val step = 1000.0 / fps * 0.94
    private var due = 0.0
    private var firstAt = 0L
    private var lastAt = 0L
    private var bytes = 0L
    @Volatile var served = 0
        private set
    /** Every picture is made. */
    @Volatile var complete = false
        private set
    /** Times the dash asked for one that was not made yet, and the longest it has gone without a new one. */
    @Volatile var starved = 0
        private set
    @Volatile var longestGap = 0L
        private set

    val size: Int get() = synchronized(lock) { units.size }
    val kilobytes: Long get() = bytes / 1024
    val over: Boolean get() = synchronized(lock) { complete && served >= units.size }
    /** It is about to end: what comes after it gets painted now, with nobody looking yet. */
    val ending: Boolean get() = left(ENDING)
    /** The last ones are going out: what comes after the reel has to be made into video now. */
    val handing: Boolean get() = left(HANDING)
    private fun left(n: Int) = synchronized(lock) { complete && units.size - served <= n }
    /** The moment of the last picture made. */
    val made: Long get() = synchronized(lock) { at.lastOrNull() ?: 0L }
    val rate: Double get() = synchronized(lock) { if (served < 2 || lastAt <= firstAt) 0.0 else (served - 1) * 1000.0 / (lastAt - firstAt) }
    val idleMs: Long get() = synchronized(lock) { if (served == 0) 0L else clock() - lastAt }

    fun add(ms: Long, unit: ByteArray) = synchronized(lock) { units += unit; at += ms; bytes += unit.size; lock.notifyAll() }
    fun finish() = synchronized(lock) { complete = true; lock.notifyAll() }

    /** The moment of the film that is on the dash. */
    fun now(): Long = synchronized(lock) { if (served == 0) 0L else at[served - 1] + (clock() - lastAt).coerceIn(0L, 1000L / fps) }

    /** The next one, waited for at most [timeoutMs]; null when it is not made, or when there are no more ([over]). */
    fun next(timeoutMs: Long): ByteArray? = synchronized(lock) {
        val until = clock() + timeoutMs
        var hungry = false
        while (true) {
            val t = clock()
            if (served < units.size && (served == 0 || t >= due)) {
                if (served == 0) { firstAt = t; due = t.toDouble() } else longestGap = maxOf(longestGap, t - lastAt)
                // Late by a lot, the time lost is lost: it does not run to catch up.
                due = (if (t - due > 2 * step) t.toDouble() else due) + step
                lastAt = t
                return units[served++]
            }
            if (served >= units.size) { if (complete) return null; if (!hungry) { hungry = true; starved++ } }
            val left = until - t
            if (left <= 0) return null
            lock.wait(if (served < units.size) minOf(left, maxOf(1L, Math.ceil(due - t).toLong())) else left)
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    companion object {
        const val ENDING = 14
        const val HANDING = 4
        /** How many a second the next reel should have for a dash that took this one at [rate]. */
        fun fpsAfter(fps: Int, rate: Double): Int = when {
            rate <= 0 -> fps
            rate < fps * 0.93 -> Math.floor(rate).toInt()
            rate >= fps -> fps + 1
            else -> fps
        }.coerceIn(8, LiftOffPlan.FPS)
    }
}

/**
 * "Lift-off" turned into video before it is seen, by the phone's graphics chip and its video encoder, as fast as they go and
 * with every picture exactly at its time. [paint] draws the film at a moment; [gate] says, for the moment that is next and
 * how far ahead of the dash it is, whether it can be painted yet; it ends at [endMs], which may move on while it is made.
 */
internal class LiftOffReel(
    val w: Int, val h: Int, fps: Int, private val format: MediaFormat, private val firstMs: Double,
    private val endMs: () -> Long, private val gate: (Long, Long) -> Boolean, private val paint: (Canvas, Long) -> Unit,
) {
    val feed = ReelFeed(fps, SystemClock::uptimeMillis)
    @Volatile var failed = false
        private set
    @Volatile private var cancelled = false
    @Volatile private var painted = 0
    @Volatile private var workMs = 0L
    /** The pipeline that is giving it to a dash. */
    @Volatile var server: VideoPipeline? = null
    /** What [server] has done about its end: 1 = the picture after it is asked for, 2 = it is being made into video. */
    @Volatile var step = 0
    /** The scene it is painted with. */
    @Volatile var shown: () -> LiftOffScene? = { null }
    private val frameMs = 1000.0 / fps
    private val all: Int get() = (endMs() / frameMs).toInt()
    /** It can begin: what is left will be made before it is needed. */
    val ready: Boolean get() = !failed && (feed.complete || (painted > 0 && LiftOffPlan.ready(painted, all, workMs.toDouble() / painted, 0, feed.fps)))

    fun start() = Thread({
        val t0 = SystemClock.elapsedRealtime()
        try {
            Desk().use { d ->
                d.open()
                var i = 0
                while (!cancelled) {
                    val ms = Math.round(firstMs + i * frameMs)
                    if (ms >= endMs()) break
                    if (!gate(ms, if (feed.served == 0) Long.MAX_VALUE else ms - feed.now())) { d.drain(false); Thread.sleep(25); continue }
                    val t = SystemClock.elapsedRealtime()
                    d.picture(ms)
                    workMs += SystemClock.elapsedRealtime() - t
                    painted = ++i
                }
                if (!cancelled) d.finish()
            }
            if (!cancelled) {
                check(feed.size > 0) { "nothing came out" }
                feed.finish()
                LogBus.log("[LIFTOFF] reel ready: ${feed.size} of $painted pictures at ${feed.fps}/s, ${if (painted > 0) workMs / painted else 0} ms each, ${feed.kilobytes} KB, in ${SystemClock.elapsedRealtime() - t0} ms")
            }
        } catch (e: Throwable) {
            if (!cancelled) { failed = true; LogBus.log("[LIFTOFF] no reel after $painted pictures: $e") }
        }
    }, "liftoff-reel").apply { isDaemon = true }.start()

    fun cancel() { cancelled = true }

    /** Where it is painted: a canvas of the graphics chip, its picture with its time on it, and the encoder. All on one thread. */
    private inner class Desk : AutoCloseable {
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        private lateinit var input: Surface
        private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private lateinit var context: android.opengl.EGLContext
        private lateinit var window: android.opengl.EGLSurface
        private var program = 0
        private lateinit var texture: SurfaceTexture
        private lateinit var sheet: Surface
        private val turn = FloatArray(16)
        private val come = Semaphore(0)
        private val ear = HandlerThread("liftoff-sheet").apply { start() }
        private val info = MediaCodec.BufferInfo()
        private var head: ByteArray? = null

        /** Apart from the making of it: what it took is given back by [close] if the phone refuses halfway. */
        fun open() {
            try { codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) } catch (e: Exception) {
                codec.reset()
                format.removeKey(MediaFormat.KEY_PROFILE); format.removeKey(MediaFormat.KEY_LEVEL)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            input = codec.createInputSurface()
            codec.start()
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "no EGL" }
            val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val wanted = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE)
            check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, v, 0) && v[0] > 0) { "no EGL config" }
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            window = EGL14.eglCreateWindowSurface(display, configs[0], input, intArrayOf(EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, window, window, context)) { "EGL 0x${Integer.toHexString(EGL14.eglGetError())}" }
            program = program()
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texture = SurfaceTexture(ids[0]).apply { setDefaultBufferSize(w, h); setOnFrameAvailableListener({ come.release() }, Handler(ear.looper)) }
            for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GLES20.GL_LINEAR)
            for (p in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GLES20.GL_CLAMP_TO_EDGE)
            sheet = Surface(texture)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glUseProgram(program)
            val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            quad.position(0)
            val a = GLES20.glGetAttribLocation(program, "p")
            GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 8, quad)
            GLES20.glEnableVertexAttribArray(a)
        }

        fun picture(ms: Long) {
            val c = sheet.lockHardwareCanvas()
            try { paint(c, ms) } finally { sheet.unlockCanvasAndPost(c) }
            check(come.tryAcquire(2, TimeUnit.SECONDS)) { "the picture of $ms ms did not come" }
            texture.updateTexImage()
            texture.getTransformMatrix(turn)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, turn, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, window, ms * 1_000_000)
            drain(false)
            check(EGL14.eglSwapBuffers(display, window)) { "EGL 0x${Integer.toHexString(EGL14.eglGetError())}" }
            drain(false)
        }

        fun finish() { codec.signalEndOfInputStream(); drain(true) }

        /** Takes what the encoder has ready; [toEnd] = until it has nothing more. */
        fun drain(toEnd: Boolean) {
            val until = SystemClock.elapsedRealtime() + 3_000
            while (true) {
                val k = codec.dequeueOutputBuffer(info, if (toEnd) 10_000 else 0)
                if (k < 0) { if (k == MediaCodec.INFO_TRY_AGAIN_LATER && (!toEnd || SystemClock.elapsedRealtime() > until)) return; continue }
                val b = codec.getOutputBuffer(k)
                if (b != null && info.size > 0) {
                    b.position(info.offset); b.limit(info.offset + info.size)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) head = ByteArray(info.size).also { b.get(it) }
                    else {
                        val n = info.size
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        feed.add(info.presentationTimeUs / 1000, EncodedFrame.assemble(if (key) head else null, n) { to, off -> b.get(to, off, n) })
                    }
                }
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                codec.releaseOutputBuffer(k, false)
                if (end) return
            }
        }

        private fun program(): Int {
            fun shader(type: Int, text: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, text); GLES20.glCompileShader(it) }
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 p; uniform mat4 m; varying vec2 t; void main() { gl_Position = vec4(p, 0.0, 1.0); t = (m * vec4(p * 0.5 + 0.5, 0.0, 1.0)).xy; }"))
            GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 t; uniform samplerExternalOES s; void main() { gl_FragColor = vec4(texture2D(s, t).rgb, 1.0); }"))
            GLES20.glLinkProgram(p)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "no program: ${GLES20.glGetProgramInfoLog(p)}" }
            return p
        }

        override fun close() {
            for (end in listOf<() -> Unit>({ sheet.release() }, { texture.release() }, { ear.quitSafely() },
                { EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) },
                { EGL14.eglDestroySurface(display, window) }, { EGL14.eglDestroyContext(display, context) }, { EGL14.eglReleaseThread() },
                { codec.stop() }, { codec.release() }, { input.release() })) try { end() } catch (_: Exception) {}
        }
    }

    companion object {
        /** As the encoder of the map has it: a dash that takes the one takes the other. */
        fun format(ctx: android.content.Context, w: Int, h: Int): MediaFormat {
            val bike = BikeProfileHolder.active
            return MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, MapVideoTuning.bitrate(VideoPrefs.bitrateFor(ctx, bike)))
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                setInteger(MediaFormat.KEY_FRAME_RATE, bike.videoFrameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, bike.videoIFrameIntervalSec)
                setInteger(MediaFormat.KEY_LATENCY, 1)
                if (bike.forceBaseline) {
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                    setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
                }
            }
        }
    }
}
