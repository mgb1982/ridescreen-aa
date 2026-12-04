// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import com.smartdevicelink.managers.SdlManager
import com.smartdevicelink.managers.SdlManagerListener
import com.smartdevicelink.managers.lifecycle.LifecycleConfigurationUpdate
import com.smartdevicelink.proxy.rpc.enums.Language
import com.smartdevicelink.streaming.video.VideoStreamingParameters
import com.smartdevicelink.transport.TCPTransportConfig
import com.smartdevicelink.util.SystemInfo

/**
 * Proyector SDL (SmartDeviceLink, open source): RideScreen actúa como "app SDL" y proyecta al
 * cuadro BMW/Yamaha. Transporte TCP directo (Yamaha LinkBox y BMW usan Wi-Fi). BLE (Y-Connect)
 * vendrá después. Al conectar arranca el streaming de vídeo (patrón de prueba, sin mapa todavía).
 */
object SdlProjection {
    private const val APP_ID = "ridescreen-aa"
    private const val APP_NAME = "RideScreen AA"

    private var manager: SdlManager? = null

    fun connectTcp(context: Context, ip: String, port: Int, log: (String) -> Unit) {
        disconnect(log)
        val app = context.applicationContext
        val transport = TCPTransportConfig(port, ip, true)
        manager = SdlManager.Builder(app, APP_ID, APP_NAME, transport, listener(app, log)).build()
        log("[SDL] conectando TCP $ip:$port (app=$APP_ID)…")
        manager?.start()
    }

    fun disconnect(log: (String) -> Unit) {
        manager?.let {
            try { it.dispose() } catch (e: Exception) { log("[SDL] dispose: ${e.message}") }
        }
        manager = null
    }

    private fun listener(context: Context, log: (String) -> Unit) = object : SdlManagerListener {
        override fun onStart() {
            log("[SDL] sesión iniciada — arrancando vídeo")
            val m = manager ?: return
            val video = m.videoStreamManager ?: run {
                log("[SDL] vídeo manager no disponible")
                return
            }
            try {
                video.start { success ->
                    log("[SDL] video start=$success")
                    if (success) {
                        video.startRemoteDisplayStream(
                            context, RideSdlDisplay::class.java, VideoStreamingParameters(), false,
                        )
                        log("[SDL] startRemoteDisplayStream lanzado")
                        log("[SDL] vídeo negociado: ${video.lastCachedStreamingParameters}")
                    }
                }
            } catch (e: Exception) {
                log("[SDL] vídeo error: ${e.message}")
            }
        }
        override fun onDestroy() { log("[SDL] onDestroy") }
        override fun onError(info: String, e: Exception) { log("[SDL] onError: $info — ${e.message}") }
        override fun managerShouldUpdateLifecycle(language: Language, hmiLanguage: Language): LifecycleConfigurationUpdate? = null
        override fun onSystemInfoReceived(systemInfo: SystemInfo): Boolean {
            log("[SDL] HMI/capacidades del cuadro: $systemInfo")
            return true
        }
    }
}
