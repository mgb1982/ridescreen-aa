// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.widget.TextView
import com.smartdevicelink.streaming.video.SdlRemoteDisplay

/**
 * Pantalla que SDL captura y proyecta al cuadro BMW/Yamaha. Prototipo: un patrón de prueba.
 * Después se sustituye por la UI real (Android Auto / mapa).
 */
class RideSdlDisplay(context: Context, display: Display) : SdlRemoteDisplay(context, display) {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tv = TextView(context).apply {
            text = "RideScreen AA\nSDL conectado\n(sin mapa todavía)"
            textSize = 42f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
        }
        setContentView(tv)
    }

    override fun onViewResized(width: Int, height: Int) {
        // Prototipo: patrón de prueba; la UI real se ajusta aquí cuando el cuadro negocie el tamaño.
    }
}
