// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The search of the app's functions knows them all. */
class FeaturesTest {
    private val main = "src/main/java/dev/zanderp/opencfmoto/"
    private val source = File(main + "Features.kt").readText()
    private val words = Regex("\"(\\w+)\": \\[").findAll(File("src/main/assets/feature_words.json").readText()).map { it.groupValues[1] }.toList()

    @Test fun eachOneOnceAndWithItsWords() {
        val ids = Features.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals("those without words, and words of nobody", ids.sorted(), words.sorted())
        for (id in Features.asked) assertTrue(id, id in ids)
    }

    @Test fun eachOneHasItsWay() {
        for (f in Features.all) {
            assertTrue(f.id, f.path.isNotEmpty())
            if (f.to == To.SETUP) assertEquals(f.id, SettingsHost.SETUP, f.section?.host)
            if (f.to == To.CONTROLS && f.section != null) assertEquals(f.id, SettingsHost.CONTROLS, f.section.host)
        }
    }

    /**
     * A button, a switch or a slider of the settings or of the map that is not in [Features]: nobody would find it. Put it
     * there (and its words in feature_words.json), or here if it is only part of another.
     */
    @Test fun everyOptionOfTheScreensIsThere() {
        val there = Regex("R\\.id\\.(\\w+)").findAll(source).map { it.groupValues[1] }.toSet()
        val missing = ArrayList<String>()
        for (screen in listOf("activity_setup", "activity_controls", "activity_gpx", "activity_button_mapping", "activity_garage", "activity_trips", "activity_group_ride", "activity_chrono", "activity_trip", "activity_screen_margins")) {
            val all = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/layout/$screen.xml")).getElementsByTagName("*")
            for (i in 0 until all.length) {
                val row = all.item(i) as Element
                val controls = (0 until row.childNodes.length).mapNotNull { row.childNodes.item(it) as? Element }.filter { Regex("Button$|Switch|Slider|SeekBar|Spinner|CheckBox").containsMatchIn(it.tagName.substringAfterLast('.')) }
                // "On" and "Off", "Day" and "Night": one option, by the first of its buttons or by its row.
                val choices = controls.filter { "Segment" in it.getAttribute("style") }
                val known = id(row) in there || choices.any { id(it) in there }
                for (c in controls) if (id(c).isNotEmpty() && id(c) !in there && !(known && c in choices) && !partOfAnother.matches(id(c))) missing += "$screen ${id(c)}"
            }
        }
        assertEquals("", missing.joinToString("\n"))
    }

    private fun id(e: Element) = e.getAttribute("android:id").substringAfterLast('/')

    /** More rows of the same option, the keys of the pad, what an option opens, "Done" and "Reset". */
    private val partOfAnother = Regex(
        "(mirror_orient|res_land|res_port|dpi|profile|clocklab_query|clocklab_preset|seek_margin|spdvol|btn_dpad|btn_knob|reset|trips_day)_\\w+|" +
            "setup_done_btn|btn_(nav_go|select|back|home|assistant|external_copy)|gpx_(search_btn|ors_save|china_save)|" +
            "gpx_(units|theme|voice_pref|next_stop_pref|auto_finish|chrome|buildings_3d|offline_detail|offline_radius)|" +
            "trips_(today|traffic_lights)|group_(voice_talk|fit)|trip_saved_btn",
    )

    @Test fun everyRowOfTheTabsIsThere() {
        val before = (HubEntries.trips(true) + HubEntries.bike()).map { it.item.name }
        val rows = Regex("""HubItem\.(\w+) -> HubRow\(\s*[^\n]*?\n?[^\n]*?R\.string\.(\w+)""").findAll(File(main + "HubRows.kt").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        for (item in before) assertTrue(item, "R.string.${rows[item]}," in source)
    }

    // ── the ways of the menus of 3.2 ([FeatureWays]) ──

    private val now = FeatureWays.all(classic = false)
    private fun xml(screen: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/layout/$screen.xml")).documentElement
    /** The card, or the part of one, that has the view: its id, from the closest outwards. */
    private fun holders(e: Element, view: String, above: List<String> = emptyList()): List<String>? {
        val here = if (id(e).isEmpty()) above else listOf(id(e)) + above
        if (id(e) == view) return here
        for (i in 0 until e.childNodes.length) (e.childNodes.item(i) as? Element)?.let { c -> holders(c, view, here)?.let { return it } }
        return null
    }
    private val names = R.id::class.java.fields.associate { it.getInt(null) to it.name }

    @Test fun nothingIsLostOnTheWay() {
        assertEquals(listOf("avoid_highways", "avoid_tolls", "connect_mode_quick", "settings_advanced", "settings_route"), (Features.all.map { it.id } - now.map { it.id }.toSet()).sorted())
        for (id in Features.asked) assertTrue(id, now.any { it.id == id })
        assertEquals(Features.all, FeatureWays.all(classic = true))
    }

    /** No way starts at, or goes through, something that the new menus do not have. */
    @Test fun theNewWaysExist() {
        val old = setOf(R.string.settings_sec_connection, R.string.settings_sec_display, R.string.settings_sec_dashboard, R.string.settings_sec_handlebar,
            R.string.settings_sec_route, R.string.settings_sec_advanced, R.string.hub_map, R.string.cuadro_title, R.string.home_dash_title)
        for (f in now) {
            assertTrue(f.id, f.path.none { it in old })
            if (f.to == To.MAP) assertTrue(f.id, f.part != null)
            if (f.section != null) assertTrue(f.id + " " + f.section, !f.section.classic || f.section in setOf(SettingsSection.DASHBOARD, SettingsSection.HANDLEBAR, SettingsSection.PRIVACY))
        }
        for (tab in listOf(R.string.tab_trips, R.string.tab_bike, R.string.tab_routes, R.string.tab_dash, R.string.tab_settings)) assertTrue(now.any { it.path[0] == tab })
    }

    /** The page that the search opens has the option it is to light up. */
    @Test fun eachOptionIsInThePageItLeadsTo() {
        val setup = xml("activity_setup"); val gpx = xml("activity_gpx"); val safety = xml("include_map_safety_settings")
        val cards = Regex("""SettingsBlock\.(\w+) to R\.id\.(\w+),""").findAll(File(main + "SetupActivity.kt").readText()).associate { it.groupValues[2] to SettingsBlock.valueOf(it.groupValues[1]) }
        val extra = mapOf("route_box_log" to RideExtra.LOG, "route_box_parking" to RideExtra.PARKING, "route_box_rain" to RideExtra.RAIN, "route_box_turns" to RideExtra.TURNS)
        var seen = 0
        for (f in now) {
            val view = names[f.view] ?: continue
            if (f.to == To.SETUP) {
                val at = holders(setup, view)!!
                val block = at.firstNotNullOf { cards[it] }
                assertTrue("${f.id}: $block is not in ${f.section}", block in SettingsSections.blocksFor(f.section!!))
                at.firstNotNullOfOrNull { extra[it] }?.let { assertTrue("${f.id}: $it", it in SettingsSections.extrasFor(f.section)) }
                seen++
            }
            if (f.to == To.MAP) {
                val at = holders(gpx, view) ?: holders(safety, view)!! + "gpx_box_safety"
                val boxes = f.part!!.boxes.map { names[it] }
                assertTrue("${f.id}: $at is not in ${f.part}", at.any { it in boxes })
                seen++
            }
        }
        assertTrue("$seen", seen > 60)
    }

    /** The parts of the map screen are all of it. */
    @Test fun theMapPartsAreAllOfTheScreen() {
        val parts = MapPart.entries.flatMap { it.boxes }.map { names[it] }
        assertEquals(parts.size, parts.toSet().size)
        val there = Regex("@\\+id/(gpx_(?:box|card)_\\w+)").findAll(File("src/main/res/layout/activity_gpx.xml").readText()).map { it.groupValues[1] }.toSet()
        assertEquals(there - "gpx_card_settings", parts.toSet())
    }
}
