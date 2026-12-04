// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.net.wifi.WifiManager
import java.net.InetAddress

/**
 * Intento de "éxito directo" para Yamaha: sonda (BLE + Wi-Fi) y luego proyección SDL por TCP.
 *
 * - Corre en un hilo de fondo (nada de Thread.sleep en el hilo principal).
 * - El escaneo BLE termina a los 30 s (lo hace la sonda [BrandDiag], que se para sola).
 * - Solo intenta SDL si el móvil está unido a una red con puerta de enlace (la moto); nunca un
 *   fallback a una IP fija.
 *
 * Sin información obtenida de software de terceros.
 */
object LinkBoxAuto {

    fun connect(context: Context, log: (String) -> Unit) {
        val app = context.applicationContext
        Thread({
            log("[LINKBOX] sonda + proyección (solo lectura hasta el paso SDL)")
            BrandDiag.start(app, BrandDiag.Brand.YAMAHA_LINKBOX, null, log)
            try { Thread.sleep(35_000) } catch (_: InterruptedException) {}
            BrandDiag.stop()

            val wm = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val info = wm?.connectionInfo
            val onWifi = info != null && info.ipAddress != 0
            val gw = wm?.dhcpInfo?.gateway ?: 0
            val gateway = if (gw != 0) InetAddress.getByAddress(
                byteArrayOf((gw and 0xff).toByte(), (gw shr 8 and 0xff).toByte(), (gw shr 16 and 0xff).toByte(), (gw shr 24 and 0xff).toByte()),
            ).hostAddress ?: "" else ""

            if (YamahaDiag.mayConnectSdl(onWifi, gateway)) {
                log("[LINKBOX] conectando SDL TCP a $gateway:12345")
                SdlProjection.connectTcp(app, gateway, 12345, log)
            } else {
                log("[LINKBOX] no estás en la red de la moto — conéctate a su Wi-Fi y reintenta")
            }
        }, "linkbox-auto").start()
    }
}
