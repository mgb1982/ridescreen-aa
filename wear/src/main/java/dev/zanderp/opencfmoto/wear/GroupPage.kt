// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text

/**
 * Group ride on the watch (3.2, same fields and look as the Apple Watch, D:\Claude\gpx-prueba-comun\reloj-diseno.md):
 * a header with how many ride and how far the next common stop is, the latest quick messages, up to 6 riders in the
 * dash's order (▲ ahead, ▼ behind, · alongside; orange = stopped, red = no signal) and the five quick messages as
 * buttons ("help" in red). Shown only while in a group.
 */
class GroupRider(
    val initials: String,
    val name: String,
    /** "moving" / "stopped" / "lost". */
    val st: String,
    /** Metres, rounded to 10 by the phone; null = unknown. */
    val m: Int?,
    /** "ahead" / "behind" / "unknown". */
    val dir: String,
)

class GroupAlert(val from: String, val k: String, val agoS: Int, val extra: String? = null)

class GroupView(
    val active: Boolean = false,
    val count: Int = 0,
    /** Metres to the next common stop, null if no shared route. */
    val stopM: Int? = null,
    val riders: List<GroupRider> = emptyList(),
    val alerts: List<GroupAlert> = emptyList(),
    /** Sending a quick message is allowed (the phone says so: below 5 km/h, or always from the watch). */
    val canSend: Boolean = true,
    /** (id, mine, kind) of the messages shown, to buzz once per new one. */
    val alertIds: List<Triple<String, Boolean, String>> = emptyList(),
)

/** The phone's "grp" object (WearGroup on the phone) as the page's state; inactive when null. */
fun groupFrom(o: org.json.JSONObject?): GroupView {
    if (o == null) return GroupView()
    val riders = ArrayList<GroupRider>()
    val r = o.optJSONArray("r")
    if (r != null) for (i in 0 until minOf(r.length(), 6)) {
        val x = r.optJSONObject(i) ?: continue
        riders += GroupRider(
            x.optString("i").take(3), x.optString("n").take(16), x.optString("st", "moving"),
            if (x.has("m")) x.optInt("m") else null, x.optString("d", "unknown"),
        )
    }
    val alerts = ArrayList<GroupAlert>()
    val ids = ArrayList<Triple<String, Boolean, String>>()
    val al = o.optJSONArray("al")
    if (al != null) for (i in 0 until minOf(al.length(), 2)) {
        val x = al.optJSONObject(i) ?: continue
        val k = x.optString("k").takeIf { it in QUICK_KINDS } ?: continue
        val mine = x.optString("from").isEmpty()
        alerts += GroupAlert(if (mine) "—" else x.optString("from"), k, x.optInt("ago"), x.optString("x").takeIf { it.isNotEmpty() })
        ids += Triple(x.optString("id"), mine, k)
    }
    return GroupView(
        active = true, count = o.optInt("n"), stopM = if (o.has("stop")) o.optInt("stop") else null,
        riders = riders, alerts = alerts, alertIds = ids,
    )
}

/** A message still counts as news when it reaches the watch this old (in ambient the watch asks once a minute). */
const val NEWS_S = 90

/**
 * The message to buzz for, or null: not seen, from someone else and recent. A message already there when the page
 * first looks is news too if it is recent: the first one of every ride never buzzed.
 */
fun newsKind(g: GroupView, seen: Set<String>): String? =
    g.alertIds.indices.firstOrNull { i ->
        val (id, mine, _) = g.alertIds[i]
        id !in seen && !mine && g.alerts[i].agoS <= NEWS_S
    }?.let { g.alertIds[it].third }

/** What a quick-message button shows: armed by the first tap, then what the phone answered. */
class QuickState(val kind: String = "", val step: String = "idle")

@Composable
fun quickText(s: QuickState): String = when {
    s.step == "armed" -> stringResource(R.string.msg_tap_again)
    s.step == "sending" -> stringResource(R.string.msg_sending)
    s.step == "sent" -> stringResource(R.string.msg_sent)
    s.step.startsWith("wait:") -> stringResource(R.string.msg_wait, s.step.removePrefix("wait:").toIntOrNull() ?: 10)
    s.step == "offline" -> stringResource(R.string.msg_offline)
    s.step == "nofix" -> stringResource(R.string.msg_nofix)
    s.step == "nogroup" -> stringResource(R.string.msg_nogroup)
    s.step == "unconfirmed" -> stringResource(R.string.msg_unconfirmed)
    else -> stringResource(R.string.msg_failed)
}

/** The five quick messages, in the order both apps show them. */
val QUICK_KINDS = listOf("fuel", "wait", "stop", "ok", "help")

object GroupUiColors {
    val Stopped = Color(0xFFFF9F0A)
    fun status(st: String): Color = when (st) {
        "stopped" -> Stopped
        "lost" -> WatchColors.Red
        else -> WatchColors.Green
    }
}

fun distanceLabel(m: Int?): String = when {
    m == null -> "--"
    else -> Units.short(m)
}

@Composable
fun kindLabel(k: String): String = stringResource(
    when (k) {
        "fuel" -> R.string.grp_fuel
        "wait" -> R.string.grp_wait
        "stop" -> R.string.grp_stop
        "help" -> R.string.grp_help
        else -> R.string.grp_ok
    },
)

fun kindIcon(k: String): String = when (k) {
    "fuel" -> "⛽"
    "wait" -> "✋"
    "stop" -> "🅿"
    "help" -> "🆘"
    else -> "👍"
}

@Composable
fun GroupPage(ui: MainUi, act: MainActions) {
    val g = ui.group
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(R.string.grp_count, g.count), color = WatchColors.Gold, fontSize = 15.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, textAlign = TextAlign.Center,
                    )
                    g.stopM?.let {
                        Text(
                            stringResource(R.string.grp_next_stop, distanceLabel(it)), color = WatchColors.Secondary,
                            fontSize = 12.sp, maxLines = 1, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            for (a in g.alerts.take(2)) {
                item { AlertCard(a) }
            }
            for (r in g.riders.take(6)) {
                item { RiderRow(r) }
            }
            if (g.canSend) {
                for (k in QUICK_KINDS) {
                    item {
                        Button(
                            onClick = { act.quick(k) },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            colors = if (k == "help") ButtonDefaults.buttonColors(
                                containerColor = WatchColors.Red, contentColor = Color.White,
                            ) else ButtonDefaults.filledTonalButtonColors(),
                        ) {
                            val q = ui.quick
                            Text(
                                "${kindIcon(k)}  " + if (q.kind == k && q.step != "idle") quickText(q) else kindLabel(k), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlertCard(a: GroupAlert) {
    val bg = if (a.k == "help") WatchColors.Red else Color(0xFF3A3020)
    val fg = if (a.k == "help") Color.White else WatchColors.Gold
    Box(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).background(bg, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column {
            Text(
                "${kindIcon(a.k)} ${a.from}: ${kindLabel(a.k)}", color = fg, fontSize = 14.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(a.extra, stringResource(R.string.grp_ago, a.agoS / 60 + if (a.agoS % 60 >= 30) 1 else 0))
                    .joinToString(" · "),
                color = fg.copy(alpha = 0.8f), fontSize = 11.sp, maxLines = 1,
            )
        }
    }
}

@Composable
private fun RiderRow(r: GroupRider) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(32.dp).background(GroupUiColors.status(r.st), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(r.initials, color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Black, maxLines = 1)
        }
        Text(
            r.name, color = WatchColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        val arrow = when (r.dir) { "ahead" -> "▲"; "behind" -> "▼"; else -> "·" }
        Text(
            if (r.st == "lost") "--" else "$arrow ${distanceLabel(r.m)}",
            color = if (r.st == "lost") WatchColors.Red else WatchColors.Secondary,
            fontSize = 13.sp, maxLines = 1, style = TabularStyle,
            modifier = Modifier.width(72.dp), textAlign = TextAlign.End,
        )
    }
}

/** Sample group for screenshots and design reviews (debug builds, intent extra "demo_group"). */
fun demoGroup(): GroupView = GroupView(
    active = true, count = 5, stopM = 6200,
    alerts = listOf(GroupAlert("Marta", "fuel", 40, "Repsol · 6,2 km")),
    riders = listOf(
        GroupRider("MA", "Marta", "moving", 320, "ahead"),
        GroupRider("JO", "Jordi", "moving", 80, "unknown"),
        GroupRider("LU", "Luis", "stopped", 1450, "behind"),
        GroupRider("AN", "Andrea", "lost", null, "behind"),
    ),
)
