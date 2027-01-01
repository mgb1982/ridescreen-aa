// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Which activity draws a settings block: the old Setup screen or the old Controls screen. */
enum class SettingsHost { SETUP, CONTROLS }

/**
 * The sections of the Settings hub ([SettingsHubActivity]). Pure data, no Android types, so the
 * mapping "which block belongs to which section" is unit-tested.
 */
enum class SettingsSection(val key: String, val host: SettingsHost, /** Listed in the settings of the classic menus ([MenuLayout]). */ val classic: Boolean = true) {
    CONNECTION("connection", SettingsHost.SETUP),
    DISPLAY("display", SettingsHost.SETUP),
    DASHBOARD("dashboard", SettingsHost.CONTROLS),
    HANDLEBAR("handlebar", SettingsHost.CONTROLS),
    ROUTE("route", SettingsHost.SETUP),
    WATCH("watch", SettingsHost.SETUP),
    PRIVACY("privacy", SettingsHost.SETUP),
    ADVANCED("advanced", SettingsHost.SETUP),

    // The same blocks, by what they are for: each is opened from its tab in the menus of 3.2.
    FIT("fit", SettingsHost.SETUP, classic = false),
    ON_CONNECT("on_connect", SettingsHost.SETUP, classic = false),
    TROUBLE("trouble", SettingsHost.SETUP, classic = false),
    RAIN("rain", SettingsHost.SETUP, classic = false),
    POWER("power", SettingsHost.SETUP, classic = false),
    WRIST("wrist", SettingsHost.SETUP, classic = false),
    BIKES("bikes", SettingsHost.SETUP, classic = false),
    LABS("labs", SettingsHost.SETUP, classic = false),
    ;

    companion object {
        const val EXTRA = "section"
        fun fromKey(key: String?): SettingsSection? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Cards of `activity_setup.xml` / `activity_controls.xml`. Each block is one card (ids `card_*`) and
 * belongs to exactly one section. `section == null` means "only in the legacy full screen"
 * (Controls' navigate-to and on-screen pad). Order = order of the cards in the XML.
 */
enum class SettingsBlock(val section: SettingsSection?, val host: SettingsHost) {
    // Setup
    START(SettingsSection.CONNECTION, SettingsHost.SETUP),
    CONNECTION_OPTIONS(SettingsSection.CONNECTION, SettingsHost.SETUP),
    RESUME(SettingsSection.CONNECTION, SettingsHost.SETUP),
    DISPLAY_MAIN(SettingsSection.DISPLAY, SettingsHost.SETUP),
    THEME(SettingsSection.DISPLAY, SettingsHost.SETUP),
    POWER(SettingsSection.DISPLAY, SettingsHost.SETUP),
    ROUTE_EXTRAS(SettingsSection.ROUTE, SettingsHost.SETUP),
    WATCH(SettingsSection.WATCH, SettingsHost.SETUP),
    PRIVACY(SettingsSection.PRIVACY, SettingsHost.SETUP),
    ADV_PROFILE(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_LAYOUT(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_VIDEO(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_RESOLUTION(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_TOUCH(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_TRANSPORT(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_RECOVERY(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_CLOCKLAB(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_DIAGNOSTICS(SettingsSection.ADVANCED, SettingsHost.SETUP),
    ADV_BIKES(SettingsSection.ADVANCED, SettingsHost.SETUP),

    // Controls
    DASHBOARD(SettingsSection.DASHBOARD, SettingsHost.CONTROLS),
    HANDLEBAR_BUTTONS(SettingsSection.HANDLEBAR, SettingsHost.CONTROLS),
    PRESS_DELAYS(SettingsSection.HANDLEBAR, SettingsHost.CONTROLS),
    BT_HELPER(SettingsSection.HANDLEBAR, SettingsHost.CONTROLS),
    SPEED_VOLUME(SettingsSection.HANDLEBAR, SettingsHost.CONTROLS),
    NAV(null, SettingsHost.CONTROLS),
    PAD(null, SettingsHost.CONTROLS),
    ;
}

enum class RideExtra { LOG, PARKING, RAIN, TURNS }

object SettingsSections {
    private val now: Map<SettingsSection, List<SettingsBlock>> = mapOf(
        SettingsSection.FIT to listOf(SettingsBlock.DISPLAY_MAIN, SettingsBlock.THEME, SettingsBlock.ADV_LAYOUT, SettingsBlock.ADV_RESOLUTION, SettingsBlock.ADV_TOUCH),
        SettingsSection.ON_CONNECT to listOf(SettingsBlock.CONNECTION_OPTIONS, SettingsBlock.RESUME, SettingsBlock.ROUTE_EXTRAS),
        SettingsSection.TROUBLE to listOf(SettingsBlock.START, SettingsBlock.ADV_PROFILE, SettingsBlock.ADV_TRANSPORT, SettingsBlock.ADV_RECOVERY),
        SettingsSection.RAIN to listOf(SettingsBlock.ROUTE_EXTRAS),
        SettingsSection.POWER to listOf(SettingsBlock.POWER),
        SettingsSection.WRIST to listOf(SettingsBlock.ROUTE_EXTRAS, SettingsBlock.WATCH),
        SettingsSection.BIKES to listOf(SettingsBlock.ADV_BIKES),
        SettingsSection.LABS to listOf(SettingsBlock.ADV_VIDEO, SettingsBlock.ADV_CLOCKLAB, SettingsBlock.ADV_DIAGNOSTICS),
    )

    /** Blocks drawn for [section]; [host] is a sanity filter (a section lives in one activity). */
    fun blocksFor(section: SettingsSection): List<SettingsBlock> =
        now[section] ?: SettingsBlock.entries.filter { it.section == section }

    /** [SettingsBlock.ROUTE_EXTRAS] is four things in one card: the ones [section] shows (record rides, parking, rain, turns on the watch). */
    fun extrasFor(section: SettingsSection?): Set<RideExtra> = when (section) {
        SettingsSection.ON_CONNECT -> setOf(RideExtra.LOG, RideExtra.PARKING)
        SettingsSection.RAIN -> setOf(RideExtra.RAIN)
        SettingsSection.WRIST -> setOf(RideExtra.TURNS)
        else -> RideExtra.entries.toSet()
    }

    /** Where the new menus have the block [block] of the classic section [section]. */
    fun nowFor(section: SettingsSection, block: SettingsBlock): SettingsSection =
        if (now.values.none { block in it }) section else now.entries.first { block in it.value }.key

    /**
     * True if [block] stays visible when its host opens with [section]. With no section the Setup
     * screen shows everything (legacy full screen) and the Controls screen is "Mando": only the
     * destination search and the D-pad.
     */
    fun visible(block: SettingsBlock, section: SettingsSection?): Boolean = when {
        section != null -> block in blocksFor(section)
        block.host == SettingsHost.CONTROLS -> block == SettingsBlock.NAV || block == SettingsBlock.PAD
        else -> true
    }
}
