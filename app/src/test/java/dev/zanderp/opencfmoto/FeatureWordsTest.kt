// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** What riders have asked us for, in their own words: each finds its option among the first three. */
class FeatureWordsTest {
    private fun strings(dir: String): Map<String, String> = File("src/main/res/$dir").listFiles().orEmpty().filter { it.extension == "xml" }.flatMap { f ->
        Regex("<string name=\"(\\w+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(f.readText()).map { it.groupValues[1] to it.groupValues[2].replace("\\'", "'").replace("\\n", "\n") }
    }.toMap()

    private val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
    private val words: Map<String, List<String>> = Regex("\"(\\w+)\": \\[(.*?)]", RegexOption.DOT_MATCHES_ALL).findAll(File("src/main/assets/feature_words.json").readText())
        .associate { m -> m.groupValues[1] to Regex("\"([^\"]*)\"").findAll(m.groupValues[2]).map { it.groupValues[1] }.toList() }

    private fun misses(dir: String, asked: Map<String, String>): String {
        val s = strings("values") + strings(dir)
        fun say(r: Int) = HubEntries.cleanTitle(FeatureMatch.plain(s.getValue(names.getValue(r))))
        val all = Features.all.map { f -> f.id to FeatureMatch.Entry(say(f.title), words[f.id].orEmpty(), (if (f.sub == 0) "" else say(f.sub).lineSequence().first()) + " " + f.path.joinToString(" ", transform = ::say)) }
        return asked.entries.joinToString("") { (q, want) ->
            val first = FeatureMatch.find(q, all) { it.second }.take(3).map { it.first }
            if (want.split('|').any { it in first }) "" else "\"$q\" → $first, not $want\n"
        }
    }

    @Test fun inSpanish() = assertEquals("", misses("values-es", mapOf(
        "destino" to "search_destination", "poner destino" to "search_destination", "ir a casa" to "saved_home_work|go_home",
        "espejo" to "screen_mirroring", "waze" to "screen_mirroring|view_android_auto|connect_mode|nav_to_legacy",
        "mandos" to "settings_handlebar|handlebar_buttons", "botones del manillar" to "handlebar_buttons|settings_handlebar", "joystick" to "handlebar_buttons|settings_handlebar|button_mapping",
        "despegue" to "liftoff", "intro" to "liftoff|liftoff_hello", "conectar sola" to "auto_connect|bluetooth_trigger", "conexion automatica" to "auto_connect",
        "diseños" to "design_gallery", "crear diseño" to "design_create", "importar diseño" to "design_import", "log" to "share_logs|view_logs", "enviar informe" to "share_logs|report_problem",
        "llave" to "quick_key|keyless_lock", "desbloquear al conectar" to "key_unlock_on_connect", "obd" to "obd_reader", "revoluciones" to "obd_reader|bike_data|dash_scale|rpm_dial_max",
        "videos de la camara" to "camera_clips", "copia de seguridad" to "backup_save", "restaurar" to "backup_restore", "dpi" to "aa_text_size",
        "volumen velocidad" to "speed_volume", "modo pasajero" to "passenger_mode", "gasolina" to "fuel_stations", "radares" to "speed_limit_sign|camera_voice",
        "curvas" to "bend_warning|route_opt_fun|curvy_route", "peajes" to "route_opt_tolls|avoid_tolls", "modo noche" to "map_theme|map_theme_map|dash_day_night", "wifi direct" to "wifi_transport",
        "version" to "about|check_update", "unir viajes" to "merge_trips", "gpx" to "pick_gpx_file|import_gpx|open_gpx_map|import_ride_gpx|project_gpx", "pegar maps" to "search_destination",
        "sms" to "crash_test_sms|crash_detection|crash_contacts|crash_enable", "caida" to "crash_detection|crash_enable", "reloj" to "settings_watch|watch_guide|set_dash_clock|watch_turn_haptics", "grupo" to "group_ride|group_create", "mapas sin conexion" to "offline_around_me|download_gpx_maps|offline_detail|offline_radius|offline_manage|offline_around_gpx",
        "historial" to "saved_trips", "borrar viaje" to "saved_trips|delete_trip", "exportar viaje" to "saved_trips|export_trip", "averia" to "obd_reader|fault_codes", "comprar" to "donate", "soporte" to "report_problem", "manilar" to "handlebar_buttons|settings_handlebar", "pantalla completa" to "pad_fullscreen|fit_to_dash|screen_mirroring",
    )))

    @Test fun inEnglish() = assertEquals("", misses("values", mapOf(
        "handlebar" to "handlebar_buttons|settings_handlebar", "mirror" to "screen_mirroring", "backup" to "backup_save", "logs" to "share_logs|view_logs", "key" to "quick_key|keyless_lock",
        "petrol" to "fuel_stations", "destination" to "search_destination", "themes" to "design_gallery|app_colors|map_theme|dash_style|theme_presets", "wifi direct" to "wifi_transport",
    )))

    /** As it is written alone; the option says it in another case ("mýtnému", "διοδίων"). Seen on the iPhone on 1 Jan 2027. */
    @Test fun tollsInCzechAndGreek() {
        for (q in listOf("mýto", "mýtné")) assertEquals("", misses("values-cs", mapOf(q to "route_opt_tolls|avoid_tolls")))
        assertEquals("", misses("values-el", mapOf("διόδια" to "route_opt_tolls|avoid_tolls")))
    }
}
