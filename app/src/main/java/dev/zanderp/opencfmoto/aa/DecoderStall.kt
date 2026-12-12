package dev.zanderp.opencfmoto.aa

/**
 * Tells a wedged decoder (frames go in, none come out) from Android Auto having sent nothing for a while.
 *
 * Android Auto only sends video when its screen changes, so on a still screen the last output gets old
 * without anything being wrong. Counting from the last output took the first frame after such a pause for
 * a stall: a needless decoder restart right after a key press, and after two the software decoder for the
 * rest of the session (Voge SR450X, 12 Dec 2026: "no output for 3860ms, input 0ms ago"). So the wait
 * counts from the first unanswered frame, and starts again after a pause in the input.
 *
 * Fed by the transport thread, read by the decoder's output thread. Times: elapsedRealtime, ms.
 */
class DecoderStall {
    private var lastOutputMs = 0L
    private var lastInputMs = 0L
    private var waitingSinceMs = 0L
    /** Frames fed since the last output; a pause doesn't clear it, so a dead decoder fed in short bursts is still caught. */
    private var unanswered = 0

    @Synchronized fun reset() {
        lastOutputMs = 0L; lastInputMs = 0L; waitingSinceMs = 0L; unanswered = 0
    }

    @Synchronized fun onInput(nowMs: Long) {
        if (unanswered == 0 || nowMs - lastInputMs >= INPUT_PAUSE_MS) waitingSinceMs = nowMs
        lastInputMs = nowMs
        unanswered++
    }

    @Synchronized fun onOutput(nowMs: Long) {
        lastOutputMs = nowMs
        unanswered = 0
    }

    /** Only once the decoder has shown a frame: before that, the start of the session has its own checks. */
    @Synchronized fun isStalled(nowMs: Long): Boolean {
        if (lastOutputMs == 0L || unanswered == 0) return false
        if (nowMs - lastInputMs >= INPUT_PAUSE_MS) return false // nothing arriving: Android Auto paused
        if (nowMs - lastOutputMs <= STALL_MS) return false
        return nowMs - waitingSinceMs > STALL_MS || unanswered >= MAX_UNANSWERED
    }

    companion object {
        const val STALL_MS = 3_000L
        const val INPUT_PAUSE_MS = 1_000L
        /** More frames than H.264 lets a healthy decoder hold back (16). */
        const val MAX_UNANSWERED = 20
    }
}
