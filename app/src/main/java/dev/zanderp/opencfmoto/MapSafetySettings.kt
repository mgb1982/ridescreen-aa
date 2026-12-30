// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider

/** Wires the "Cameras and speed limit" section of the map options to the "safety" preferences. */
object MapSafetySettings {
    fun bind(activity: Activity) {
        val prefs = SafetyDataAndroid.prefs(activity)
        fun switch(id: Int, key: String) {
            val sw = activity.findViewById<MaterialSwitch>(id) ?: return
            sw.isChecked = SafetySettings.isOn(prefs.getBoolean(key))
            sw.setOnCheckedChangeListener { _, on -> prefs.putBoolean(key, on) }
        }
        switch(R.id.map_safety_enabled, SafetySettings.dataEnabledKey)
        switch(R.id.map_safety_voice_cameras, SafetySettings.cameraVoiceKey)
        switch(R.id.map_safety_voice_slow, SafetySettings.slowDownVoiceKey)
        switch(R.id.map_safety_bends, SafetySettings.bendsKey)

        val tol = SpeedLimitTolerance.current(
            prefs.getDouble(SpeedLimitTolerance.percentKey), prefs.getDouble(SpeedLimitTolerance.minimumKey),
        )
        fun slider(sliderId: Int, labelId: Int, res: Int, key: String, value: Double, range: ClosedFloatingPointRange<Double>) {
            val s = activity.findViewById<Slider>(sliderId) ?: return
            val label = activity.findViewById<TextView>(labelId)
            s.valueFrom = range.start.toFloat()
            s.valueTo = range.endInclusive.toFloat()
            s.value = Math.round(value).toFloat()
            label?.text = activity.getString(res, value.toInt())
            s.addOnChangeListener { _, v, fromUser ->
                label?.text = activity.getString(res, v.toInt())
                if (fromUser) prefs.putDouble(key, v.toDouble())
            }
        }
        slider(
            R.id.map_safety_tolerance, R.id.map_safety_tolerance_label, R.string.map_safety_tolerance,
            SpeedLimitTolerance.percentKey, tol.percent, SpeedLimitTolerance.percentRange,
        )
        slider(
            R.id.map_safety_minimum, R.id.map_safety_minimum_label, R.string.map_safety_minimum,
            SpeedLimitTolerance.minimumKey, tol.minimumKmh, SpeedLimitTolerance.minimumRange,
        )
    }
}
