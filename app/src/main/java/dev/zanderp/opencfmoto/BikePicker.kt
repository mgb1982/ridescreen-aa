// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * v2.3 · "Which bike is it?" — asked once after scanning a new bike's QR (and from the Garage).
 * The choice names the bike and, for confirmed models, applies the screen setup we know works
 * ([KnownDashes]) even when the dash's QR doesn't identify the model. "Other" keeps automatic.
 */
object BikePicker {
    enum class Model(val label: String, val dashKey: String?) {
        Z125X("Zontes 125X", "125x"),
        Z125V("Zontes 125V", "125x"),
        // 125D / 125E: same Carbit dash family (QR modelId 21322) and the same screen setup as the 125X, which a 125D rider used.
        Z125D("Zontes 125D", "125x"),
        Z125E("Zontes 125E", "125x"),
        // Thailand sells the 125X / 125V as 150 cc: same dash and software, so the same known screen setup.
        Z150X("Zontes 150X", "125x"),
        Z150V("Zontes 150V", "125x"),
        Z368G("Zontes 368G", "368"),
        Z368K("Zontes 368K", "368"),
        Z368E("Zontes 368E", "368"),
        // 703F: shares the 368's channel 21334 and 1024×425 panel (tester log, 23 Oct 2026).
        Z703F("Zontes 703F", "368"),
        // The same channel and panel, with Android Auto and the map on its dash (tester log and photos, 28 Dec 2026).
        // The 703R is not here: no log of it yet.
        Z703RR("Zontes 703RR", "368"),
        OTHER("", null),
    }

    private const val PREFS = "bike_model"

    private fun key(raw: String) = "m_" + raw.hashCode().toString(16)

    fun modelFor(ctx: Context, raw: String?): Model? {
        if (raw == null) return null
        val name = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(raw), null)
        return name?.let { runCatching { Model.valueOf(it) }.getOrNull() }
    }

    /** The selected bike's model, if the rider picked one. */
    fun selected(ctx: Context): Model? = modelFor(ctx, BikeMemory.lastRaw(ctx))

    private fun set(ctx: Context, raw: String, model: Model) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key(raw), model.name).apply()
        if (model.label.isNotEmpty()) BikeMemory.rename(ctx, raw, model.label)
        LogBus.log("[bike] model for this bike: ${model.name}${model.dashKey?.let { " → known screen setup '$it'" } ?: " (automatic)"}")
    }

    /** Ask once per bike, right after its QR was saved. */
    fun maybeAsk(activity: Activity, raw: String, onDone: () -> Unit = {}) {
        if (modelFor(activity, raw) != null) { onDone(); return }
        show(activity, raw, onDone)
    }

    fun show(activity: Activity, raw: String, onDone: () -> Unit = {}) {
        if (activity.isFinishing || activity.isDestroyed) { onDone(); return }
        val models = Model.values()
        val labels = models.map { if (it == Model.OTHER) activity.getString(R.string.bike_picker_other) else it.label }.toTypedArray()
        val current = modelFor(activity, raw)?.let { models.indexOf(it) } ?: -1
        var done = false
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.bike_picker_title)
            .setSingleChoiceItems(labels, current) { d, which ->
                set(activity, raw, models[which])
                done = true
                d.dismiss()
            }
            .setOnDismissListener { if (!done) set(activity, raw, Model.OTHER); onDone() }
            .show()
    }
}
