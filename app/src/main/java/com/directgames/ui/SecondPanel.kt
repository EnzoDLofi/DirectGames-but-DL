package com.directgames.ui

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.directgames.R
import com.directgames.core.Look
import com.directgames.core.Lossless
import com.directgames.core.Settings
import com.directgames.play.GameActivity
import com.directgames.play.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/** The pages of the other screen, as Settings.secondPage keeps them. */
object SecondPage { const val NUMBERS = 0; const val MENU = 1 }

private val CARD = RoundedCornerShape(14.dp)
private val GAP = 8.dp

/** What the screen without the game shows (play/SecondScreen.kt). */
@Composable
fun SecondPanel(a: GameActivity) = Box(Modifier.fillMaxSize().background(Night)) {
    val asleep = a.second.dark && !a.menu
    SideEffect { a.second.light(!asleep) }
    val busy = a.loading || a.problem != null
    when {
        asleep -> Box(Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, null) { a.second.sleep(false) })
        // The first screen says what is going on.
        busy || a.paused || a.editor != null || a.tuner != null -> {
            Backdrop(a.game?.art?.takeIf { it.isFile } ?: a.game?.picture())
            if (a.paused && !a.second.swapped) Box(Modifier.align(Alignment.Center)) { PillButton("Resume", main = true) { a.resume() } }
        }
        else -> {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Indigo.copy(alpha = 0.22f), Color.Transparent, Indigo.copy(alpha = 0.12f)))))
            // The controller opened the menu: it is shown, and afterwards what was there before.
            val page = if (a.menu) SecondPage.MENU else Settings.secondPage
            fun go(to: Int) { if (to != SecondPage.MENU) a.menu = false; a.picks.open = null; Settings.secondPage = to }
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (page == SecondPage.MENU) MenuBody(a, Modifier.fillMaxSize(), beside = true)
                    else NumbersPage(a) { tab -> Settings.menuTab = tab; go(SecondPage.MENU) }
                }
                PanelBar(page, { go(it) }, { a.second.swap() }) { a.menu = false; a.second.sleep(true) }
            }
        }
    }
}

@Composable
internal fun PanelBar(page: Int, onPage: (Int) -> Unit, onSwap: () -> Unit, onSleep: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    @Composable fun RowScope.button(picture: Int, name: String, on: Boolean, act: () -> Unit) = Box(
        Modifier.weight(1f).fillMaxHeight().choice(RoundedCornerShape(24.dp)) { act() }.semantics { contentDescription = name }
            .then(if (on) Modifier.background(Brush.horizontalGradient(listOf(Cyan.copy(alpha = 0.35f), Indigo.copy(alpha = 0.35f)))) else Modifier),
        contentAlignment = Alignment.Center,
    ) { Image(painterResource(picture), null, Modifier.size(24.dp).alpha(if (on) 1f else 0.7f)) }
    Row(Modifier.fillMaxWidth().height(56.dp).glass(shape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        button(R.drawable.numbers, "Performance", page == SecondPage.NUMBERS) { onPage(SecondPage.NUMBERS) }
        button(R.drawable.sliders, "Settings", page == SecondPage.MENU) { onPage(SecondPage.MENU) }
        button(R.drawable.swap, "Swap screens", false, onSwap)
        button(R.drawable.moon, "Off", false, onSleep)
    }
}

/** How a game runs: read again and again, but only while it is looked at. */
@Composable
private fun NumbersPage(a: GameActivity, onMore: (Int) -> Unit) {
    var now by remember { mutableStateOf<GameActivity.Numbers?>(null) }
    var fps by remember { mutableFloatStateOf(0f) }
    var low by remember { mutableIntStateOf(0) }
    val past = remember { mutableStateListOf<Float>() }
    LaunchedEffect(Unit) { while (isActive) { now = withContext(Dispatchers.IO) { runCatching { a.numbers() }.getOrNull() } ?: now; delay(1000) } }
    LaunchedEffect(Unit) {
        while (isActive) {
            val s = Screen.stats()
            fps = if (s.made) s.shown else s.fps
            low = if (s.slowMs > 0) (1000 / s.slowMs).roundToInt() else 0
            past += fps
            while (past.size > PAST) past.removeAt(0)
            delay(500)
        }
    }
    val look = a.game?.look ?: Look()
    // What was on last comes back with the next touch.
    var made by remember { mutableIntStateOf(0) }
    var scaling by remember { mutableIntStateOf(0) }
    if (look.made != 0) SideEffect { made = look.made }
    if (look.scaling != 0) SideEffect { scaling = look.scaling }
    Numbers(
        fps, low, past, now?.load?.busy, now?.load?.heat, now?.load?.chipBusy, now?.load?.chipHeat, now?.load?.used ?: 0, now?.load?.total ?: 0, now?.battery, now?.watts ?: 0f, now?.charging == true,
    ) {
        val limits = a.limits()
        Quick("Frame limit", if (a.limited == 0) "Off" else "${a.limited}", a.limited != 0, { onMore(1) }) { a.choose(limits[(limits.indexOf(a.limited) + 1) % limits.size]) }
        Quick("Frame generation", if (look.made == 0) "Off" else "${Look.MADE[look.made]} ×${look.times}", look.made != 0, { onMore(1) }) {
            a.look(look.copy(made = if (look.made != 0) 0 else if (made != 0) made else if (Lossless.there) Look.LSFG else Look.WFG))
        }
        Quick("Upscaling", Look.SCALING[look.scaling] ?: "Off", look.scaling != 0, { onMore(2) }) { a.look(look.copy(scaling = if (look.scaling != 0) 0 else if (scaling != 0) scaling else 3)) }
        Volume()
    }
}

private const val PAST = 80

/** The page itself; everything takes its share of whatever size the screen has. */
@Composable
internal fun Numbers(fps: Float, low: Int, past: List<Float>, busy: Float?, heat: Int?, chip: Float?, chipHeat: Int?, used: Long, total: Long, battery: Int?, watts: Float, charging: Boolean, quick: @Composable RowScope.() -> Unit) =
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(GAP)) {
        Row(Modifier.weight(1.25f).fillMaxWidth().card(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.widthIn(min = 104.dp)) {
                Name("${fps.roundToInt()}", color = Cyan, fontWeight = FontWeight.ExtraBold, style = MaterialTheme.typography.displayMedium, maxLines = 1)
                Name("FPS" + if (low > 0) "  ·  1 % low $low" else "", color = Color.White.copy(alpha = 0.65f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            Graph(past, Modifier.weight(1f).fillMaxHeight().padding(vertical = 4.dp))
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(GAP)) {
            Tile("Processor", busy?.let(::percent) ?: "–", heat?.let { "$it °C" }, busy)
            Tile("Graphics", chip?.let(::percent) ?: "–", chipHeat?.let { "$it °C" }, chip, full = false)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(GAP)) {
            Tile("Memory", if (total > 0) "${gb(used)} GB" else "–", if (total > 0) "/ ${gb(total)}" else null, if (total > 0) used.toFloat() / total else null)
            Tile("Battery", battery?.let { "$it %" } ?: "–", if (watts > 0.05f) (if (charging) "+" else "") + String.format(Locale.getDefault(), "%.1f W", watts) else null, battery?.let { it / 100f }, full = false)
        }
        Row(Modifier.weight(0.95f), horizontalArrangement = Arrangement.spacedBy(GAP), content = quick)
    }

@Composable
private fun Modifier.card() = clip(CARD).background(Color.White.copy(alpha = 0.06f)).padding(horizontal = 14.dp, vertical = 8.dp)

/** [full]: much of it is a warning. */
@Composable
private fun RowScope.Tile(title: String, value: String, beside: String?, part: Float?, full: Boolean = true) = Column(Modifier.weight(1f).fillMaxHeight().card(), verticalArrangement = Arrangement.SpaceBetween) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.weight(1f), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (beside != null) Name(beside, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
    Name(value, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge, maxLines = 1)
    Share(part ?: 0f, 5.dp, full && (part ?: 0f) > 0.9f)
}

@Composable
private fun Share(part: Float, height: Dp, warn: Boolean) = Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.12f))) {
    Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(Brush.horizontalGradient(if (warn) listOf(Color(0xFFF59E0B), Color(0xFFEF4444)) else listOf(Cyan, Indigo))))
}

/** Changes with a touch; one that stays longer opens the menu there. */
@Composable
internal fun RowScope.Quick(title: String, value: String, on: Boolean, onMore: () -> Unit, onClick: () -> Unit) = Column(
    Modifier.weight(1f).fillMaxHeight().choice(CARD, onLong = onMore, onClick = onClick)
        .background(if (on) Brush.linearGradient(listOf(Cyan.copy(alpha = 0.42f), Indigo.copy(alpha = 0.5f))) else Brush.linearGradient(listOf(Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.06f))))
        .padding(horizontal = 11.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.SpaceBetween,
) {
    Text(title, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(value, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** The phone's volume, moved with a finger. */
@Composable
private fun RowScope.Volume() {
    val audio = LocalContext.current.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val most = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var now by remember { mutableIntStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    LaunchedEffect(Unit) { while (isActive) { delay(700); now = audio.getStreamVolume(AudioManager.STREAM_MUSIC) } }
    fun to(part: Float) { val v = (part.coerceIn(0f, 1f) * most).roundToInt(); if (v != now) { now = v; runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } } }
    Column(
        Modifier.weight(1f).fillMaxHeight().clip(CARD).background(Color.White.copy(alpha = 0.06f))
            .pointerInput(Unit) { detectTapGestures { to(it.x / size.width) } }
            .pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> c.consume(); to(c.position.x / size.width) } }
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("Volume", color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Name("${now * 100 / most} %", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        Share(now.toFloat() / most, 5.dp, false)
    }
}

/** The last forty seconds; the top is the fastest of them. */
@Composable
private fun Graph(past: List<Float>, modifier: Modifier) = Canvas(modifier) {
    val top = (past.maxOrNull() ?: 0f).coerceAtLeast(30f) * 1.1f
    for (n in 1..2) drawLine(Color.White.copy(alpha = 0.08f), Offset(0f, size.height * n / 3), Offset(size.width, size.height * n / 3))
    if (past.size < 2) return@Canvas
    val step = size.width / (PAST - 1)
    val from = size.width - step * (past.size - 1)
    val line = Path()
    past.forEachIndexed { i, v -> val x = from + i * step; val y = size.height * (1 - v / top); if (i == 0) line.moveTo(x, y) else line.lineTo(x, y) }
    val below = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(from, size.height); close() }
    drawPath(below, Brush.verticalGradient(listOf(Cyan.copy(alpha = 0.28f), Color.Transparent)))
    drawPath(line, Cyan, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun percent(part: Float) = "${(part * 100).roundToInt()} %"
private fun gb(mb: Long) = String.format(Locale.getDefault(), "%.1f", mb / 1024f)
