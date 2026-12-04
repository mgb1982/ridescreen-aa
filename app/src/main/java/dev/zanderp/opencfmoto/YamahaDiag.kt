// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Lógica pura (sin Android) del diagnóstico de marcas, para poderla probar con unit tests.
 * Sin información obtenida de software de terceros: solo modelos Yamaha conocidos públicamente.
 */
object YamahaDiag {
    enum class Model(val id: String, val label: String) {
        TRACER9("tracer9", "Tracer 9"),
        TRACER9_GT("tracer9gt", "Tracer 9 GT"),
        TRACER9_GT_PLUS("tracer9gtplus", "Tracer 9 GT+"),
        MT09("mt09", "MT-09"),
        MT07("mt07", "MT-07"),
        R9("r9", "YZF-R9"),
        TMAX("tmax", "TMAX"),
        XMAX("xmax", "XMAX"),
        NMAX("nmax", "NMAX"),
        OTHER("other", "Otro"),
    }

    /** Perfil elegido: modelo + año (la electrónica puede cambiar por año/mercado; no se asume nada). */
    data class Profile(val model: Model, val year: Int?) {
        val summary: String get() = model.label + (year?.let { " ($it)" } ?: "")
    }

    /** Enmascara una dirección MAC para el log: `AA:BB:**:**:**:EE` (en mayúsculas). */
    fun maskAddress(address: String?): String {
        val parts = address?.split(":") ?: return "??"
        if (parts.size != 6) return "??"
        return "${parts[0].uppercase()}:${parts[1].uppercase()}:**:**:**:${parts[5].uppercase()}"
    }

    /** SDL solo si el móvil está en una red con puerta de enlace (el cuadro); nunca un fallback fijo. */
    fun mayConnectSdl(onWifi: Boolean, gateway: String?): Boolean =
        onWifi && !gateway.isNullOrBlank()
}
