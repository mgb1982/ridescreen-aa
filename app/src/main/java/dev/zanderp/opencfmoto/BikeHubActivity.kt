// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** "Bike" tab: garage, keyless key, OBD, 0-100 timer, upkeep. Only changes where each screen is opened from. */
class BikeHubActivity : HubActivity() {
    override val tab = NavTab.BIKE
    override val titleRes = R.string.tab_bike

    override fun slots() = HubEntries.bike()

    override fun describe(item: HubItem): HubRow = when (item) {
        HubItem.GARAGE -> HubRow(R.drawable.ic_line_seat, 0xFF5B8DEF.toInt(), getString(R.string.garage_garage), getString(R.string.hub_sub_garage))
        HubItem.LIFTOFF -> HubRow(R.drawable.ic_line_live, RideColors.of(this, R.color.brand_gold), getString(R.string.lo_title), getString(R.string.lo_sub))
        HubItem.PKE_BATTERY -> HubRow(R.drawable.ic_line_power, 0xFF5FD07A.toInt(), clean(R.string.pke_entry), getString(R.string.hub_key_sub))
        HubItem.PKE_LOCK -> HubRow(R.drawable.ic_line_lock, RideColors.of(this, R.color.brand_gold), clean(R.string.pke_unlock_entry), getString(R.string.hub_key_sub))
        HubItem.OBD -> HubRow(R.drawable.ic_line_dash, 0xFF4FB6A6.toInt(), clean(R.string.obd_entry), getString(R.string.hub_sub_obd))
        HubItem.BIKE_DATA -> HubRow(R.drawable.ic_line_gauge, 0xFF4FB6A6.toInt(), getString(R.string.bike_data_title), getString(R.string.bike_data_sub))
        HubItem.OBD_THROTTLE -> HubRow(R.drawable.ic_line_gauge, 0xFF4FB6A6.toInt(), getString(R.string.obd_throttle_reset_title),
            getString(R.string.obd_throttle_reset_sub, ThrottleScale.capText(ObdLive.throttleCapNow(this))))
        HubItem.CHRONO -> HubRow(R.drawable.ic_line_gauge, 0xFFE5774E.toInt(), getString(R.string.chr_open))
        HubItem.MAINTENANCE -> HubRow(R.drawable.ic_line_maint, 0xFF4FB6A6.toInt(), getString(R.string.home_tile_maint))
        HubItem.FUEL -> HubRow(R.drawable.ic_line_fuel, 0xFFE5774E.toInt(), getString(R.string.home_tile_fuel), getString(R.string.home_tile_fuel_sub))
        HubItem.CRASH -> HubRow(R.drawable.ic_line_alert, 0xFFE05A5A.toInt(), getString(R.string.crash_title), getString(R.string.hub_sub_crash))
        HubItem.REMOTE_PAD -> HubRow(R.drawable.ic_line_pad, 0xFF5B8DEF.toInt(), getString(R.string.home_big_pad), getString(R.string.home_big_controls_sub))
        HubItem.HANDLEBAR -> HubRow(R.drawable.ic_tune, 0xFF5B8DEF.toInt(), getString(R.string.controls_controls))
        HubItem.CONNECT_MODE -> HubRow(R.drawable.ic_line_dash, 0xFF4FB6A6.toInt(), getString(R.string.rt_connect_mode),
            getString(if (ConnectMode.load(this) == ConnectMode.MAP) R.string.connect_mode_map else R.string.connect_mode_aa))
        else -> HubRow(R.drawable.ic_line_check, 0xFF5B8DEF.toInt(), item.name)
    }

    override fun onItem(item: HubItem) {
        when (item) {
            HubItem.GARAGE -> GarageActivity.start(this)
            HubItem.LIFTOFF -> startActivity(android.content.Intent(this, LiftOffActivity::class.java))
            HubItem.PKE_BATTERY -> PkeBatteryUi.show(this)
            HubItem.PKE_LOCK -> PkeUnlockUi.show(this)
            HubItem.OBD -> ObdProbeUi.show(this)
            HubItem.BIKE_DATA -> startActivity(android.content.Intent(this, BikeDataActivity::class.java))
            HubItem.OBD_THROTTLE -> com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.obd_throttle_reset_title)
                .setMessage(R.string.obd_throttle_reset_confirm)
                .setPositiveButton(R.string.obd_throttle_reset_do) { _, _ -> ObdLive.resetThrottleCap(this); render() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            HubItem.CHRONO -> startActivity(android.content.Intent(this, ChronoActivity::class.java))
            HubItem.MAINTENANCE -> MaintenanceActivity.start(this)
            HubItem.FUEL -> FuelActivity.start(this)
            HubItem.CRASH -> CrashSettingsActivity.start(this)
            HubItem.REMOTE_PAD -> HudViewActivity.start(this, openControls = true)
            HubItem.HANDLEBAR -> startActivity(android.content.Intent(this, ControlsActivity::class.java))
            HubItem.CONNECT_MODE -> chooseConnectMode()
            else -> Unit
        }
    }

    /** What Connect shows on the dash (it was a toggle on Home): kept between launches, locked while linking or projecting. */
    private fun chooseConnectMode() {
        val phase = ConnectionState.phase
        if (phase.busy || phase == Phase.STREAMING || phase == Phase.MIRRORING) {
            android.widget.Toast.makeText(this, R.string.rt_connect_mode_locked, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val modes = arrayOf(ConnectMode.ANDROID_AUTO, ConnectMode.MAP)
        val names = arrayOf(getString(R.string.connect_mode_aa), getString(R.string.connect_mode_map))
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rt_connect_mode)
            .setSingleChoiceItems(names, modes.indexOf(ConnectMode.load(this)).coerceAtLeast(0)) { d, i ->
                if (modes[i] != ConnectMode.load(this)) {
                    ConnectMode.save(this, modes[i])
                    LogBus.log("→ Connect mode: ${modes[i].stored}")
                }
                d.dismiss()
                render()
            }
            .show()
    }
}
