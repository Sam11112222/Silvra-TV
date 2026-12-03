package xyz.sam1112220.silvra.tv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Border
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Tab
import androidx.tv.material3.TabDefaults
import androidx.tv.material3.TabRow
import androidx.tv.material3.TabRowDefaults
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import xyz.sam1112220.silvra.core.Positions
import xyz.sam1112220.silvra.core.model.Kind
import xyz.sam1112220.silvra.core.model.MediaItem
import xyz.sam1112220.silvra.core.model.SourceConfig
import xyz.sam1112220.silvra.core.model.VideoFile
import xyz.sam1112220.silvra.tv.ui.Accent
import xyz.sam1112220.silvra.tv.ui.Backdrop
import xyz.sam1112220.silvra.tv.ui.BadgeRow
import xyz.sam1112220.silvra.tv.ui.Charcoal
import xyz.sam1112220.silvra.tv.ui.CinemaBackground
import xyz.sam1112220.silvra.tv.ui.Glass
import xyz.sam1112220.silvra.tv.ui.GlassButton
import xyz.sam1112220.silvra.tv.ui.GlassEdge
import xyz.sam1112220.silvra.tv.ui.GlassStrong
import xyz.sam1112220.silvra.tv.ui.Ink
import xyz.sam1112220.silvra.tv.ui.LibrariesScreen
import xyz.sam1112220.silvra.tv.ui.Mist
import xyz.sam1112220.silvra.tv.ui.PosterCard
import xyz.sam1112220.silvra.tv.ui.PrimaryButton
import xyz.sam1112220.silvra.tv.ui.SectionTitle
import xyz.sam1112220.silvra.tv.ui.SettingsScreen
import xyz.sam1112220.silvra.tv.ui.Silver
import xyz.sam1112220.silvra.tv.ui.SilvraTheme
import xyz.sam1112220.silvra.tv.ui.SourceEditor
import xyz.sam1112220.silvra.tv.ui.badgesOf
import xyz.sam1112220.silvra.tv.ui.glassListColors
import xyz.sam1112220.silvra.tv.ui.requestWhenReady

/** Navigation targets inside the main activity. */
sealed interface Screen {
    data object Main : Screen
    data class Detail(val id: String) : Screen
    data class EditSource(val source: SourceConfig?, val type: SourceConfig.Type) : Screen
    data object Cloudflare : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Library.state.value.items.isEmpty() || savedInstanceState == null) Library.rescan()
        setContent { SilvraTheme { App(); xyz.sam1112220.silvra.tv.ui.UpdateDialog() } }
    }

    override fun onResume() {
        super.onResume()
        // Back from "install unknown apps": continue the pending update install.
        xyz.sam1112220.silvra.core.update.Updater.onResume(this)
    }
}

/** Height reserved at the top of every tab for the floating navigation pill. */
private val NavSpace = 92.dp

@Composable
private fun App() {
    var stack by remember { mutableStateOf(listOf<Screen>(Screen.Main)) }
    var tab by remember { mutableIntStateOf(0) }
    // Film opened last and a one-shot "put focus back" request, so Back from a detail page lands on that film again.
    val nav = remember { Nav() }
    val push: (Screen) -> Unit = { if (it is Screen.Detail) nav.lastOpened = it.id; stack = stack + it }
    val pop: () -> Unit = { stack = stack.dropLast(1); nav.restoreFocus = true }
    BackHandler(enabled = stack.size > 1) { pop() }
    // One silent update check per session, a few seconds after start.
    LaunchedEffect(Unit) { xyz.sam1112220.silvra.core.update.Updater.checkOnStartup() }
    CinemaBackground {
        // Main stays the same composable across pushes of Detail / EditSource only through its saved tab index; each
        // screen fades in so nothing flashes when it is swapped.
        AnimatedContent(targetState = stack.last(), transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(160)) }, label = "screen") { s ->
            when (s) {
                Screen.Main -> MainScreen(tab, { tab = it }, push, nav)
                is Screen.Detail -> DetailScreen(s.id, pop)
                is Screen.EditSource -> SourceEditor(s.source, s.type, onDone = { pop(); Library.rescan() }, onCancel = pop)
                Screen.Cloudflare -> xyz.sam1112220.silvra.tv.ui.CloudflareScreen()
            }
        }
    }
}

/** Focus bookkeeping shared by the tabs of the main screen. */
internal class Nav {
    var lastOpened: String? = null
    /** Poster focused last on Home (kept across tab switches). */
    var homeFocus: String? = null
    /** True once at launch and after each Back to the main screen; the visible tab consumes it. */
    var restoreFocus = true
}

/** Increments every time the activity resumes (back from the player), so progress and resume points refresh. */
@Composable
internal fun rememberResumeTick(): Int {
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    return tick
}

// ------------------------------------------------------------------ main: floating frosted pill navigation

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun MainScreen(tab: Int, setTab: (Int) -> Unit, push: (Screen) -> Unit, nav: Nav) {
    val tabs = listOf(R.string.tab_home, R.string.tab_movies, R.string.tab_shows, R.string.tab_libraries, R.string.tab_settings)
    val state by Library.state.collectAsState()
    val tabFocus = remember { List(tabs.size) { FocusRequester() } }
    Box(Modifier.fillMaxSize()) {
        // Libraries and Settings have no film to return to: drop a pending restore so it cannot fire later on Home.
        LaunchedEffect(tab) { if (tab >= 3) nav.restoreFocus = false }
        Crossfade(targetState = tab, animationSpec = tween(220), label = "tab") { t ->
            when (t) {
                0 -> HomeTab(push, nav, NavSpace)
                1 -> GridTab(movies = true, push = push, nav = nav)
                2 -> GridTab(movies = false, push = push, nav = nav)
                3 -> Box(Modifier.padding(top = NavSpace)) { LibrariesScreen(onEdit = { s, ty -> push(Screen.EditSource(s, ty)) }) }
                else -> Box(Modifier.padding(top = NavSpace)) { SettingsScreen(openCloudflare = { push(Screen.Cloudflare) }) }
            }
        }
        // Home paints its own layered scrims over the full-screen artwork; the other tabs get a soft top fade.
        if (tab != 0) Box(Modifier.fillMaxWidth().height(NavSpace).background(Brush.verticalGradient(listOf(Charcoal.copy(alpha = 0.92f), Color.Transparent))))
        // Three slots: logo (left), glass navigation (measured first, centred), status (right). The side slots share
        // what is left, so the navigation can never slide over the 银映 TV logo.
        Row(Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    color = Color.White, letterSpacing = 0.5.sp, maxLines = 1, overflow = TextOverflow.Clip)
            }
            // D-pad Up from content always enters on the active tab (never switches tabs by landing on a neighbour).
            Box(
                Modifier.padding(horizontal = 24.dp)
                    .focusProperties { enter = { tabFocus[tab] } }
                    .focusGroup()
                    .liquidGlassTrack()
                    .padding(5.dp),
            ) {
                TabRow(
                    selectedTabIndex = tab,
                    containerColor = Color.Transparent,
                    separator = { Spacer(Modifier.width(2.dp)) },
                    indicator = { positions, rowFocused -> positions.getOrNull(tab)?.let { GlassLens(it, rowFocused) } },
                ) {
                    tabs.forEachIndexed { i, res ->
                        // Light text on translucent glass at all times: white when active / focused, 60 % white otherwise.
                        Tab(selected = tab == i, onFocus = { setTab(i) }, modifier = Modifier.focusRequester(tabFocus[i]),
                            colors = TabDefaults.pillIndicatorTabColors(contentColor = NavInactive, selectedContentColor = Color.White,
                                focusedContentColor = Color.White, focusedSelectedContentColor = Color.White)) {
                            Text(stringResource(res), Modifier.padding(horizontal = 18.dp, vertical = 8.dp), fontSize = 16.sp,
                                fontWeight = if (tab == i) FontWeight.SemiBold else FontWeight.Medium)
                        }
                    }
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                androidx.compose.animation.AnimatedVisibility(visible = state.scanning, enter = fadeIn(tween(300)), exit = fadeOut(tween(600))) {
                    Row(Modifier.liquidGlassTrack().padding(start = 14.dp, end = 12.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.scanning), color = Silver, fontSize = 13.sp, maxLines = 1)
                        Spacer(Modifier.width(8.dp))
                        Spinner(Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

/** Inactive navigation labels: clean muted translucent white. */
private val NavInactive = Color.White.copy(alpha = 0.60f)

/**
 * Liquid Glass track: deep dark translucent capsule (rgba(20, 24, 34, 0.5)) with a faint frosted top lift and a hairline
 * specular border (rgba(255, 255, 255, 0.14)). Compose on Android has no backdrop blur, so translucency is the frost on
 * every Android version.
 */
private fun Modifier.liquidGlassTrack(): Modifier = clip(RoundedCornerShape(50))
    .background(Color(0x80141822))
    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.07f), Color.Transparent)))
    .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)), RoundedCornerShape(50))

/**
 * The sliding glass lens. It is drawn (not laid out) inside the indicator slot, from the selected tab's own bounds:
 * the slot stretches its child, which is what turned the old pill into a white block over every tab to its right.
 * Left edge and width glide with a spring; the lens is a translucent white capsule (0.24 → 0.16 vertical gradient,
 * a touch brighter while the bar has focus), a top specular sheen fading downwards, a crisp 1 dp top-lit rim and a
 * faint inner highlight. Never opaque, so the white label on it stays sharp.
 */
@Composable
private fun GlassLens(rect: androidx.compose.ui.unit.DpRect, rowFocused: Boolean) {
    val glide = spring<androidx.compose.ui.unit.Dp>(dampingRatio = 0.78f, stiffness = 380f)
    val left by animateDpAsState(rect.left, glide, label = "lensX")
    val width by animateDpAsState(rect.right - rect.left, glide, label = "lensW")
    val lift by animateFloatAsState(if (rowFocused) 1f else 0f, tween(220), label = "lensLift")
    Box(Modifier.fillMaxSize().drawBehind {
        val l = left.toPx()
        val w = width.toPx()
        val t = rect.top.toPx()
        val h = (rect.bottom - rect.top).toPx()
        if (w <= 0f || h <= 0f) return@drawBehind
        val r = androidx.compose.ui.geometry.CornerRadius(h / 2)
        val at = Offset(l, t)
        val sz = androidx.compose.ui.geometry.Size(w, h)
        val boost = 0.04f * lift
        drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f + boost), Color.White.copy(alpha = 0.16f + boost)), startY = t, endY = t + h),
            topLeft = at, size = sz, cornerRadius = r)
        drawRoundRect(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.35f), 0.55f to Color.Transparent, startY = t, endY = t + h),
            topLeft = at, size = sz, cornerRadius = r)
        val rim = 1.dp.toPx()
        drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.60f + 0.2f * lift), Color.White.copy(alpha = 0.10f)), startY = t, endY = t + h),
            topLeft = Offset(l + rim / 2, t + rim / 2), size = androidx.compose.ui.geometry.Size(w - rim, h - rim),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2 - rim / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(rim))
        val inset = 2.dp.toPx()
        drawRoundRect(Color.White.copy(alpha = 0.08f), topLeft = Offset(l + inset, t + inset), size = androidx.compose.ui.geometry.Size(w - 2 * inset, h - 2 * inset),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2 - inset), style = androidx.compose.ui.graphics.drawscope.Stroke(rim))
    })
}

/** Small dotted activity spinner for the scan status pill. */
@Composable
private fun Spinner(modifier: Modifier) {
    val t = rememberInfiniteTransition(label = "spin")
    val turn by t.animateFloat(0f, 8f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    androidx.compose.foundation.Canvas(modifier) {
        val r = size.minDimension / 2
        val dot = r * 0.22f
        val lead = turn.toInt()
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0 - 90.0)
            val age = ((lead - i) % 8 + 8) % 8
            drawCircle(Color.White.copy(alpha = 1f - age * 0.11f), radius = dot,
                center = Offset(center.x + (r - dot) * kotlin.math.cos(a).toFloat(), center.y + (r - dot) * kotlin.math.sin(a).toFloat()))
        }
    }
}

/** Alpha mask: the detail backdrop fades out towards the left (behind the text) and the bottom. */
private fun Modifier.cinemaMask(): Modifier = graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
    drawContent()
    drawRect(Brush.horizontalGradient(0f to Color.Transparent, 0.45f to Color.Black.copy(alpha = 0.85f), 1f to Color.Black), blendMode = BlendMode.DstIn)
    drawRect(Brush.verticalGradient(0f to Color.Black, 0.55f to Color.Black.copy(alpha = 0.7f), 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}

fun metaLine(c: Context, m: MediaItem): String = listOfNotNull(
    m.year.takeIf { it > 0 }?.toString(),
    m.rating.takeIf { it > 0 }?.let { String.format(java.util.Locale.ROOT, "★ %.1f", it) },
    m.genres,
    if (m.isSeries) c.getString(R.string.badge_episodes, m.files.size) else c.getString(R.string.movie),
).joinToString("  ·  ")

@Composable
private fun EmptyState(state: Library.State) {
    Box(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, top = NavSpace, bottom = 48.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.clip(RoundedCornerShape(24.dp)).background(Glass).border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(24.dp))
            .padding(horizontal = 48.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall, color = Silver.copy(alpha = 0.35f), fontWeight = FontWeight.Bold)
            Text(
                when {
                    state.scanning -> state.progress ?: stringResource(R.string.scanning)
                    Library.activeSources().isEmpty() -> stringResource(R.string.empty_no_sources)
                    state.error != null -> stringResource(R.string.scan_failed, state.error)
                    else -> stringResource(R.string.empty_no_videos)
                },
                Modifier.padding(top = 12.dp).width(560.dp), style = MaterialTheme.typography.titleMedium, color = Mist,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
private fun GridTab(movies: Boolean, push: (Screen) -> Unit, nav: Nav) {
    val state by Library.state.collectAsState()
    val c = LocalContext.current
    val list = remember(state.items, movies) {
        state.items.filter { if (movies) it.kind == Kind.MOVIE else it.kind != Kind.MOVIE }.sortedByDescending { it.addedAt }
    }
    if (list.isEmpty()) {
        EmptyState(state)
        return
    }
    val grid = rememberLazyGridState()
    val back = remember { FocusRequester() }
    val target = remember(list) { list.indexOfFirst { it.id == nav.lastOpened } }
    LaunchedEffect(list) {
        val restore = nav.restoreFocus
        nav.restoreFocus = false
        if (restore && target >= 0) {
            grid.scrollToItem(target)
            back.requestWhenReady()
        }
    }
    LazyVerticalGrid(columns = GridCells.Adaptive(148.dp), modifier = Modifier.fillMaxSize(), state = grid,
        contentPadding = PaddingValues(start = 56.dp, end = 56.dp, top = NavSpace + 12.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(30.dp), verticalArrangement = Arrangement.spacedBy(30.dp)) {
        items(list, key = { it.id }) { m ->
            PosterCard(m, 148, onFocus = {}, onClick = { push(Screen.Detail(m.id)) },
                badge = if (m.isSeries) c.getString(R.string.badge_episodes, m.files.size) else null,
                modifier = if (m.id == nav.lastOpened) Modifier.focusRequester(back) else Modifier)
        }
    }
}

// ------------------------------------------------------------------ detail

/** Episode in progress, else the one after the last played, else the first. */
fun nextFile(c: Context, m: MediaItem): VideoFile {
    m.files.firstOrNull { Positions.get(c, it.url) > 0 }?.let { return it }
    val last = m.files.withIndex().maxByOrNull { Positions.lastPlayed(c, it.value.url) }
    if (last != null && Positions.lastPlayed(c, last.value.url) > 0 && last.index + 1 < m.files.size) return m.files[last.index + 1]
    return m.files.first()
}

fun play(c: Context, m: MediaItem, f: VideoFile, fromStart: Boolean = false) {
    if (fromStart) Positions.clear(c, f.url)
    c.startActivity(Intent(c, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_ITEM, m.id).putExtra(PlayerActivity.EXTRA_FILE, f.url))
}

/** Season group of a file: specials last, unnumbered files together. */
private fun seasonKey(f: VideoFile): Int = if (f.special) Int.MAX_VALUE else f.season

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DetailScreen(id: String, back: () -> Unit) {
    val state by Library.state.collectAsState()
    val c = LocalContext.current
    val m = state.items.firstOrNull { it.id == id }
    if (m == null || m.files.isEmpty()) {
        LaunchedEffect(Unit) { back() }
        return
    }
    val focus = remember { FocusRequester() }
    val resume = rememberResumeTick()
    LaunchedEffect(Unit) { focus.requestWhenReady() }
    val next = remember(m, resume) { nextFile(c, m) }
    val pos = remember(next, resume) { Positions.get(c, next.url) }
    val groups = remember(m) { m.files.groupBy(::seasonKey).toSortedMap() }
    var season by remember(m) { mutableIntStateOf(seasonKey(next)) }
    val shownFiles = if (groups.size > 1) groups[season] ?: m.files else m.files

    Box(Modifier.fillMaxSize()) {
        // Widescreen fanart from the folder when there is one, else the blurred poster.
        if (m.backdropUrl != null) AsyncImage(model = m.backdropUrl, contentDescription = null, contentScale = ContentScale.Crop, alpha = 0.6f,
            modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(0.75f).fillMaxHeight().cinemaMask())
        else Backdrop(m.posterUrl, Modifier.align(Alignment.TopEnd).fillMaxWidth(0.75f).fillMaxHeight().cinemaMask(), alpha = 0.55f)
        Row(Modifier.fillMaxSize().padding(start = 56.dp, end = 48.dp, top = 48.dp, bottom = 24.dp)) {
            Box(Modifier.width(236.dp).height(354.dp).clip(RoundedCornerShape(18.dp))
                .border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(18.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF2A3552), Color(0xFF141925))))) {
                Text(m.title, Modifier.align(Alignment.Center).padding(14.dp), color = Silver, style = MaterialTheme.typography.titleMedium)
                m.posterUrl?.let { AsyncImage(model = it, contentDescription = m.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
            Column(Modifier.padding(start = 44.dp).fillMaxSize()) {
                Text(m.title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = Silver, maxLines = 2, overflow = TextOverflow.Ellipsis)
                m.originalTitle?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.titleMedium, color = Mist) }
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(metaLine(c, m), style = MaterialTheme.typography.bodyMedium, color = Mist)
                    Spacer(Modifier.width(14.dp))
                    BadgeRow(badgesOf(m))
                }
                m.plot?.let {
                    Text(it, Modifier.padding(top = 14.dp).width(640.dp), maxLines = 3, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, color = Silver.copy(alpha = 0.85f), lineHeight = 21.sp)
                }
                Row(Modifier.padding(top = 20.dp, bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val label = if (m.isSeries) " " + next.label() else ""
                    PrimaryButton(
                        if (pos > 0) stringResource(R.string.resume_at, label.trim(), Positions.format(pos)).trim().replace("  ", " ")
                        else stringResource(R.string.play) + label,
                        onClick = { play(c, m, next) }, modifier = Modifier.focusRequester(focus))
                    if (pos > 0) GlassButton(stringResource(R.string.from_start), onClick = { play(c, m, next, fromStart = true) })
                }
                // Episode selector: season pills (only when there is more than one group) over a glass list.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (m.isSeries) R.string.episodes else R.string.files), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, color = Silver)
                    if (groups.size > 1) {
                        Spacer(Modifier.width(18.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp)) {
                            items(groups.keys.toList(), key = { "s$it" }) { k ->
                                SeasonPill(
                                    when (k) {
                                        Int.MAX_VALUE -> stringResource(R.string.specials)
                                        0 -> stringResource(R.string.other_episodes)
                                        else -> stringResource(R.string.season_n, k)
                                    },
                                    selected = k == season, onFocus = { season = k })
                            }
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(end = 12.dp, bottom = 12.dp)) {
                    items(shownFiles, key = { it.url }) { f -> EpisodeRow(m, f, resume) }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SeasonPill(text: String, selected: Boolean, onFocus: () -> Unit) {
    androidx.tv.material3.Button(
        onClick = onFocus,
        modifier = Modifier.onFocusChanged { if (it.isFocused) onFocus() },
        shape = ButtonDefaults.shape(RoundedCornerShape(50)),
        colors = ButtonDefaults.colors(
            containerColor = if (selected) GlassStrong else Color.Transparent, contentColor = if (selected) Silver else Mist,
            focusedContainerColor = Silver, focusedContentColor = Ink),
        border = ButtonDefaults.border(border = Border(BorderStroke(1.dp, if (selected) Silver.copy(alpha = 0.5f) else GlassEdge), shape = RoundedCornerShape(50))),
        scale = ButtonDefaults.scale(focusedScale = 1.05f),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
    ) { Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodeRow(m: MediaItem, f: VideoFile, resume: Int) {
    val c = LocalContext.current
    val p = remember(f.url, resume) { Positions.get(c, f.url) }
    val progress = remember(f.url, resume) { Positions.progress(c, f.url) }
    ListItem(
        selected = false, onClick = { play(c, m, f) },
        leadingContent = if (f.hasEpisodeLabel()) { {
            Text(f.label(), Modifier.clip(RoundedCornerShape(8.dp)).background(Glass).padding(horizontal = 10.dp, vertical = 4.dp),
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        } } else null,
        headlineContent = { Text(f.listName(), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium) },
        supportingContent = {
            Column {
                Text(listOfNotNull(sizeText(f.size), p.takeIf { it > 0 }?.let { c.getString(R.string.watched_to, Positions.format(it)) }).joinToString("   ·   "),
                    color = Mist, fontSize = 12.sp)
                if (progress > 0f) Box(Modifier.padding(top = 6.dp).width(220.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(GlassStrong)) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(Accent))
                }
            }
        },
        colors = glassListColors(),
        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
        scale = ListItemDefaults.scale(focusedScale = 1.015f),
        modifier = Modifier.fillMaxWidth(),
    )
}

fun sizeText(bytes: Long): String? = when {
    bytes <= 0 -> null
    bytes >= 1L shl 30 -> String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1073741824.0)
    else -> String.format(java.util.Locale.ROOT, "%d MB", bytes / 1048576)
}

