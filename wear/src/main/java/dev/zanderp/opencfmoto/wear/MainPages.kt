// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.PagerState
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// ---- State shown by the pages (filled by WearMainActivity.render()) ----

enum class LockStep { IDLE, CONFIRM, SENDING }

sealed class Ring {
    data object None : Ring()
    data object Summary : Ring()
    class Speed(val kmh: Int, val top: Int) : Ring()
}

class TripView(
    val status: String = "",
    val statusColor: Color = WatchColors.Secondary,
    val speed: String = "--",
    val unit: String = "",
    val unitColor: Color = WatchColors.Secondary,
    val dist: String = "--",
    val time: String = "--",
    val max: String = "--",
    /** null = hidden (last-ride card has three numbers only). */
    val avg: String? = "--",
    val pillColor: Color = WatchColors.PillText,
    val hint: Boolean = false,
    val ring: Ring = Ring.None,
    /** Road limit for the round sign, already in the rider's units; [over] = above it. */
    val limit: Int? = null,
    val over: Boolean = false,
)

class InfoView(
    val total: String = "--",
    val alt: String = "--",
    val heading: String = "--",
    val gps: String = "--",
    val battery: String = "--",
    val volume: String = "--",
    val batteryColor: Color = WatchColors.Text,
    val valueColor: Color = WatchColors.Text,
)

class ParkView(
    /** A parking spot is known. */
    val spot: Boolean = false,
    /** "Parked 5 min ago" or "No parking spot saved yet". */
    val ago: String = "",
    /** The D-pad page is useful only while connected to the bike. */
    val connected: Boolean = false,
    val lockVisible: Boolean = false,
    /** Idle with a spot: the pill that opens the compass (null = hidden). */
    val pill: String? = null,
)

class MainUi {
    var ambient by mutableStateOf(false)
    var trip by mutableStateOf(TripView())
    var info by mutableStateOf(InfoView())
    var park by mutableStateOf(ParkView())
    var lockStep by mutableStateOf(LockStep.IDLE)
    var photo by mutableStateOf<ImageBitmap?>(null)
    var trips by mutableStateOf<List<TripSummary>>(emptyList())
    var tripsMsg by mutableIntStateOf(R.string.trips_loading)
    /** 3.2: the group ride, when the phone is in one (the page shows only then). */
    var group by mutableStateOf(GroupView())
    var quick by mutableStateOf(QuickState())
    /** Bumped to send the pager back to page 0 (entering ambient). */
    var resetTick by mutableIntStateOf(0)
}

class MainActions(
    val key: (Int) -> Unit,
    val scroll: (Int) -> Unit,
    val lock: () -> Unit,
    val openFind: () -> Unit,
    val openTrip: (TripSummary) -> Unit,
    /** 3.2: send a quick message to the group (fuel / wait / stop / ok / help). */
    val quick: (String) -> Unit = {},
    /** 3.2: keep this spot on the phone (also with a long press on the ride page or the second physical button). */
    val mark: () -> Unit = {},
)

// ---- The pages: add one here to add a screen to the pager ----

class WatchPage(
    val key: String,
    /** Shown only when this says so (the group page, only in a group). */
    val visible: (MainUi) -> Boolean = { true },
    val content: @Composable (MainUi, MainActions, () -> Unit) -> Unit,
)

val WATCH_PAGES: List<WatchPage> = listOf(
    WatchPage("route") { ui, act, _ -> RoutePage(ui, act) },
    WatchPage("dash") { ui, act, goRoute -> DashPage(ui, act, goRoute) },
    WatchPage("group", visible = { it.group.active }) { ui, act, _ -> GroupPage(ui, act) },
    WatchPage("info") { ui, act, _ -> InfoPage(ui, act) },
    WatchPage("trips") { ui, act, _ -> TripsPage(ui, act) },
)

/** Pages whose list the bezel scrolls (instead of turning the Android Auto knob). */
val SCROLLING_PAGES = setOf("trips", "group")

@Composable
fun MainScreen(ui: MainUi, actions: MainActions, onPage: (String) -> Unit) {
    val pages = WATCH_PAGES.filter { it.visible(ui) }
    val pagerState: PagerState = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    // The list changes when the group appears or goes: always the current one, or the page of the group was taken for
    // another and the bezel moved Android Auto instead of the list.
    val pagesNow by rememberUpdatedState(pages)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagesNow.getOrNull(pagerState.currentPage)?.key ?: "" }.collect { onPage(it) }
    }
    LaunchedEffect(ui.resetTick) {
        if (ui.resetTick > 0) pagerState.scrollToPage(0)
    }
    AppScaffold {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            ui.photo?.let { photo ->
                Image(
                    bitmap = photo, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)))
            }
            HorizontalPagerScaffold(pagerState = pagerState) {
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize(), key = { pages.getOrNull(it)?.key ?: it }) { page ->
                    pages.getOrNull(page)?.content?.invoke(ui, actions) { scope.launch { pagerState.animateScrollToPage(0) } }
                }
            }
        }
    }
}

// ---- Page 0: the ride ----

@Composable
private fun RoutePage(ui: MainUi, act: MainActions) {
    val t = ui.trip
    ScreenScaffold { _ ->
        Box(
            Modifier.fillMaxSize().combinedClickable(
                interactionSource = null, indication = null, onLongClick = { if (ui.park.connected) act.mark() }, onClick = {},
            ),
        ) {
            SpeedRing(t.ring, Modifier.fillMaxSize())
            t.limit?.let { LimitSign(it, Modifier.align(Alignment.CenterEnd).padding(end = 20.dp)) }
            Column(
                modifier = Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, top = 24.dp, bottom = 30.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Design review 21 Dec: speed first (hero), its unit, then the status line, away from the time at the top.
                Num(t.speed, 60, if (t.over) WatchColors.Red else WatchColors.Text)
                Text(t.unit, color = t.unitColor, fontSize = 12.sp, maxLines = 1, textAlign = TextAlign.Center)
                Text(
                    t.status, color = t.statusColor, fontSize = 13.sp, maxLines = 1,
                    textAlign = TextAlign.Center, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp),
                )
                // One secondary pair (distance, time); nothing when there is no data yet.
                if (t.dist != "--" || t.time != "--") {
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Pill(t.dist, t.pillColor)
                        Pill(t.time, t.pillColor)
                    }
                }
                val pill = ui.park.pill
                if (pill != null) {
                    Box(
                        Modifier.padding(top = 4.dp).clip(RoundedCornerShape(12.dp))
                            .combinedClickable(onClick = act.openFind),
                    ) { Pill(pill, WatchColors.Gold, bold = true) }
                } else if (t.ring is Ring.Summary) {
                    // After a ride: the top speed too (the summary shows more than the ride page).
                    Row(Modifier.padding(top = 4.dp)) { Pill(t.max, t.pillColor) }
                }
                if (t.hint) {
                    Text(
                        stringResource(R.string.hint_logging_off), color = WatchColors.Amber, fontSize = 10.sp,
                        textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

/** The road limit, as the sign: white, red ring, black number. */
@Composable
private fun LimitSign(limit: Int, modifier: Modifier) {
    Box(modifier.size(34.dp).background(WatchColors.Red, CircleShape).padding(4.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
        Text(limit.toString(), color = Color.Black, fontSize = if (limit > 99) 11.sp else 13.sp, fontWeight = FontWeight.Black, maxLines = 1)
    }
}

/** 270 degree speed ring (gap at the bottom, where the page indicator sits). Hidden in ambient mode. */
@Composable
private fun SpeedRing(ring: Ring, modifier: Modifier) {
    if (ring is Ring.None) return
    Canvas(modifier) {
        val stroke = 5.dp.toPx()
        val inset = 4.dp.toPx() + stroke / 2f
        val side = min(size.width, size.height)
        val topLeft = Offset((size.width - side) / 2f + inset, (size.height - side) / 2f + inset)
        val box = Size(side - 2 * inset, side - 2 * inset)
        val start = 135f
        val sweep = 270f
        fun frac(kmh: Int) = (kmh.toFloat() / 140f).coerceIn(0f, 1f)
        drawArc(Color(0x26FFFFFF), start, sweep, false, topLeft, box, style = Stroke(stroke, cap = StrokeCap.Round))
        when (ring) {
            is Ring.Summary -> drawArc(
                Color(0x80D1A955), start, sweep, false, topLeft, box, style = Stroke(stroke, cap = StrokeCap.Round),
            )
            is Ring.Speed -> {
                if (ring.kmh > 0) {
                    drawArc(
                        if (ring.kmh >= 120) WatchColors.Red else WatchColors.Gold, start, sweep * frac(ring.kmh),
                        false, topLeft, box, style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
                val c = Offset(topLeft.x + box.width / 2f, topLeft.y + box.height / 2f)
                val r = box.width / 2f
                for (tk in intArrayOf(50, 90, 120)) {
                    val a = Math.toRadians((start + sweep * frac(tk)).toDouble())
                    drawLine(
                        Color(0x80FFFFFF),
                        Offset(c.x + ((r - stroke * 0.9f) * cos(a)).toFloat(), c.y + ((r - stroke * 0.9f) * sin(a)).toFloat()),
                        Offset(c.x + ((r + stroke * 0.9f) * cos(a)).toFloat(), c.y + ((r + stroke * 0.9f) * sin(a)).toFloat()),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }
                if (ring.top > 0) {
                    val a = Math.toRadians((start + sweep * frac(ring.top)).toDouble())
                    drawCircle(
                        Color.White, stroke * 0.6f,
                        Offset(c.x + (r * cos(a)).toFloat(), c.y + (r * sin(a)).toFloat()),
                    )
                }
            }
            else -> Unit
        }
    }
}

// ---- Page 1: Android Auto D-pad ("dash control"); without the bike it is "find my bike" ----

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PadKey(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    container: Color = WatchColors.Pill,
    content: Color = Color.White,
    fontSize: Int = 18,
) {
    val view = LocalView.current
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .combinedClickable(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onClick()
                },
                onLongClick = onLongClick?.let { f ->
                    {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        f()
                    }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = content, fontSize = fontSize.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun DashPage(ui: MainUi, act: MainActions, goRoute: () -> Unit) {
    val p = ui.park
    if (!p.connected) {
        FindBikePage(p, act)
        return
    }
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(
            state = state, contentPadding = padding,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(R.string.pad_title), color = WatchColors.Gold, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                    )
                    Text(
                        stringResource(R.string.pad_hint), color = WatchColors.Secondary, fontSize = 11.sp,
                        maxLines = 1, textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                PadKey(
                    stringResource(R.string.btn_ok), { act.key(PhoneLink.KEY_ENTER) },
                    Modifier.fillMaxWidth(), container = WatchColors.Gold, content = Color.Black, fontSize = 18,
                )
            }
            item { PadKey("↩", { act.key(PhoneLink.KEY_BACK) }, Modifier.fillMaxWidth()) }
            item {
                // Up / down turn the Android Auto knob (lists, menus); a long press sends the old D-pad nudge.
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PadKey("◀", { act.key(PhoneLink.KEY_LEFT) }, Modifier.width(40.dp))
                    PadKey(
                        "▲", { act.scroll(-1) }, Modifier.width(40.dp),
                        onLongClick = { act.key(PhoneLink.KEY_UP) },
                    )
                    PadKey(
                        "▼", { act.scroll(1) }, Modifier.width(40.dp),
                        onLongClick = { act.key(PhoneLink.KEY_DOWN) },
                    )
                    PadKey("▶", { act.key(PhoneLink.KEY_RIGHT) }, Modifier.width(40.dp))
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PadKey("⌂", { act.key(PhoneLink.KEY_HOME) }, Modifier.width(48.dp))
                    PadKey("🎤", { act.key(PhoneLink.KEY_ASSISTANT) }, Modifier.width(48.dp), fontSize = 15)
                    PadKey("📊", goRoute, Modifier.width(48.dp), fontSize = 15)
                }
            }
        }
    }
}

@Composable
private fun FindBikePage(p: ParkView, act: MainActions) {
    ScreenScaffold { _ ->
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 28.dp)
                .clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = act.openFind),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.find_title), color = WatchColors.Gold, fontSize = 12.sp,
                fontWeight = FontWeight.Bold, maxLines = 1,
            )
            Image(
                painter = painterResource(R.drawable.ic_compass_arrow), contentDescription = null,
                modifier = Modifier.padding(top = 4.dp).size(56.dp),
            )
            Text(
                p.ago, color = WatchColors.PillText, fontSize = 14.sp, maxLines = 2,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp),
            )
            if (p.spot) {
                Box(Modifier.padding(top = 8.dp).height(48.dp), contentAlignment = Alignment.Center) {
                    Pill(stringResource(R.string.park_page_find), WatchColors.Gold, bold = true)
                }
            }
        }
    }
}

// ---- Page 2: clock, ride time, altitude, heading, GPS, phone battery, volume, lock ----

@Composable
private fun InfoCell(value: String, label: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Num(value, 18, color)
        Text(label, color = WatchColors.Secondary, fontSize = 10.sp, maxLines = 1, textAlign = TextAlign.Center)
    }
}

@Composable
private fun InfoPage(ui: MainUi, act: MainActions) {
    val i = ui.info
    val p = ui.park
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val clock = remember(now / 60_000) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now)) }
    val step = ui.lockStep
    ScreenScaffold(
        scrollState = state,
        timeText = {}, // this page shows the time big itself
        edgeButton = {
            if (p.lockVisible) {
                EdgeButton(
                    onClick = act.lock,
                    enabled = step != LockStep.SENDING,
                    colors = if (step == LockStep.CONFIRM) ButtonDefaults.buttonColors(
                        containerColor = WatchColors.Red, contentColor = Color.White,
                    ) else ButtonDefaults.filledTonalButtonColors(),
                ) {
                    Text(
                        stringResource(
                            when (step) {
                                LockStep.IDLE -> R.string.lock_bike
                                LockStep.CONFIRM -> R.string.lock_confirm
                                LockStep.SENDING -> R.string.lock_sending
                            },
                        ),
                        maxLines = 1,
                    )
                }
            }
        },
    ) { padding ->
        TransformingLazyColumn(
            state = state, contentPadding = padding,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Num(clock, 36, WatchColors.Text, Modifier.transformedHeight(this, spec)) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    InfoCell(i.total, stringResource(R.string.label_total), i.valueColor, Modifier.weight1())
                    InfoCell(i.alt, stringResource(R.string.label_alt), i.valueColor, Modifier.weight1())
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    InfoCell(i.heading, stringResource(R.string.label_heading), i.valueColor, Modifier.weight1())
                    InfoCell(i.gps, stringResource(R.string.label_gps), i.valueColor, Modifier.weight1())
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    InfoCell(i.battery, stringResource(R.string.label_battery), i.batteryColor, Modifier.weight1())
                    InfoCell(i.volume, stringResource(R.string.label_volume), i.valueColor, Modifier.weight1())
                }
            }
            if (p.connected) {
                item {
                    Box(Modifier.clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = act.mark).padding(8.dp)) {
                        Pill("📍 " + stringResource(R.string.mark_spot), WatchColors.Gold, bold = true)
                    }
                }
            }
            if (p.pill != null) {
                item {
                    Box(Modifier.clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = act.openFind)) {
                        Pill(p.pill, WatchColors.Gold, bold = true)
                    }
                }
            }
        }
    }
}

private fun Modifier.weight1(): Modifier = this.width(84.dp)

// ---- Page 3: recent trips ----

@Composable
private fun TripsPage(ui: MainUi, act: MainActions) {
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = state, timeText = { TimeText() }) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text(stringResource(R.string.trips_title)) }
            }
            if (ui.trips.isEmpty()) {
                item {
                    Text(
                        stringResource(ui.tripsMsg), color = WatchColors.Secondary, fontSize = 13.sp,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    )
                }
            }
            items(ui.trips.size, key = { ui.trips[it].id }) { n ->
                val t = ui.trips[n]
                val title = if (t.name.isNotBlank()) t.name else "${t.dateText()} · ${t.timeRange()}"
                val line = stringResource(R.string.trip_line, t.movingText(), Units.speed(t.avgKmh.toDouble()), Units.speed(t.maxKmh.toDouble()))
                val detail = if (t.name.isNotBlank()) "${t.dateText()} · ${t.timeRange()}\n$line" else line
                Card(
                    onClick = { act.openTrip(t) },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(title, color = WatchColors.Secondary, fontSize = 11.sp, maxLines = 1, textAlign = TextAlign.Center)
                        Num(t.kmText(), 20, WatchColors.Gold)
                        Text(detail, color = Color(0xFFE0E0E0), fontSize = 11.sp, maxLines = 2, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}
