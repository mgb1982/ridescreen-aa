// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * The designs a swipe goes through, for the Style sheet and for the preview on Home: the imported ones that can be
 * used today, then the ones of the app ([DashOwnPacks] and the built-in ones). One place, so both have the same order and apply the choice the same way.
 */
internal object DashStyleChoices {
    sealed class Choice {
        data class Builtin(val design: DashboardMode.Design) : Choice()
        data class Imported(val inst: DashPackStore.Installed) : Choice()
    }

    fun list(ctx: Context): List<Choice> = DashStyleRows.swipeOrder(
        DashOwnPacks.imported(ctx).filter { DashPackUi.availableToday(it) }.map { Choice.Imported(it) },
        DashOwnPacks.offered(ctx).map { Choice.Imported(it) } + DashboardMode.Design.entries.map { Choice.Builtin(it) },
    )

    fun currentIndex(ctx: Context, list: List<Choice>): Int {
        val active = DashboardMode.activePack(ctx)
        val design = DashboardMode.design(ctx)
        return list.indexOfFirst {
            if (active != null) it is Choice.Imported && it.inst.pack.id == active.pack.id
            else it is Choice.Builtin && it.design == design
        }.coerceAtLeast(0)
    }

    fun name(ctx: Context, c: Choice): String = when (c) {
        is Choice.Builtin -> ctx.getString(DashStyleSheet.designLabelRes(c.design))
        is Choice.Imported -> DashPackUi.name(ctx, c.inst)
    }

    /** Saves the next (1) or previous (-1) design, which also changes the dash if it is up. False: there is no other. */
    fun step(ctx: Context, delta: Int): Boolean {
        val list = list(ctx)
        val i = DashStyleRows.neighbour(currentIndex(ctx, list), delta, list.size) ?: return false
        when (val target = list[i]) {
            is Choice.Builtin -> DashboardMode.setDesign(ctx, target.design)
            is Choice.Imported -> DashboardMode.setPack(ctx, target.inst.pack.id)
        }
        return true
    }
}
