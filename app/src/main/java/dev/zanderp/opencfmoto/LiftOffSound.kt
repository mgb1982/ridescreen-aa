// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import dev.zanderp.opencfmoto.LiftOffPlan.Part
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/** The sound of "Lift-off": made here with sums, to the times of the film. No recording of anybody's. */
internal object LiftOffSound {
    const val RATE = 22_050

    /** Sixteen bit mono, as long as [times]. [checks]: how many there are. */
    fun make(times: LiftOffPlan.Times, checks: Int, riders: Int): ShortArray {
        val n = (times.total * RATE / 1000).toInt()
        val mix = FloatArray(n)
        fun at(ms: Long) = (ms * RATE / 1000).toInt()
        /** Adds [f] (seconds since it began) from [ms] for [len] milliseconds. */
        fun add(ms: Long, len: Long, f: (Double) -> Double) {
            val from = at(ms)
            for (i in 0 until at(len)) { val j = from + i; if (j in 0 until n) mix[j] += f(i / RATE.toDouble()).toFloat() }
        }
        fun boom(ms: Long, loud: Double) = add(ms, 2_400) { t -> loud * exp(-2.1 * t) * sin(2 * PI * (34 * t + 46 * (1 - exp(-7 * t)) / 7)) * (1 - exp(-400 * t)) }
        fun ping(ms: Long, hz: Double, loud: Double) = add(ms, 500) { t -> loud * exp(-9 * t) * (sin(2 * PI * hz * t) + 0.35 * sin(2 * PI * hz * 2.01 * t)) * (1 - exp(-900 * t)) }
        fun chord(ms: Long, len: Long, loud: Double, vararg hz: Double) = add(ms, len) { t ->
            val e = (1 - exp(-26 * t)) * exp(-1.15 * t)
            loud * e * hz.sumOf { sin(2 * PI * it * t) + 0.5 * sin(2 * PI * it * 1.004 * t) + 0.18 * sin(2 * PI * it * 2 * t) } / hz.size
        }

        // The bed: low, slow, all along.
        val total = times.total / 1000.0
        add(0, times.total) { t ->
            val e = (t / 2.5).coerceAtMost(1.0) * ((total - t) / 1.2).coerceIn(0.0, 1.0)
            0.085 * e * (sin(2 * PI * 55 * t) + 0.7 * sin(2 * PI * 82.4 * t + sin(0.7 * t)) + 0.5 * sin(2 * PI * 110.3 * t) * (0.6 + 0.4 * sin(1.3 * t)))
        }
        boom(0, 0.75)
        boom(480, 0.35)

        // The needles.
        val check = times.start(Part.CHECK)
        var ph = 0.0
        add(check + 350, 2_350) { t ->
            val v = if (t < 1.15) LiftOffPlan.ease(t / 1.15) else 1 - LiftOffPlan.ease((t - 1.21) / 1.1)
            ph += (70 + 330 * v) / RATE
            0.13 * v.pow(0.6) * (1..7).sumOf { sin(2 * PI * it * ph) / it.toDouble().pow(1.25) } * (0.85 + 0.15 * sin(2 * PI * 23 * t))
        }
        for (i in 0 until checks) ping(check + 920 + i * LiftOffScene.CHECK_STEP, if (i % 2 == 0) 1_318.5 else 1_567.98, 0.16)
        chord(check + 900 + checks * LiftOffScene.CHECK_STEP, 2_200, 0.30, 220.0, 329.6, 440.0, 554.4)
        boom(check + 900 + checks * LiftOffScene.CHECK_STEP, 0.45)

        if (riders > 0) for (i in 0 until riders) { boom(times.start(Part.TEAM) + 480 + i * 150L, 0.22); ping(times.start(Part.TEAM) + 480 + i * 150L, 659.3 * 2.0.pow(i / 12.0 * 2), 0.10) }

        // Up in space it is nearly silent; then the fall, louder and sharper to the ground.
        val globe = times.start(Part.GLOBE)
        val land = times.start(Part.OUT) - LiftOffPlan.WORDS_MS
        val rnd = Random(3)
        val fall = land - globe
        var low = 0.0; var band = 0.0
        add(globe, fall) { t ->
            val x = t * 1000 / fall
            val cut = 160 * 2.0.pow(4.6 * x * x)
            val g = 2 * sin(PI * cut / RATE)
            low += g * band
            band += g * ((rnd.nextDouble() * 2 - 1) - low - 0.55 * band)
            0.30 * x.pow(2.2) * band
        }
        add(globe, fall) { t ->
            val x = t * 1000 / fall
            0.10 * x.pow(1.8) * (sin(2 * PI * (110 * t + 110 * t * t / (fall / 1000.0))) + 0.6 * sin(2 * PI * (165 * t + 165 * t * t / (fall / 1000.0))))
        }
        chord(globe + 250, 3_600, 0.16, 880.0, 1_108.7, 1_318.5)
        boom(land, 1.0)
        chord(land, 3_400, 0.62, 110.0, 220.0, 277.2, 329.6, 440.0, 659.3)

        // Never over the top: the sum is rounded, not cut.
        val end = at(times.total)
        return ShortArray(n) { i -> (tanh(mix[i] * 1.25) * 0.86 * ((end - i) / (RATE * 0.25)).coerceIn(0.0, 1.0) * 32_000).toInt().toShort() }
    }

    class Playing(private val track: AudioTrack, private val am: AudioManager?, private val focus: AudioFocusRequest) {
        fun stop() {
            try { track.pause(); track.flush(); track.release() } catch (_: Exception) {}
            try { am?.abandonAudioFocusRequest(focus) } catch (_: Exception) {}
        }
    }

    /** Plays [pcm] where the rider's music plays, which is asked to go down meanwhile. Null when the phone would not. */
    fun play(ctx: Context, pcm: ShortArray): Playing? = try {
        val how = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(how).setOnAudioFocusChangeListener { }.build()
        am?.requestAudioFocus(focus)
        val track = AudioTrack.Builder().setAudioAttributes(how)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        track.write(pcm, 0, pcm.size)
        track.play()
        Playing(track, am, focus)
    } catch (e: Exception) { LogBus.log("[LIFTOFF] no sound: $e"); null }
}
