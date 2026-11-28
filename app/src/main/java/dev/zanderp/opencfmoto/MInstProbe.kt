package dev.zanderp.opencfmoto

import java.io.OutputStream

/**
 * Read-only probe for the Carbit MInst / MCULite instrument channels.
 *
 * Recovered from libEPSDK.so (unstripped; see rea-lab findings/mist-wire-protocol):
 * the phone runs the MInst service (MIServer) and the dash connects in as a PXC client.
 *   - C2P 0x1070000 (MCU_DATA)  carries the MCU frames (magic 53 CA).
 *   - P2C 0x1060000 (MCU_CTRL)  is the control/reply side.
 *   - MCULite 0x1080000 / 0x1090000 is the lightweight variant some clusters use.
 *
 * This build only ACKs the channel-select and hexdump-logs what arrives, so a field log
 * tells us whether the dash offers MInst at all and what it sends. No reply is sent to
 * data frames (the ack protocol for those is still unknown).
 */
object MInstProbe {

    const val TAG = "MInstProbe"

    /** Channel-select commands (dash -> phone). Ack = cmd + 1, same as CAR_CTRL / CAR_DATA. */
    private val CHANNEL_SELECTS = setOf(
        PxcFrame.CMD_CHANNEL_MCU_CTRL,     // 0x1060000  P2C (control/reply)
        PxcFrame.CMD_CHANNEL_MCU_DATA,     // 0x1070000  C2P (data)
        PxcFrame.CMD_CHANNEL_MCULITE_CTRL, // 0x1080000
        PxcFrame.CMD_CHANNEL_MCULITE_DATA, // 0x1090000
    )

    private const val MAX_LOGGED_PER_SESSION = 300
    @Volatile private var logged = 0

    /** True for the four channel-select cmds the dash would use to open a MInst channel. */
    fun isChannelSelect(cmd: Int): Boolean = cmd in CHANNEL_SELECTS

    /** True for any cmd inside the MCU / MCULite families (0x01060000..0x0109ffff). */
    fun isMinstFamily(cmd: Int): Boolean {
        val u = cmd.toLong() and 0xFFFFFFFFL
        return u in 0x01060000L..0x0109FFFFL
    }

    /** Ack a channel-select (cmd + 1) and log it. A new select resets the per-session log cap. */
    fun onChannelSelect(tag: String, frame: PxcFrame, out: OutputStream, log: (String) -> Unit) {
        logged = 0
        val name = PxcFrame.nameOf(frame.cmd)
        val ack = frame.cmd + 1
        log("[$TAG] dash selected $name (0x${frame.cmd.toUInt().toString(16)}) -> ack 0x${ack.toUInt().toString(16)} len=${frame.payload.size}")
        PxcFrame(ack, ByteArray(0)).write(out)
    }

    /** Hexdump-log one inbound data frame (bounded). No reply. */
    fun onFrame(tag: String, frame: PxcFrame, log: (String) -> Unit) {
        if (logged >= MAX_LOGGED_PER_SESSION) return
        logged++
        log("[$TAG] ${PxcFrame.nameOf(frame.cmd)} (0x${frame.cmd.toUInt().toString(16)}) len=${frame.payload.size}${hexdump(frame.payload)}")
    }

    private fun hexdump(data: ByteArray, maxBytes: Int = 256): String {
        if (data.isEmpty()) return ""
        val n = minOf(data.size, maxBytes)
        val sb = StringBuilder()
        for (i in 0 until n) {
            if (i % 16 == 0) sb.append('\n').append("    ")
            sb.append(String.format("%02x ", data[i].toInt() and 0xFF))
        }
        if (data.size > maxBytes) sb.append('\n').append("    ... ").append(data.size - maxBytes).append(" bytes more")
        return sb.toString()
    }
}
