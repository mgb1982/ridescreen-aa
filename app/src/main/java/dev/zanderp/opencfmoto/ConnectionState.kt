package dev.zanderp.opencfmoto

import androidx.annotation.StringRes

/**
 * Coarse, process-global view of what the app is currently doing, so the UI can show a single
 * human-readable status line (instead of making users read the raw log) and so the reconnect
 * logic ([EasyConnProber] / [MainActivity]) can react to link drops.
 *
 * Lives as a process global like [AaVideoBridge] / [BikeProfileHolder]: the foreground service,
 * the prober, and the activity all publish transitions here and the activity observes them.
 *
 * [labelRes] is what the UI shows (localized). [logLabel] stays English for shared logs / support.
 */
enum class Phase(@StringRes val labelRes: Int, val logLabel: String, val busy: Boolean) {
    IDLE(R.string.conn_ready, "Ready", false),
    STARTING_AA(R.string.conn_starting_aa, "Starting Android Auto…", true),
    AA_VIDEO_LIVE(R.string.conn_aa_video_live, "Android Auto live — joining bike…", true),
    JOINING_WIFI(R.string.conn_joining_wifi, "Connecting to bike Wi-Fi…", true),
    PXC_CONNECTING(R.string.conn_pxc_connecting, "Linking to dashboard…", true),
    STREAMING(R.string.conn_streaming, "Connected — projecting to dash", false),
    /**
     * Not set any more (3.2). The map and mirroring modes went through it before connecting, so the chime and the widget
     * said "connected" at once and the map was called a mirrored screen. Their picture is [STREAMING], as with Android Auto.
     */
    MIRRORING(R.string.conn_mirroring, "Mirroring screen to dash", false),
    RECONNECTING(R.string.conn_reconnecting, "Link dropped — reconnecting…", true),
    WAITING_FOR_BIKE(R.string.conn_waiting_for_bike, "Bike out of range — waiting…", true),
    STOPPED(R.string.conn_stopped, "Stopped", false),
    ERROR(R.string.conn_error, "Error — see logs", false),
    ;

    /** Connecting or connected, by any road: nothing may start another connection now. */
    val inUse: Boolean get() = busy || this == STREAMING || this == MIRRORING
}

object ConnectionState {
    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    /** Extra detail appended to the phase label (e.g. bike name, retry count). */
    val detail: String get() = current.text

    @Volatile private var current = ConnectionDetail()

    /** Why [phase] is [Phase.ERROR]; null in any other. */
    @Volatile
    var cause: Cause? = null
        private set

    /** A picture has got to the dash since this connection was asked for. */
    @Volatile
    var pictured = false
        private set

    /** What the present phase is called on screen. */
    val labelRes: Int get() = labelOf(phase, pictured, detail.isNotBlank())

    /** Before the first picture nothing was "dropped", and an error that explains itself doesn't send anybody to the logs. */
    internal fun labelOf(phase: Phase, pictured: Boolean, explained: Boolean): Int = when {
        phase == Phase.RECONNECTING && !pictured -> Phase.PXC_CONNECTING.labelRes
        phase == Phase.ERROR && explained -> R.string.conn_not_connected
        else -> phase.labelRes
    }

    /** Whether a picture has been seen once in [phase]; a connection asked for anew, or over, starts again. */
    internal fun picturedAfter(phase: Phase, before: Boolean): Boolean = when (phase) {
        Phase.STREAMING -> true
        Phase.STARTING_AA, Phase.JOINING_WIFI, Phase.STOPPED, Phase.IDLE -> false
        else -> before
    }

    /** [detail] as support reads it: the English text when the one on screen is translated. Logs, reports and checks use it. */
    val logDetail: String get() = current.english

    /** Observer (MainActivity) — receives (phase, detail) on every transition, on any thread. */
    @Volatile
    var listener: ((Phase, String) -> Unit)? = null

    /**
     * Move to [newPhase]. Pass [newDetail] to change the trailing detail, or leave it null to keep
     * the existing detail (e.g. the bike name set when the connection started, so a background
     * component can flip to [Phase.STREAMING] without knowing which bike it is). [passing]: the detail is only a hint
     * for now and goes once things move on, like an error's ([ConnectionDetail]).
     */
    fun set(newPhase: Phase, newDetail: String? = null, passing: Boolean = false) = move(newPhase, newDetail, newDetail, passing)

    /** [shown] is in the rider's language; [english] is what logs and reports keep, so support can read them. */
    fun set(newPhase: Phase, shown: String, english: String, passing: Boolean = false) = move(newPhase, shown, english, passing)

    /** The connection ended, or can't start, because of [why]. [shown] is in the rider's language; the log keeps [english]. */
    fun fail(why: Cause, shown: String, english: String = why.id) {
        cause = why
        move(Phase.ERROR, shown, english, false)
        try { DashReport.onCause(why) } catch (_: Exception) {}
    }

    private fun move(newPhase: Phase, newDetail: String?, english: String?, passing: Boolean) {
        if (newPhase != Phase.ERROR) cause = null
        pictured = picturedAfter(newPhase, pictured)
        phase = newPhase
        current = current.next(newPhase, newDetail, passing, english)
        val d = detail
        val text = if (d.isBlank()) newPhase.logLabel else "${newPhase.logLabel} — $logDetail"
        LogBus.log("[state] $text")
        try { ConnectSound.onPhase(newPhase) } catch (_: Exception) {}
        try { ConnectWidget.onPhase(newPhase) } catch (_: Exception) {}
        try { ControlWidget.onPhase(newPhase) } catch (_: Exception) {}
        try { DashReport.onPhase(newPhase) } catch (_: Exception) {}
        try { ClosedByPhone.onPhase(newPhase) } catch (_: Exception) {}
        try { DashSilence.onState(logDetail) } catch (_: Exception) {}
        if (newPhase == Phase.STOPPED) try { CarbitBtNet.release() } catch (_: Exception) {}
        if (newPhase == Phase.STOPPED) try { AppHttp.releaseCellularUplink("stopped") } catch (_: Exception) {}
        try {
            listener?.invoke(newPhase, d)
        } catch (_: Exception) {
        }
    }

    /** A [passing] hint that no longer applies goes, with the phase as it is. */
    fun dropHint() {
        if (!current.passing || phase == Phase.ERROR) return
        current = current.uncovered()
        refresh()
    }

    /** Re-notify the observer without a transition (e.g. the clock-resync hint changed). */
    fun refresh() {
        try {
            listener?.invoke(phase, detail)
        } catch (_: Exception) {
        }
    }
}
