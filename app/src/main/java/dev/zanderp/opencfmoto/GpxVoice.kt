// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/**
 * [context] with its texts in the language the prompts are spoken in ([MapPhrases.speechLocale]). The voice speaks
 * English when the phone's language has no phrases of its own: a text taken from the screen's language (Ukrainian,
 * German...) would be read by an English voice, and a camera warning would not be understood.
 */
fun spokenTexts(context: Context): Context {
    val cfg = Configuration(context.resources.configuration)
    cfg.setLocale(MapPhrases.current().speechLocale)
    return context.createConfigurationContext(cfg)
}

/**
 * Spoken cues for Map / GPX — turns, waypoints, off-track.
 */
class GpxVoice(private val context: Context) : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready = false
    /** True while another map does the talking (the phone's preview while the dash map is alive). */
    var muted: () -> Boolean = { false }

    // The prompts are navigation guidance: while one is spoken the rider's music is asked to duck
    // (transient focus), and gets its volume back when the last queued prompt ends.
    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val guidance: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(guidance)
            .setOnAudioFocusChangeListener { }
            .build()
    private val focus = VoiceFocus()
    // Google/Waze-style: one heads-up ("in 300 m, turn right onto X") then one at the
    // junction ("turn right"). Track which maneuver already got each phase so we don't spam.
    private var preparedIdx = Int.MIN_VALUE
    private var executedIdx = Int.MIN_VALUE
    private var lastWptKey: String? = null
    private var lastOffTrackSpeakMs = 0L
    private var lastJoinDir: GpxNav.TurnDir? = null

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (!ready) LogBus.log("[VOICE] this phone's voice engine did not start: directions are only on the screen")
        if (ready) {
            // Speak in the language the prompts are written in (English when the phone's has no phrases yet).
            tts?.language = MapPhrases.current().speechLocale
            tts?.setSpeechRate(0.95f)
            try { tts?.setAudioAttributes(guidance) } catch (_: Exception) {}
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = ended(utteranceId)
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = ended(utteranceId)
                override fun onError(utteranceId: String?, errorCode: Int) = ended(utteranceId)
                // QUEUE_FLUSH drops the prompt being spoken: it ends here, not in onDone.
                override fun onStop(utteranceId: String?, interrupted: Boolean) = ended(utteranceId)
            })
        }
    }

    fun onProgress(
        p: GpxNav.Progress?,
        units: MapUnits = MapUnits.METRIC,
        speedMps: Float = 0f,
    ) {
        if (!ready || p == null) return
        // Off the road: join-route compass cues ([onJoinRoute]) own the mic.
        if (p.offTrackM > GpxNav.OFF_ROUTE_GUIDE_M) return
        lastJoinDir = null

        val turn = p.upcomingTurn
        if (turn != null) {
            val d = turn.distanceFromRiderM
            // Heads-up further out at speed, execute nearer to the junction.
            val prepareM = prepareM(speedMps)
            val executeM = executeM(speedMps)
            val phrase = turn.instr.takeIf { it.isNotBlank() } ?: MapPhrases.current().dirPhrase(turn.dir)
            when {
                // At the junction: short, no distance — "turn right onto X" / "turn right".
                d <= executeM -> {
                    if (executedIdx != turn.index) {
                        executedIdx = turn.index
                        preparedIdx = turn.index // don't fire the heads-up afterwards
                        speak(phrase.replaceFirstChar { it.uppercase() }, logged = "turn ${turn.dir} now")
                    }
                }
                // Heads-up once when we first cross the prepare distance.
                d <= prepareM -> {
                    if (preparedIdx != turn.index) {
                        preparedIdx = turn.index
                        val dist = GpxNav.roundedSpokenDistance(d, units)
                        speak(MapPhrases.current().inDistance(dist, phrase), logged = "turn ${turn.dir} in $dist")
                    }
                }
            }
        }
        val wpt = p.nextWaypoint
        val wptM = p.nextWaypointM
        // The road covered in about 8 s, between 120 and 400 m: at speed, 120 m is already too late to slow down.
        if (wpt != null && wptM != null && wptM <= (speedMps * 8f).coerceIn(120f, 400f)) {
            val key = "${wpt.lat},${wpt.lon}"
            if (key != lastWptKey) {
                lastWptKey = key
                speak(MapPhrases.current().approaching(wpt.name?.takeIf { it.isNotBlank() }), logged = "waypoint in ${wptM.toInt()} m")
            }
        }
    }

    /**
     * Speak compass guidance while off the road. Fires when the turn band changes, or
     * every ~18s as a nudge if still off route facing the same way.
     */
    fun onJoinRoute(dir: GpxNav.TurnDir, offTrackM: Double, units: MapUnits) {
        if (!ready) return
        val now = System.currentTimeMillis()
        val changed = dir != lastJoinDir
        val due = now - lastOffTrackSpeakMs > 18_000L
        if (!changed && !due) return
        lastJoinDir = dir
        lastOffTrackSpeakMs = now
        val dist = GpxNav.roundedSpokenDistance(offTrackM, units)   // in words: a voice may read "300 m" letter by letter
        speak("${GpxNav.joinRouteSpeak(dir).replaceFirstChar { it.uppercase() }}, $dist", logged = "back to the route: $dir, ${GpxNav.formatDistance(offTrackM, units)}")
    }

    /** A prompt is being spoken or waiting. */
    val speaking: Boolean get() = focus.busy

    /** Speaks a text of the app, in the voice's language (see [spokenTexts]). */
    fun say(textId: Int, vararg args: Any) =
        speak(spokenTexts(context).getString(textId, *args), logged = context.resources.getResourceEntryName(textId))

    /** [logged]: what the log says of it. The text itself can name streets and places, and logs are shared. */
    fun speak(text: String, logged: String = PrivateNames.letters(text)) {
        if (!ready || muted()) return
        val id = "gpx-${System.currentTimeMillis()}"
        // What was said and when: "too many prompts" could not be judged from a log that did not have them.
        LogBus.log("[VOICE] ${logged.take(80)}")
        try {
            if (focus.begin(id)) audio?.requestAudioFocus(focusRequest)
            if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) ended(id)
        } catch (_: Exception) {
            ended(id)
        }
    }

    companion object {
        fun prepareM(speedMps: Float) = (speedMps * 14.0).coerceIn(150.0, 700.0)
        fun executeM(speedMps: Float) = (speedMps * 1.6).coerceIn(25.0, 60.0)

        /** Whether one of the two calls of a turn [distance] metres away comes within [seconds]. */
        fun turnDue(distance: Double, speedMps: Float, seconds: Double): Boolean {
            val soon = maxOf(0f, speedMps) * seconds
            return listOf(prepareM(speedMps), executeM(speedMps)).any { distance > it - 1 && distance - it <= soon }
        }
    }

    private fun ended(utteranceId: String?) {
        if (focus.end(utteranceId)) {
            try { audio?.abandonAudioFocusRequest(focusRequest) } catch (_: Exception) {}
        }
    }

    fun shutdown() {
        try { tts?.stop() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        if (focus.reset()) {
            try { audio?.abandonAudioFocusRequest(focusRequest) } catch (_: Exception) {}
        }
        tts = null
        ready = false
    }
}

/**
 * Which spoken prompts are still pending, so audio focus is asked for once when the first starts and
 * given back once when the last ends (a new prompt flushes the one being spoken, whose end arrives late).
 */
class VoiceFocus {
    private val pending = HashSet<String>()
    val busy: Boolean @Synchronized get() = pending.isNotEmpty()

    /** A prompt is about to be spoken. True when focus must be requested (nothing was pending). */
    @Synchronized fun begin(id: String): Boolean {
        val first = pending.isEmpty()
        pending.add(id)
        return first
    }

    /** A prompt ended (done, error or flushed). True when focus must be given back (it was the last). */
    @Synchronized fun end(id: String?): Boolean {
        if (id == null || !pending.remove(id)) return false
        return pending.isEmpty()
    }

    /** Shutting down. True when focus was held. */
    @Synchronized fun reset(): Boolean {
        val held = pending.isNotEmpty()
        pending.clear()
        return held
    }
}
