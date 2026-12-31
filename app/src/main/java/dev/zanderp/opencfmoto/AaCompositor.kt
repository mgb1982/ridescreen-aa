package dev.zanderp.opencfmoto

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLUtils
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * GPU fit/scale compositor for the Android Auto → bike video path.
 *
 * The AA video decoder renders into [inputSurface] (backed by a [SurfaceTexture]). Each decoded
 * frame is drawn — centered, on a black background — into the encoder's input surface (set later via
 * [setOutput], once the bike tells us its canvas size). This decouples the AA source resolution
 * (a fixed 16:9-ish landscape/portrait) from the differently-shaped bike canvas. The user's
 * [ScreenFit] preference chooses how: FILL (cover/crop), FIT (letterbox), or STRETCH (distort).
 *
 * [inputSurface] exists immediately (before the bike connects) so AA can reach steady video, which
 * is what triggers the bike hand-off in the first place. Until [setOutput] is called the render
 * thread just drains decoded frames (keeps AA flowing) without drawing anywhere.
 *
 * All GL work happens on a dedicated thread with the EGL context current. Based on the standard
 * SurfaceTexture→encoder pattern (Grafika).
 */
class AaCompositor(private val log: (String) -> Unit) {

    private val thread = HandlerThread("aa-compositor").apply { start() }
    private val handler = Handler(thread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE   // keeps a current surface before output exists
    private var windowSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowOf: Surface? = null                    // the encoder surface [windowSurface] was made on

    // Optional second render target: an in-app phone preview (HudViewActivity). The same decoded AA
    // frame is drawn — aspect-fit — into this surface so the rider can watch/drive the dash from the
    // phone. It's independent of the bike encoder output and works even before the bike links.
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    @Volatile private var previewW = 0
    @Volatile private var previewH = 0
    private var ppX = 0
    private var ppY = 0
    private var ppW = 0
    private var ppH = 0
    // AA source (decoder buffer) dims — the preview aspect-fits these; known from start(), independent
    // of whether the bike canvas (setOutput) is configured yet.
    @Volatile private var bufW = 0
    @Volatile private var bufH = 0

    private var program = 0
    private var aPosition = 0
    private var aTexCoord = 0
    private var uTexMatrix = 0
    private var uCrop = 0
    private var textureId = 0

    // Fraction of the coded AA frame that holds content (1.0 = whole frame). <1 when match-panel-aspect
    // margins are advertised: AA draws its UI into a sub-rect, so we sample only that region.
    @Volatile private var cropU = 1f
    @Volatile private var cropV = 1f
    private lateinit var surfaceTexture: SurfaceTexture

    /** Where the AA decoder renders. Valid after [start]. */
    @Volatile var inputSurface: Surface? = null
        private set

    // Output canvas (bike) + source (AA) dims; viewport is derived from these.
    @Volatile private var canvasW = 0
    @Volatile private var canvasH = 0
    @Volatile private var srcW = 0
    @Volatile private var srcH = 0
    @Volatile private var vpX = 0
    @Volatile private var vpY = 0
    @Volatile private var vpW = 0
    @Volatile private var vpH = 0
    @Volatile private var fitMode: ScreenFit = ScreenFit.FILL
    // Usable area after ScreenMargins, top-left origin (same convention as vpX/vpY and touch).
    @Volatile private var areaX = 0
    @Volatile private var areaY = 0
    @Volatile private var areaWpx = 0
    @Volatile private var areaHpx = 0
    /** "Fit to dash" screen open: draw a yellow frame around the usable area on the bike. */
    @Volatile private var calibrating = false

    private val texMatrix = FloatArray(16)

    // v2.4 · welcome / goodbye card: a bitmap shown on the dash INSTEAD of the AA frame for a few seconds
    // (it covers the usable area; the rest stays black). Built on the GL thread once the area is known.
    @Volatile private var cardUntil = 0L
    private var cardPending: Bitmap? = null
    private var cardTex = 0
    private var cardProg = 0
    private var cardPos = 0
    private var cardTc = 0
    private var cardSampler = 0
    private val cardQuad: FloatBuffer = ByteBuffer
        .allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            // Same positions as [quad]; v flipped because a Bitmap's first row is the TOP.
            put(floatArrayOf(
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f,
            ))
            position(0)
        }

    // v2.4 · live layer (custom dashboard): like a card that never ends and is rebuilt every
    // [LIVE_TICK_MS]. While it is set the Android Auto frames are still decoded (so audio / guidance keep
    // flowing and going back is instant) but they are not drawn: the encoder only sees the dashboard.
    @Volatile private var liveBuild: ((Int, Int) -> Bitmap?)? = null
    private var cardKeep = false
    /** The pending/shown bitmap covers the whole canvas (live dashboard), not the margin area (cards). */
    private var cardFullCanvas = false          // true: [cardPending] belongs to the caller (reused), don't recycle it
    private val LIVE_TICK_MS = 125L       // 8 fps: gauges don't need more, and a static scene is cheap to encode

    // A4 · [liveSig] returns what the dashboard would paint (already rounded). Same as last tick → no
    // redraw, no upload, no encode; still redrawn at least every [LIVE_FORCE_MS].
    @Volatile private var liveSig: (() -> Any?)? = null
    private var lastLiveSig: Any? = null
    private var lastLiveDrawMs = 0L
    private var liveForce = true
    private val LIVE_FORCE_MS = 2_000L

    // 2.5 · Android Auto window inside the custom dashboard: the live layer is drawn first, then the
    // latest Android Auto frame, aspect-fit (nothing cropped) into [AaWindowLayout.window]. Asked each
    // frame, so switching the dashboard design takes effect at once.
    @Volatile private var aaWindow: () -> Boolean = { false }
    /** [aaWindow] as of the last live tick (8 Hz): read every frame without touching the prefs. */
    @Volatile private var windowCached = false

    /** Turn the live layer on ([build] runs on the GL thread each tick) or off (null: back to Android Auto). */
    fun setLiveLayer(build: ((Int, Int) -> Bitmap?)?, sig: (() -> Any?)? = null, window: (() -> Boolean)? = null) {
        handler.post {
            aaWindow = window ?: { false }
            windowCached = try { window?.invoke() ?: false } catch (_: Exception) { false }
            handler.removeCallbacks(liveTick)
            liveSig = sig
            liveForce = true
            liveBuild = build
            if (build != null) {
                log("[DASHBOARD] live layer on (${1000 / LIVE_TICK_MS} fps)")
                liveTick.run()
            } else {
                log("[DASHBOARD] live layer off — back to Android Auto")
                cardKeep = false
                if (windowSurface != EGL14.EGL_NO_SURFACE) drawFrame()
            }
        }
    }

    private val liveTick = object : Runnable {
        override fun run() {
            val build = liveBuild ?: return
            windowCached = try { aaWindow() } catch (_: Exception) { false }
            if (showBuild == null && !linkIdle && canvasW > 0 && canvasH > 0 && windowSurface != EGL14.EGL_NO_SURFACE &&
                cardUntil <= android.os.SystemClock.uptimeMillis()) {
                // The dashboard fills the whole bike canvas: rider margins are for Android Auto, and
                // the area outside them would otherwise stay black (a bar on top on the 125X).
                val now = android.os.SystemClock.uptimeMillis()
                val sig = try { liveSig?.invoke()?.let { listOf(it, canvasW, canvasH) } } catch (_: Exception) { null }
                if (LiveRedraw.shouldDraw(sig, lastLiveSig, now - lastLiveDrawMs, liveForce, LIVE_FORCE_MS)) {
                    val bmp = try { build(canvasW, canvasH) } catch (e: Exception) { log("[DASHBOARD] draw failed: $e"); null }
                    if (bmp != null) {
                        cardPending = bmp; cardKeep = true; cardFullCanvas = true; drawFrame()
                        lastLiveSig = sig; lastLiveDrawMs = now; liveForce = false
                    }
                }
            }
            handler.postDelayed(this, LIVE_TICK_MS)
        }
    }

    // "Lift-off" ([LiftOff]): like the live layer but in motion, over it and over Android Auto. A card (a crash alert)
    // goes over it, and ends it.
    @Volatile private var showBuild: ((Int, Int) -> Bitmap?)? = null
    fun showNext() { if (showBuild != null) handler.post { handler.removeCallbacks(showTick); showTick.run() } }

    fun setShow(build: ((Int, Int) -> Bitmap?)?) {
        handler.post {
            handler.removeCallbacks(showTick)
            val was = showBuild != null
            showBuild = build
            if (build != null) showTick.run()
            else if (was) { cardKeep = false; liveForce = true; if (windowSurface != EGL14.EGL_NO_SURFACE) drawFrame() }
        }
    }

    private val showTick = object : Runnable {
        override fun run() {
            val build = showBuild ?: return
            val t0 = android.os.SystemClock.uptimeMillis()
            if (cardUntil <= t0 && canvasW > 0 && canvasH > 0 && windowSurface != EGL14.EGL_NO_SURFACE) {
                val bmp = try { build(canvasW, canvasH) } catch (e: Exception) { log("[LIFTOFF] draw failed: $e"); null }
                if (bmp != null) { cardPending = bmp; cardKeep = true; cardFullCanvas = true; drawFrame() }
            }
            handler.postDelayed(this, LiftOff.SLOWEST_MS)   // unless the dash asks before
        }
    }

    /**
     * 3.2 · cards are built off the compositor thread: the welcome and goodbye ones read the trips from disk. Two core
     * threads (with none, an unbounded queue never starts the second): the crash countdown must not wait behind them.
     */
    private val cardExec: java.util.concurrent.ExecutorService = java.util.concurrent.ThreadPoolExecutor(
        2, 2, 20L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue(),
    ) { r -> Thread(r, "aa-card").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }
    /** Only touched on the compositor thread: a card built for an older request (or one cleared meanwhile) is dropped. */
    private var cardSeq = 0

    /** Show a card on the dash for [ms]. [build] gets the usable area size and runs on a worker thread; only the finished bitmap is put on the GL thread. */
    fun showCard(ms: Long, build: (Int, Int) -> Bitmap?) {
        handler.post {
            if (canvasW == 0 || canvasH == 0 || windowSurface == EGL14.EGL_NO_SURFACE) {
                log("[CARD] dash output not ready — card skipped"); return@post
            }
            val w = if (areaWpx > 0) areaWpx else canvasW
            val h = if (areaHpx > 0) areaHpx else canvasH
            val seq = ++cardSeq
            try {
                cardExec.execute {
                    val bmp = try { build(w, h) } catch (e: Exception) { log("[CARD] build failed: $e"); null }
                        catch (e: OutOfMemoryError) { log("[CARD] build failed: out of memory"); null }
                    if (bmp != null) handler.post {
                        val nw = if (areaWpx > 0) areaWpx else canvasW
                        val nh = if (areaHpx > 0) areaHpx else canvasH
                        if (seq == cardSeq && nw == w && nh == h && windowSurface != EGL14.EGL_NO_SURFACE) presentCard(bmp, w, h, ms)
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {}
        }
    }

    private fun presentCard(bmp: Bitmap, w: Int, h: Int, ms: Long) {
        if (showBuild != null) LiftOff.stop("a notice")
        cardPending = bmp
        cardKeep = false
        cardFullCanvas = false
        val until = android.os.SystemClock.uptimeMillis() + ms
        cardUntil = until
        log("[CARD] showing ${w}x$h card for ${ms} ms")
        drawFrame()
        handler.postDelayed({
            if (cardUntil == until) { cardUntil = 0L; liveForce = true; log("[CARD] done — back to Android Auto"); drawFrame() }
        }, ms + 30)
    }

    /** Take the current card off the dash now (crash alert cancelled / sent). */
    fun clearCard() {
        handler.post {
            cardSeq++   // a card still being built must not appear after this
            if (cardUntil <= android.os.SystemClock.uptimeMillis()) return@post
            cardUntil = 0L; liveForce = true
            if (windowSurface != EGL14.EGL_NO_SURFACE) drawFrame()
        }
    }

    /** Draws the card / live dashboard bitmap into the rect ([rx],[ry],[rw],[rh]) of the current target
     *  (GL pixels, bottom-left origin). The bike canvas is (0,0,canvasW,canvasH); the phone preview
     *  mirrors the same picture scaled into its own rect. */
    private fun drawCard(rx: Int, ry: Int, rw: Int, rh: Int) {
        if (cardProg == 0) {
            cardProg = linkProgram(
                "attribute vec4 aPos; attribute vec2 aTc; varying vec2 vTc; void main(){ gl_Position=aPos; vTc=aTc; }",
                "precision mediump float; varying vec2 vTc; uniform sampler2D sTex; void main(){ gl_FragColor=texture2D(sTex,vTc); }",
            )
            cardPos = GLES20.glGetAttribLocation(cardProg, "aPos")
            cardTc = GLES20.glGetAttribLocation(cardProg, "aTc")
            cardSampler = GLES20.glGetUniformLocation(cardProg, "sTex")
            val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); cardTex = ids[0]
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cardTex)
        cardPending?.let { b ->
            cardPending = null
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
            if (!cardKeep) b.recycle()
        }
        val inArea = areaWpx > 0 && !cardFullCanvas
        val w = if (inArea) areaWpx else canvasW
        val h = if (inArea) areaHpx else canvasH
        val x = if (inArea) areaX else 0
        val y = if (inArea) canvasH - areaY - areaHpx else 0
        val sx = rw.toFloat() / canvasW
        val sy = rh.toFloat() / canvasH
        GLES20.glViewport(rx + (x * sx).toInt(), ry + (y * sy).toInt(), maxOf(1, (w * sx).toInt()), maxOf(1, (h * sy).toInt()))
        GLES20.glUseProgram(cardProg)
        cardQuad.position(0)
        GLES20.glVertexAttribPointer(cardPos, 2, GLES20.GL_FLOAT, false, 16, cardQuad)
        GLES20.glEnableVertexAttribArray(cardPos)
        cardQuad.position(2)
        GLES20.glVertexAttribPointer(cardTc, 2, GLES20.GL_FLOAT, false, 16, cardQuad)
        GLES20.glEnableVertexAttribArray(cardTc)
        GLES20.glUniform1i(cardSampler, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(cardPos)
        GLES20.glDisableVertexAttribArray(cardTc)
    }

    // Frame pacing (battery): the compositor throttles live AA frames to [minFrameIntervalMs] (set
    // from the user's PowerMode) so we don't GPU-composite + hardware-encode + Wi-Fi-transmit more
    // often than needed. A frame that arrives too soon is coalesced (its texture is still latched)
    // and flushed by the keep-alive tick, so no motion is lost — we just cap the rate.
    @Volatile private var hasContent = false
    @Volatile private var pendingFrame = false
    private var lastDrawMs = 0L
    /** When the next live frame may be drawn: a quota clock, so the cap is the real rate (see [onFrame]). */
    @Volatile private var nextDueMs = 0L
    @Volatile private var minFrameIntervalMs = 42L  // default 24 fps; overridden by setFrameCap()
    // A2 · the dash isn't pulling (link dropped): hold the encoder input at ~1 fps until it is back.
    @Volatile private var linkIdle = false
    private fun frameInterval(): Long = if (linkIdle) 1_000L else minFrameIntervalMs

    fun setLinkIdle(idle: Boolean) {
        if (linkIdle == idle) return
        linkIdle = idle
        nextDueMs = 0L   // the next frame is due at once: after a held link it could sit a second in the future
        log("[COMPOSITOR] ${if (idle) "link idle — encoder input held at 1 fps" else "link back — frame cap ${1000 / minFrameIntervalMs}fps"}")
    }

    // Keep-alive cadence. The tick is fast enough to promptly flush a coalesced trailing frame after
    // motion stops; the idle re-draw is deliberately slow — the bike only needs a frame every ~9s
    // (CLIENT_INFO socketTimeoutPeriodWifi) to stay connected, so re-encoding a *static* screen more
    // than ~twice a second is wasted heat. This is the big idle-power win over the old 15fps floor.
    private val KEEPALIVE_TICK_MS = 150L
    /** A frame this close to its due time is drawn rather than held for the next one. */
    private val DUE_SLACK_MS = 4L
    private val IDLE_REDRAW_MS = 2000L

    // Full-screen quad (triangle strip): pos.xy + tex.uv interleaved.
    private val quad: FloatBuffer = ByteBuffer
        .allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f,
            ))
            position(0)
        }

    /**
     * @param bufferW/bufferH when >0, size the SurfaceTexture for that capture buffer (mirror /
     *   single-app MediaProjection). When both are 0, use the active AA video spec + match-aspect
     *   crop (Android Auto path).
     */
    fun start(bufferW: Int = 0, bufferH: Int = 0) {
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                initEgl()
                initGl()
                val mirrorBuf = bufferW > 0 && bufferH > 0
                if (mirrorBuf) {
                    bufW = bufferW; bufH = bufferH
                    cropU = 1f; cropV = 1f
                } else {
                    val spec = BikeProfileHolder.aaVideo
                    bufW = spec.width; bufH = spec.height
                    // Match-aspect margins are known before AA starts, so the in-app Dash view preview is
                    // aspect-correct immediately (even before the bike connects / sets the bike canvas).
                    val m = BikeProfileHolder.aaContentMargins
                    cropU = ((spec.width - m.marginW).toFloat() / spec.width).coerceIn(0.05f, 1f)
                    cropV = ((spec.height - m.marginH).toFloat() / spec.height).coerceIn(0.05f, 1f)
                }
                surfaceTexture = SurfaceTexture(textureId)
                surfaceTexture.setDefaultBufferSize(bufW, bufH)
                surfaceTexture.setOnFrameAvailableListener({ handler.post { onFrame() } }, handler)
                inputSurface = Surface(surfaceTexture)
                handler.postDelayed(keepAlive, KEEPALIVE_TICK_MS)
                val kind = if (mirrorBuf) "mirror capture" else "AA decoder"
                log("[COMPOSITOR] ready (buffer size ${bufW}x${bufH}) — $kind input surface up (no output canvas yet)")
            } catch (e: Exception) {
                log("[COMPOSITOR] init failed: $e")
            } finally {
                latch.countDown()
            }
        }
        latch.await()
    }

    /**
     * Mirror / single-app capture: captured content resized — update the SurfaceTexture + fit math. The input surface has
     * its new size when this returns: call it before resizing the virtual display (see [CaptureSize]).
     */
    fun updateCaptureSize(w: Int, h: Int) {
        val cw = w.coerceAtLeast(2)
        val ch = h.coerceAtLeast(2)
        try {
            if (::surfaceTexture.isInitialized) surfaceTexture.setDefaultBufferSize(cw, ch)
        } catch (e: Exception) {
            log("[COMPOSITOR] capture size ${cw}x$ch refused: $e")
        }
        handler.post {
            try {
                bufW = cw; bufH = ch
                if (canvasW > 0 && canvasH > 0) {
                    srcW = cw; srcH = ch
                    computeViewport()
                    log("[COMPOSITOR] capture size → ${cw}x$ch → draw rect=${vpW}x$vpH @($vpX,$vpY)")
                    if (hasContent) drawFrame()
                }
            } catch (e: Exception) {
                log("[COMPOSITOR] updateCaptureSize failed: $e")
            }
        }
    }

    /** Point the compositor at the encoder's input surface, sized to the bike canvas. */
    fun setOutput(encoderSurface: Surface, cw: Int, ch: Int, sw: Int, sh: Int, fit: ScreenFit) {
        handler.post {
            try {
                // The same encoder with another size (the phone turned while mirroring): its surface stays. And one that
                // goes away must not be the current one, or it stays connected to the encoder and the next one is
                // refused: the dash got 12 pictures and then nothing (mirror logs of 9 and 10 Dec 2026).
                if (windowSurface == EGL14.EGL_NO_SURFACE || windowOf !== encoderSurface) {
                    if (windowSurface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                        EGL14.eglDestroySurface(eglDisplay, windowSurface)
                        windowSurface = EGL14.EGL_NO_SURFACE
                    }
                    val attrs = intArrayOf(EGL14.EGL_NONE)
                    windowSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, encoderSurface, attrs, 0) ?: EGL14.EGL_NO_SURFACE
                    windowOf = encoderSurface
                    if (windowSurface == EGL14.EGL_NO_SURFACE) log("[COMPOSITOR] no output surface (EGL 0x${Integer.toHexString(EGL14.eglGetError())}) — the dash gets no picture")
                }
                canvasW = cw; canvasH = ch; srcW = sw; srcH = sh; fitMode = fit
                ScreenMargins.canvasW = cw; ScreenMargins.canvasH = ch   // so the margins page can refuse ones that leave no room
                computeViewport()
                log("[COMPOSITOR] output set canvas=${cw}x$ch src=${sw}x$sh fit=$fit → draw rect=${vpW}x$vpH @($vpX,$vpY)")
            } catch (e: Exception) {
                log("[COMPOSITOR] setOutput failed: $e")
            }
        }
    }

    /**
     * Attach an in-app phone preview surface (from [dev.zanderp.opencfmoto.HudViewActivity]'s
     * SurfaceView). The decoded AA frame is drawn aspect-fit into it. Forces one immediate redraw so
     * the preview shows the current (possibly static) frame right away instead of waiting for motion.
     */
    fun setPreview(surface: Surface, w: Int, h: Int) {
        handler.post {
            try {
                if (previewSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                    EGL14.eglDestroySurface(eglDisplay, previewSurface)
                    previewSurface = EGL14.EGL_NO_SURFACE
                }
                previewSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0,
                )
                previewBlocked = false
                previewW = w; previewH = h
                computePreviewRect()
                // Never wait for the phone's screen: a swap that blocks here (screen busy or going off) also held
                // back the bike's picture, which is drawn on this same thread.
                EGL14.eglMakeCurrent(eglDisplay, previewSurface, previewSurface, eglContext)
                EGL14.eglSwapInterval(eglDisplay, 0)
                log("[COMPOSITOR] preview attached ${w}x$h → draw rect=${ppW}x$ppH @($ppX,$ppY)")
                if (hasContent) drawFrame()
            } catch (e: Exception) {
                log("[COMPOSITOR] setPreview failed: $e")
            }
        }
    }

    /** The preview SurfaceView changed size (rotation / layout). Recompute the fit rect. */
    fun updatePreviewSize(w: Int, h: Int) {
        handler.post {
            previewW = w; previewH = h
            computePreviewRect()
            if (hasContent && previewSurface != EGL14.EGL_NO_SURFACE) drawFrame()
        }
    }

    /** Set as soon as the phone preview is being taken away: no frame is drawn into it from then on. */
    @Volatile private var previewBlocked = false
    private val PREVIEW_DETACH_WAIT_MS = 250L

    /**
     * Detach the phone preview. Waits (at most [PREVIEW_DETACH_WAIT_MS]) until the GL thread has destroyed the EGL
     * surface, so the caller (surfaceDestroyed) can let Android release the Surface afterwards: Android asks for no use
     * of the Surface once that callback returns, so the wait stays, but short, and [previewBlocked] already stops any
     * new frame into it. (Before: up to 1 s of main thread if a swap was stuck.)
     */
    fun clearPreview() {
        previewBlocked = true   // at once, on the caller's thread: frames already queued behind this call skip the preview
        val latch = java.util.concurrent.CountDownLatch(1)
        val posted = handler.post {
            try {
                if (previewSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                    EGL14.eglDestroySurface(eglDisplay, previewSurface)
                }
            } catch (_: Exception) {
            } finally {
                previewSurface = EGL14.EGL_NO_SURFACE
                previewW = 0; previewH = 0
                previewMirror = false
                latch.countDown()
            }
        }
        if (!posted) return   // already released, and the preview with it
        try { latch.await(PREVIEW_DETACH_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) {}
    }

    /**
     * Aspect-fit the AA source into the preview surface ([previewW]x[previewH]). Uses the *usable*
     * area (coded frame minus match-aspect margins, i.e. scaled by [cropU]/[cropV]) so the in-app
     * Dash view matches what the compositor actually samples and isn't stretched.
     */
    private fun computePreviewRect() {
        if (previewW == 0 || previewH == 0 || bufW == 0 || bufH == 0) return
        val srcAspect = (bufW * cropU) / (bufH * cropV)
        val viewAspect = previewW.toFloat() / previewH
        if (srcAspect < viewAspect) {           // source narrower → fit height, bars left/right
            ppH = previewH; ppW = Math.round(previewH * srcAspect)
        } else {                                // source wider → fit width, bars top/bottom
            ppW = previewW; ppH = Math.round(previewW / srcAspect)
        }
        ppX = (previewW - ppW) / 2
        ppY = (previewH - ppH) / 2
    }

    /**
     * Inverse of the letterbox: map a point in the bike canvas (the surface whose size we reported to
     * the bike, [canvasW]x[canvasH]) to Android Auto source coordinates ([srcW]x[srcH]). Returns null
     * if the point falls in a black bar (outside the drawn AA rect).
     *
     * Note: a prior experiment added a coded-buffer center offset (buf−src)/2 for match-aspect
     * panels; that broke NK Adv touch (~+Y) even with Match off. Keep the v2.0.6 linear map until
     * FILL+margins gets a dedicated, gated fix.
     */
    fun mapCanvasToSource(cx: Int, cy: Int): Pair<Int, Int>? {
        if (vpW == 0 || vpH == 0 || srcW == 0 || srcH == 0) return null
        if (liveBuild != null && cardUntil <= android.os.SystemClock.uptimeMillis()) {
            // Custom dashboard on the dash: only a touch inside the Android Auto window goes to Android Auto.
            if (!windowOn() || canvasW <= 0 || canvasH <= 0) return null
            val place = windowPlacement(AaWindowLayout.active(canvasW, canvasH))
            return AaWindowLayout.windowToSource(place, srcW, srcH, cx, cy)
        }
        val rx = cx - vpX
        val ry = cy - vpY
        if (rx < 0 || ry < 0 || rx >= vpW || ry >= vpH) return null
        val sx = (rx.toLong() * srcW / vpW).toInt().coerceIn(0, srcW - 1)
        val sy = (ry.toLong() * srcH / vpH).toInt().coerceIn(0, srcH - 1)
        return sx to sy
    }

    /**
     * Derive the draw rectangle from the current [fitMode]. All three modes centre the rect, so the
     * inverse map in [mapCanvasToSource] stays a single linear transform regardless of mode:
     *  - [ScreenFit.FIT]     shrink to fully contain src (letterbox; rect ≤ canvas, black bars).
     *  - [ScreenFit.FILL]    grow to fully cover the canvas (rect ≥ canvas; edges clipped by GL).
     *  - [ScreenFit.STRETCH] rect = canvas exactly (ignores aspect).
     */
    private fun computeViewport() {
        if (canvasW == 0 || canvasH == 0 || srcW == 0 || srcH == 0) return
        // Inset by rider/profile screen margins so chrome (e.g. 800NK pull-down) stays black.
        // 3.2 · stored margins that leave no useful area (an old value, another dash) are not applied: the profile's default is.
        val m = ScreenMargins.applied(canvasW, canvasH)
        val mT = m[0].coerceIn(0, canvasH)
        val mB = m[1].coerceIn(0, canvasH - mT)
        val mL = m[2].coerceIn(0, canvasW)
        val mR = m[3].coerceIn(0, canvasW - mL)
        val areaW = (canvasW - mL - mR).coerceAtLeast(1)
        val areaH = (canvasH - mT - mB).coerceAtLeast(1)
        val srcAspect = srcW.toFloat() / srcH
        val areaAspect = areaW.toFloat() / areaH
        when (fitMode) {
            ScreenFit.STRETCH -> {
                vpW = areaW; vpH = areaH
            }
            ScreenFit.FIT -> {
                if (srcAspect < areaAspect) {
                    vpH = areaH; vpW = Math.round(areaH * srcAspect)
                } else {
                    vpW = areaW; vpH = Math.round(areaW / srcAspect)
                }
            }
            ScreenFit.FILL -> {
                if (srcAspect < areaAspect) {
                    vpW = areaW; vpH = Math.round(areaW / srcAspect)
                } else {
                    vpH = areaH; vpW = Math.round(areaH * srcAspect)
                }
            }
        }
        vpX = mL + (areaW - vpW) / 2
        vpY = mT + (areaH - vpH) / 2
        areaX = mL; areaY = mT; areaWpx = areaW; areaHpx = areaH
    }

    /** Live from the "Fit to dash" screen: change [ScreenFit] without reconnecting. */
    fun setFit(fit: ScreenFit) {
        handler.post {
            fitMode = fit
            computeViewport()
            if (hasContent) drawFrame()
            log("[COMPOSITOR] fit → $fit (live) draw rect=${vpW}x$vpH @($vpX,$vpY)")
        }
    }

    /** Show / hide the yellow calibration frame on the dash. */
    fun setCalibration(on: Boolean) {
        handler.post {
            calibrating = on
            if (hasContent) drawFrame()
        }
    }

    /** GL (bottom-left origin) frame around the usable area, drawn with scissored clears. */
    private fun drawCalibrationFrame() {
        if (canvasW == 0 || canvasH == 0 || areaWpx <= 0 || areaHpx <= 0) return
        val t = 4
        val x = areaX
        val y = canvasH - areaY - areaHpx
        val w = areaWpx
        val h = areaHpx
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(1f, 0.82f, 0.1f, 1f)
        fun bar(bx: Int, by: Int, bw: Int, bh: Int) {
            if (bw <= 0 || bh <= 0) return
            GLES20.glScissor(bx, by, bw, bh)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }
        bar(x, y + h - t, w, t)          // top
        bar(x, y, w, t)                  // bottom
        bar(x, y, t, h)                  // left
        bar(x + w - t, y, t, h)          // right
        // Arrow-ish tabs at each edge's midpoint so a partly hidden edge is still obvious.
        val tab = 24
        bar(x + w / 2 - tab, y + h - t - 10, tab * 2, 10)
        bar(x + w / 2 - tab, y + t, tab * 2, 10)
        bar(x + t, y + h / 2 - tab, 10, tab * 2)
        bar(x + w - t - 10, y + h / 2 - tab, 10, tab * 2)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    /**
     * Sample only [cu]x[cv] (fractions) of the coded AA frame — the usable content area when
     * match-panel-aspect margins are advertised. Crop is **centered** (see `uCrop` shader).
     * 1,1 = whole frame (default).
     */
    fun setSourceCrop(cu: Float, cv: Float) {
        handler.post {
            cropU = cu.coerceIn(0.05f, 1f)
            cropV = cv.coerceIn(0.05f, 1f)
            computePreviewRect()
            if (hasContent) drawFrame()
        }
    }

    /** Re-apply [ScreenMargins] after the rider changes them mid-session. */
    fun refreshMargins() {
        handler.post {
            computeViewport()
            if (hasContent) drawFrame()
            if (ScreenMargins.any) {
                log("[COMPOSITOR] screen margins: ${ScreenMargins.summary()}")
            }
        }
    }

    /**
     * The dash is waiting on a frame request and nothing new arrived (static screen, or a single-app
     * mirror whose app is not redrawing): paint the last picture again right now instead of waiting for
     * the 2 s keep-alive. The encoder turns an unchanged picture into a tiny P-frame.
     */
    fun redrawNow() {
        handler.post {
            if (hasContent && (windowSurface != EGL14.EGL_NO_SURFACE || previewSurface != EGL14.EGL_NO_SURFACE)) drawFrame()
        }
    }

    /** Set the live-frame cap (frames/sec) from the user's [dev.zanderp.opencfmoto.PowerMode]. */
    fun setFrameCap(fps: Int) {
        val clamped = fps.coerceIn(10, 60)
        minFrameIntervalMs = (1000L / clamped)
        nextDueMs = 0L
        log("[COMPOSITOR] frame cap → ${clamped}fps (min ${minFrameIntervalMs}ms/frame)")
    }

    private fun onFrame() {
        try {
            surfaceTexture.updateTexImage()
        } catch (e: Exception) {
            return
        }
        hasContent = true
        // Custom dashboard on the dash: the frame stays latched (decoder keeps flowing) but isn't drawn,
        // unless the dashboard has an Android Auto window (then it is drawn at the usual frame cap).
        if (showBuild != null) return
        if (liveBuild != null && cardUntil <= android.os.SystemClock.uptimeMillis() && !windowOn()) return
        // Throttle live frames to the power-mode cap. A too-soon frame is kept (texture already
        // latched above) and drawn by the keep-alive tick, so we cap the rate without losing motion.
        // "Time since the last draw ≥ interval" halves the rate when the source is a little faster than the
        // cap: Android Auto decodes at 30 fps (33 ms) and a 24 fps cap (41 ms) drew one frame in two, 16-18 fps
        // on the ride of 14 Dec 2026. A due time that advances by one interval per frame gives the cap itself.
        val now = android.os.SystemClock.uptimeMillis()
        val interval = frameInterval()
        if (now + DUE_SLACK_MS >= nextDueMs) {
            nextDueMs = if (now - nextDueMs > interval) now + interval else nextDueMs + interval
            drawFrame()
        } else {
            pendingFrame = true
        }
    }

    /**
     * Re-emit the last decoded frame to the encoder if the Android Auto decoder has gone quiet, so the
     * bike keeps receiving video and never hits its media-socket timeout (CLIENT_INFO
     * socketTimeoutPeriodWifi, ~9s). AA legitimately pauses video during UI transitions (opening the
     * app launcher, an incoming call) and while the decoder restarts/recovers — without this the
     * encoder starves, the bike disconnects, and the whole projection drops (looks like a crash).
     * The dash instead shows a frozen last frame until live video resumes. Runs on the GL thread.
     */
    private val keepAlive = object : Runnable {
        override fun run() {
            if (hasContent && (windowSurface != EGL14.EGL_NO_SURFACE || previewSurface != EGL14.EGL_NO_SURFACE)) {
                val idleMs = android.os.SystemClock.uptimeMillis() - lastDrawMs
                if (pendingFrame && idleMs >= frameInterval()) {
                    // Flush the last coalesced live frame so motion doesn't stall at the cap.
                    drawFrame()
                } else if (idleMs >= IDLE_REDRAW_MS) {
                    // Static screen: a rare re-emit purely to hold the bike's media socket open.
                    drawFrame()
                }
            }
            handler.postDelayed(this, KEEPALIVE_TICK_MS)
        }
    }

    /**
     * Draw the current SurfaceTexture content (last decoded frame) into whichever targets exist: the
     * bike encoder ([windowSurface]) and/or the in-app phone preview ([previewSurface]). Each is
     * letterboxed into its own viewport.
     */
    private fun drawFrame() {
        if (windowSurface == EGL14.EGL_NO_SURFACE && previewSurface == EGL14.EGL_NO_SURFACE) return
        surfaceTexture.getTransformMatrix(texMatrix)
        // vpY is measured from the top (touch mapping); GL viewports are from the bottom. Same
        // result for symmetric margins, but a top-only inset used to land at the bottom.
        if (windowSurface != EGL14.EGL_NO_SURFACE) renderTo(windowSurface, vpX, canvasH - vpY - vpH, vpW, vpH)
        if (previewSurface != EGL14.EGL_NO_SURFACE && !previewBlocked) renderTo(previewSurface, ppX, ppY, ppW, ppH)
        lastDrawMs = android.os.SystemClock.uptimeMillis()
        pendingFrame = false
    }

    /** Render the latched frame into [target], letterboxed to viewport ([vx],[vy],[vw],[vh]). */
    private fun renderTo(target: EGLSurface, vx: Int, vy: Int, vw: Int, vh: Int) {
        EGL14.eglMakeCurrent(eglDisplay, target, target, eglContext)

        // Black background (the letterbox bars).
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Welcome / goodbye card: replaces the AA frame on the bike output while it lasts.
        if (target === windowSurface && (cardUntil > android.os.SystemClock.uptimeMillis() || liveBuild != null || showBuild != null)) {
            drawCard(0, 0, canvasW, canvasH)
            if (cardUntil <= android.os.SystemClock.uptimeMillis() && liveBuild != null && hasContent && windowOn()) drawAaWindow(0, 0, canvasW, canvasH)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, target, System.nanoTime())
            EGL14.eglSwapBuffers(eglDisplay, target)
            return
        }

        // 2.6 · the phone preview mirrors what the dash shows (dashboard, AA window, welcome cards) instead of
        // raw Android Auto. Same bitmap/texture, scaled into the canvas-aspect rect of the preview.
        if (target === previewSurface) {
            val now = android.os.SystemClock.uptimeMillis()
            val mirror = previewW > 0 && previewH > 0 && canvasW > 0 && canvasH > 0 && cardTex != 0 && cardProg != 0 &&
                (cardUntil > now || liveBuild != null || showBuild != null)
            previewMirror = mirror
            if (mirror) {
                val r = AaWindowLayout.fit(AaWindowLayout.Box(0, 0, previewW, previewH), canvasW, canvasH)
                val ry = previewH - r.y - r.h
                drawCard(r.x, ry, r.w, r.h)
                if (cardUntil <= now && liveBuild != null && hasContent && windowOn()) drawAaWindow(r.x, ry, r.w, r.h)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, target, System.nanoTime())
                EGL14.eglSwapBuffers(eglDisplay, target)
                return
            }
        }

        // FILL may compute a viewport taller/wider than the canvas (center-crop). Scissor so we
        // never paint outside the bike encoder surface.
        val clipW = if (target === windowSurface) canvasW else previewW
        val clipH = if (target === windowSurface) canvasH else previewH
        if (clipW > 0 && clipH > 0) {
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            GLES20.glScissor(0, 0, clipW, clipH)
        }

        GLES20.glViewport(vx, vy, vw, vh)
        GLES20.glUseProgram(program)

        quad.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPosition)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTexCoord)

        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uCrop, cropU, cropV)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        if (calibrating && target === windowSurface) drawCalibrationFrame()

        // Monotonic presentation time so repeated (keep-alive) frames aren't dropped as duplicate PTS.
        EGLExt.eglPresentationTimeANDROID(eglDisplay, target, System.nanoTime())
        EGL14.eglSwapBuffers(eglDisplay, target)
    }

    /** The preview drew the dash mirror on its last frame (set on the GL thread). */
    @Volatile private var previewMirror = false

    /** Result of a touch on the phone preview while it mirrors the dash. */
    class MirrorHit(val onAndroidAuto: Boolean, val x: Int, val y: Int)

    /**
     * A touch at ([vx],[vy]) on a preview view of [viewW]x[viewH] that mirrors the dash. Null: the preview is
     * not mirroring (use the plain Android Auto mapping). Else: where it lands, either on Android Auto (source
     * coords) or on the dashboard / a bar (x,y = canvas point). Outside the picture is also a dashboard hit
     * with negative x.
     */
    fun previewHit(vx: Float, vy: Float, viewW: Int, viewH: Int): MirrorHit? {
        if (!previewMirror || canvasW <= 0 || canvasH <= 0 || viewW <= 0 || viewH <= 0) return null
        // A welcome / goodbye card is showing on the dash: touches do nothing (not Android Auto behind it).
        if (cardUntil > android.os.SystemClock.uptimeMillis()) return MirrorHit(false, -1, -1)
        val r = AaWindowLayout.fit(AaWindowLayout.Box(0, 0, viewW, viewH), canvasW, canvasH)
        val rx = vx - r.x
        val ry = vy - r.y
        if (rx < 0f || ry < 0f || rx >= r.w || ry >= r.h) return MirrorHit(false, -1, -1)
        val cx = (rx * canvasW / r.w).toInt()
        val cy = (ry * canvasH / r.h).toInt()
        val src = mapCanvasToSource(cx, cy)
        return if (src != null) MirrorHit(true, src.first, src.second) else MirrorHit(false, cx, cy)
    }

    private fun windowOn(): Boolean = windowCached && liveBuild != null && showBuild == null

    /** Where the Android Auto picture goes in the dashboard's window: zoomed so its shortcut bar is cut off. */
    private fun windowPlacement(win: AaWindowLayout.Box): AaWindowLayout.Placement {
        val contentW = if (bufW > 0) (bufW * cropU).toInt() else win.w
        val contentH = if (bufH > 0) (bufH * cropV).toInt() else win.h
        // An imported design may ask to fill its rectangle; the built-in window always fits.
        return if (AaWindowLayout.packScreen?.cover == true) AaWindowLayout.placeCover(win, contentW, contentH, AaWindowLayout.bottomCropPct)
        else AaWindowLayout.placeZoomed(win, contentW, contentH, AaWindowLayout.bottomCropPct)
    }

    /** The latched Android Auto frame, aspect-fit into the dashboard's window (GL thread, target current). */
    private fun drawAaWindow(rx: Int, ry: Int, rw: Int, rh: Int) {
        if (canvasW <= 0 || canvasH <= 0) return
        val place = windowPlacement(AaWindowLayout.active(canvasW, canvasH))
        val clip = place.clip
        val f = place.draw
        // layout is top-left origin, GL viewports bottom-left; the rect is the canvas (or its scaled mirror)
        val sx = rw.toFloat() / canvasW
        val sy = rh.toFloat() / canvasH
        val cxg = rx + (clip.x * sx).toInt()
        val cyg = ry + ((canvasH - clip.y - clip.h) * sy).toInt()
        val cwg = maxOf(1, (clip.w * sx).toInt())
        val chg = maxOf(1, (clip.h * sy).toInt())
        val gx = rx + (f.x * sx).toInt()
        val gy = ry + ((canvasH - f.y - f.h) * sy).toInt()
        val gw = maxOf(1, (f.w * sx).toInt())
        val gh = maxOf(1, (f.h * sy).toInt())
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(cxg, cyg, cwg, chg)   // what is visible: the zoomed picture is cut here
        GLES20.glViewport(gx, gy, gw, gh)
        GLES20.glUseProgram(program)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPosition)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uCrop, cropU, cropV)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    fun release() {
        handler.removeCallbacks(keepAlive)
        cardExec.shutdownNow()
        handler.post {
            try { inputSurface?.release() } catch (_: Exception) {}
            try { if (::surfaceTexture.isInitialized) surfaceTexture.release() } catch (_: Exception) {}
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (windowSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, windowSurface)
                if (previewSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, previewSurface)
                if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbuffer)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
        }
        thread.quitSafely()
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)
        val cfgAttrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfig = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, configs, 0, 1, numConfig, 0)
        eglConfig = configs[0]
        val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
        // 1x1 pbuffer so the context can be current before we have an output window surface.
        pbuffer = EGL14.eglCreatePbufferSurface(
            eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
    }

    private fun initGl() {
        val vs = """
            uniform mat4 uTexMatrix;
            uniform vec2 uCrop;
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                // AA splits margin_width/height evenly (DHU: marginwidth 280 → 140+140), so its UI is
                // CENTERED inside the coded frame. Sample the centered usable region on both axes; the
                // (1-crop)*0.5 offset is symmetric, so SurfaceTexture's y-flip needs no special case.
                float u = (1.0 - uCrop.x) * 0.5 + aTexCoord.x * uCrop.x;
                float v = (1.0 - uCrop.y) * 0.5 + aTexCoord.y * uCrop.y;
                vTexCoord = (uTexMatrix * vec4(u, v, aTexCoord.z, aTexCoord.w)).xy;
            }
        """.trimIndent()
        val fs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() { gl_FragColor = texture2D(sTexture, vTexCoord); }
        """.trimIndent()
        program = linkProgram(vs, fs)
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uCrop = GLES20.glGetUniformLocation(program, "uCrop")
        Matrix.setIdentityM(texMatrix, 0)

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun linkProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val err = GLES20.glGetProgramInfoLog(p)
            throw RuntimeException("program link failed: $err")
        }
        return p
    }

    private fun compileShader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val status = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val err = GLES20.glGetShaderInfoLog(s)
            throw RuntimeException("shader compile failed: $err")
        }
        return s
    }
}

/** A4 · pure rule (unit tested): draw the live dashboard only if what it shows changed, or it's due. */
internal object LiveRedraw {
    fun shouldDraw(sig: Any?, lastSig: Any?, msSinceLastDraw: Long, forced: Boolean, forceEveryMs: Long): Boolean =
        forced || sig == null || sig != lastSig || msSinceLastDraw >= forceEveryMs
}
