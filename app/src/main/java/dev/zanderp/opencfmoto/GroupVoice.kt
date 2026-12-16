// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Voice between the riders of a group (trial, off by default): press, talk, press again. One rider at a time; the server
 * only passes the sound on ([GroupVoiceCodec] seals it). Listening goes out like a spoken direction, so the helmet keeps
 * its music quality; only the rider who talks opens the helmet's microphone, as in a phone call.
 *
 * It has its own server room and its own switch: with the switch off nothing here runs.
 */
object GroupVoice {
    enum class State { OFF, CONNECTING, READY, OPENING_MIC, TALKING, LISTENING }
    enum class Problem { BUSY, MIC }

    /** The trial server. It gets neither the group's code nor names nor positions from here. */
    private const val URL = "https://ridescreen-telemetry-test.mgb1982.workers.dev/v2/voice/"
    private const val PREFS = "group_voice"
    private const val KEY_ON = "on"
    private const val RATE = 16_000
    private const val FRAME = RATE / 50                 // 20 ms
    private const val PER_MESSAGE = 3                   // 60 ms: one message instead of three
    private const val TURN_MAX_MS = 30_000L
    private const val HEADSET_WAIT_MS = 3_000L
    private const val QUIET_MS = 1_500L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private var app: Context? = null
    @Volatile private var socket: WebSocket? = null
    private var client: OkHttpClient? = null
    private var room: String? = null
    private var retryMs = 2_000L
    private var open = false
    @Volatile private var key: ByteArray? = null
    @Volatile private var talker: Talker? = null
    @Volatile private var player: Player? = null

    @Volatile var state = State.OFF
        private set
    /** Who is talking, while [State.LISTENING]. */
    @Volatile var speaker: String? = null
        private set
    /** Riders with the voice on, this one included. */
    @Volatile var riders = 0
        private set
    @Volatile var problem: Problem? = null
        private set

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { main.post { for (l in listeners) l() } }

    fun isOn(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ON, false)
    fun setOn(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ON, on).apply()
        sync(ctx)
    }
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Connects or hangs up as the switch and the group say. Cheap when nothing changed. */
    fun sync(ctx: Context) {
        val a = ctx.applicationContext
        app = a
        main.post {
            val code = GroupRide.session?.code?.takeIf { isOn(a) }?.let { GroupRideLogic.normalizeCode(it) }
            val want = code?.let { GroupVoiceCodec.room(it) }
            if (want == room) return@post
            hangUp()
            room = want
            if (code == null) return@post
            key = GroupVoiceCodec.key(code)
            retryMs = 2_000L
            connect()
        }
    }

    private fun hangUp() {
        main.removeCallbacks(reconnect)
        talker?.stop("voice off"); talker = null
        player?.stop(); player = null
        socket?.close(1000, null); socket = null
        client?.dispatcher?.executorService?.shutdown(); client = null
        open = false; riders = 0; speaker = null; problem = null; key = null
        state = State.OFF
        changed()
    }

    private val reconnect = Runnable { if (room != null && socket == null) connect() }

    private fun connect() {
        val r = room ?: return
        state = State.CONNECTING; changed()
        AppHttp.ensureCellularUplink()
        // The bike's Wi-Fi has no internet: the socket goes out through the network that has it, like the positions do.
        val net = AppHttp.internetNetwork()
        val b = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS)
        if (net != null) {
            b.socketFactory(net.socketFactory)
            b.dns(object : okhttp3.Dns {
                override fun lookup(hostname: String) = net.getAllByName(hostname).toList()
            })
        }
        client?.dispatcher?.executorService?.shutdown()
        val c = b.build()
        client = c
        val request = Request.Builder().url(URL + r).header("User-Agent", AppHttp.USER_AGENT).build()
        socket = c.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = onMain(webSocket) {
                open = true; retryMs = 2_000L
                LogBus.log("[VOZ] connected")
                settle()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { JSONObject(text) }.getOrNull() ?: return
                onMain(webSocket) {
                    when (o.optString("t")) {
                        "n" -> { riders = o.optInt("n"); changed() }
                        "busy" -> { talker?.stop("someone is talking"); fail(Problem.BUSY) }
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val m = key?.let { GroupVoiceCodec.open(it, bytes.toByteArray()) } ?: return
                if (talker != null) return                       // half duplex: not while I talk
                val p = player ?: Player().also { player = it }  // one reader thread per socket
                p.take(m)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                lost(webSocket, "closed $code")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                lost(webSocket, response?.let { "HTTP ${it.code}" } ?: t.javaClass.simpleName)
        })
    }

    private fun onMain(ws: WebSocket, block: () -> Unit) { main.post { if (ws === socket) block() } }

    private fun lost(ws: WebSocket, why: String) = onMain(ws) {
        LogBus.log("[VOZ] lost ($why), again in ${retryMs / 1000} s")
        socket = null; open = false; riders = 0
        talker?.stop("no connection")
        state = State.CONNECTING; changed()
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, retryMs)
        retryMs = (retryMs * 2).coerceAtMost(30_000L)
    }

    private fun settle() {
        val t = talker
        state = when {
            room == null -> State.OFF
            t != null -> if (t.live) State.TALKING else State.OPENING_MIC
            !open -> State.CONNECTING
            speaker != null -> State.LISTENING
            else -> State.READY
        }
        changed()
    }

    private fun fail(p: Problem) {
        problem = p
        settle()
        main.postDelayed({ if (problem == p) { problem = null; changed() } }, 4_000L)
    }

    fun hasMic(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** The button: starts talking, or stops. Call it with the app on screen (Android gives no microphone otherwise). */
    fun toggle() {
        talker?.let { it.stop("button"); return }
        val ctx = app ?: return
        val k = key ?: return
        if (!open) return
        if (speaker != null) { fail(Problem.BUSY); return }
        if (!hasMic(ctx)) { fail(Problem.MIC); return }
        problem = null
        talker = Talker(ctx, k, GroupRide.session?.display.orEmpty()).also { it.start() }
        settle()
    }

    fun stopTalking() { talker?.stop("screen left") }

    // ---------------------------------------------------------------- talking

    private class Talker(ctx: Context, key: ByteArray, private val name: String) {
        private val sealer = GroupVoiceCodec.Sealer(key)
        private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        @Volatile private var running = true
        /** The microphone is open and the sound is going out. */
        @Volatile var live = false
            private set

        fun start() { thread(name = "group-voice-mic") { run() } }
        fun stop(why: String) { if (running) { running = false; LogBus.log("[VOZ] stop: $why") } }

        private fun send(type: Int, content: ByteArray) { socket?.send(sealer.seal(type, content).toByteString()) }

        @SuppressLint("MissingPermission")
        private fun run() {
            var rec: AudioRecord? = null
            var enc: MediaCodec? = null
            var tone: ToneGenerator? = null
            var failed = false
            try {
                val bt = openHeadset()
                val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                rec = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 2 * 8),
                )
                check(rec.state == AudioRecord.STATE_INITIALIZED) { "microphone not given" }
                if (bt != null) rec.preferredDevice = bt
                enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
                val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1)
                f.setInteger(MediaFormat.KEY_BIT_RATE, 20_000)
                f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME * 2)
                enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                if (!running) return
                send(GroupVoiceCodec.START, name.toByteArray())
                val stream = if (bt != null) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_NOTIFICATION
                tone = runCatching { ToneGenerator(stream, 60) }.getOrNull()
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
                SystemClock.sleep(180)                  // the beep says "talk now" and must not go out itself
                rec.startRecording()
                live = true
                main.post { settle() }
                LogBus.log("[VOZ] talking (${rec.routedDevice?.let { "mic type ${it.type}" } ?: "mic unknown"})")
                pump(rec, enc)
                send(GroupVoiceCodec.END, ByteArray(0))
            } catch (e: Exception) {
                LogBus.log("[VOZ] microphone failed: $e")
                failed = true
                runCatching { send(GroupVoiceCodec.END, ByteArray(0)) }
            } finally {
                live = false
                running = false
                runCatching { rec?.stop() }
                runCatching { rec?.release() }
                runCatching { enc?.stop() }
                runCatching { enc?.release() }
                runCatching { tone?.release() }
                closeHeadset()
                main.post {
                    if (talker === this) talker = null
                    if (failed && room != null) fail(Problem.MIC) else settle()
                }
            }
        }

        private fun pump(rec: AudioRecord, enc: MediaCodec) {
            val pcm = ShortArray(FRAME)
            val info = MediaCodec.BufferInfo()
            val ready = ArrayList<ByteArray>()
            val until = SystemClock.elapsedRealtime() + TURN_MAX_MS
            var at = 0L
            while (running && SystemClock.elapsedRealtime() < until) {
                var n = 0
                while (n < FRAME && running) {
                    val r = rec.read(pcm, n, FRAME - n)
                    check(r >= 0) { "read $r" }
                    n += r
                }
                if (n < FRAME) break
                val i = enc.dequeueInputBuffer(20_000)
                if (i >= 0) {
                    val buf = enc.getInputBuffer(i)!!
                    buf.clear()
                    buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm)
                    enc.queueInputBuffer(i, 0, FRAME * 2, at * 20_000, 0)
                    at++
                }
                while (true) {
                    val o = enc.dequeueOutputBuffer(info, 0)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                    if (o < 0) break
                    if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        val b = enc.getOutputBuffer(o)!!
                        b.limit(info.offset + info.size)
                        b.position(info.offset)
                        ready.add(ByteArray(info.size).also { b.get(it) })
                    }
                    enc.releaseOutputBuffer(o, false)
                }
                if (ready.size >= PER_MESSAGE) {
                    send(GroupVoiceCodec.SOUND, GroupVoiceCodec.pack(ready))
                    ready.clear()
                }
            }
            if (ready.isNotEmpty()) send(GroupVoiceCodec.SOUND, GroupVoiceCodec.pack(ready))
        }

        private fun isHeadset(d: AudioDeviceInfo) =
            d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

        /** The helmet's microphone if there is one; waits until Android really has it open. Null: the phone's own. */
        private fun openHeadset(): AudioDeviceInfo? {
            try {
                val until = SystemClock.elapsedRealtime() + HEADSET_WAIT_MS
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val bt = am.availableCommunicationDevices.firstOrNull { isHeadset(it) } ?: return null
                    am.setCommunicationDevice(bt)
                    while (running && SystemClock.elapsedRealtime() < until && am.communicationDevice?.id != bt.id) SystemClock.sleep(50)
                } else {
                    if (am.getDevices(AudioManager.GET_DEVICES_INPUTS).none { isHeadset(it) }) return null
                    @Suppress("DEPRECATION")
                    am.startBluetoothSco()
                    @Suppress("DEPRECATION")
                    while (running && SystemClock.elapsedRealtime() < until && !am.isBluetoothScoOn) SystemClock.sleep(50)
                }
                return am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { isHeadset(it) }
            } catch (e: Exception) {
                LogBus.log("[VOZ] helmet microphone not opened: $e")
                return null
            }
        }

        private fun closeHeadset() {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.clearCommunicationDevice()
                else @Suppress("DEPRECATION") am.stopBluetoothSco()
            } catch (_: Exception) {
            }
        }
    }

    // ---------------------------------------------------------------- listening

    private class Player {
        private val queue = LinkedBlockingQueue<GroupVoiceCodec.Message>(120)
        @Volatile private var running = true
        private val am = app?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        private val how = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(how).setOnAudioFocusChangeListener { }.build()
        private var dec: MediaCodec? = null
        private var track: AudioTrack? = null
        private var turn = 0L
        private var at = 0L

        init { thread(name = "group-voice-play", isDaemon = true) { run() } }

        fun take(m: GroupVoiceCodec.Message) { queue.offer(m) }
        fun stop() { running = false }

        private fun run() {
            while (running) {
                val m = queue.poll(if (dec == null) 5_000L else QUIET_MS, TimeUnit.MILLISECONDS)
                try {
                    when {
                        m == null -> if (dec != null) { LogBus.log("[VOZ] the speaker went quiet"); finish() }
                        m.type == GroupVoiceCodec.START -> { finish(); begin(m, String(m.content, Charsets.UTF_8)) }
                        m.type == GroupVoiceCodec.SOUND -> {
                            if (dec == null || m.turn != turn) { finish(); begin(m, "") }   // joined half way
                            for (p in GroupVoiceCodec.unpack(m.content)) feed(p)
                        }
                        m.turn == turn -> finish()
                    }
                } catch (e: Exception) {
                    LogBus.log("[VOZ] playing failed: $e")
                    runCatching { finish() }
                }
            }
            runCatching { finish() }
        }

        private fun longs(v: Long): ByteBuffer {
            val b = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(v)
            b.flip()
            return b
        }

        private fun begin(m: GroupVoiceCodec.Message, name: String) {
            turn = m.turn
            at = 0L
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 1)
            f.setByteBuffer("csd-0", ByteBuffer.wrap(GroupVoiceCodec.opusHead()))
            f.setByteBuffer("csd-1", longs(GroupVoiceCodec.PRE_SKIP * 1_000_000_000L / 48_000))
            f.setByteBuffer("csd-2", longs(80_000_000L))
            val d = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            dec = d
            d.configure(f, null, null, 0)
            d.start()
            am?.requestAudioFocus(focus)
            main.post { speaker = GroupRideLogic.cleanDisplay(name); settle() }
            LogBus.log("[VOZ] listening")
        }

        private fun feed(packet: ByteArray) {
            val d = dec ?: return
            val i = d.dequeueInputBuffer(40_000)
            if (i >= 0) {
                val b = d.getInputBuffer(i)!!
                b.clear()
                b.put(packet)
                d.queueInputBuffer(i, 0, packet.size, at * 20_000, 0)
                at++
            }
            drain(d, 0)
        }

        private fun drain(d: MediaCodec, waitUs: Long) {
            val info = MediaCodec.BufferInfo()
            while (true) {
                val o = d.dequeueOutputBuffer(info, waitUs)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (o < 0) return
                if (info.size > 0) {
                    val b = d.getOutputBuffer(o)!!
                    b.limit(info.offset + info.size)
                    b.position(info.offset)
                    val t = track ?: newTrack(d.outputFormat).also { track = it }
                    t.write(b, info.size, AudioTrack.WRITE_BLOCKING)
                }
                d.releaseOutputBuffer(o, false)
            }
        }

        private fun newTrack(f: MediaFormat): AudioTrack {
            val rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            // A quarter of a second of silence first: what the mobile network may hold back without the voice breaking.
            val cushion = ByteArray(rate / 4 * 2 * channels)
            val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder().setAudioAttributes(how)
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                )
                .setBufferSizeInBytes(maxOf(min, cushion.size * 3)).build()
            t.write(cushion, 0, cushion.size)
            t.play()
            return t
        }

        private fun finish() {
            val d = dec ?: return
            dec = null
            runCatching { drain(d, 60_000) }
            runCatching { d.stop() }
            runCatching { d.release() }
            track?.let { t ->
                runCatching { t.stop() }       // plays what is left
                SystemClock.sleep(350)
                runCatching { t.release() }
            }
            track = null
            am?.abandonAudioFocusRequest(focus)
            main.post { speaker = null; settle() }
        }
    }
}
