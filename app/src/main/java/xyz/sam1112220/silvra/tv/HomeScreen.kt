package xyz.sam1112220.silvra.tv

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.imageLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import xyz.sam1112220.silvra.core.Positions
import xyz.sam1112220.silvra.core.model.MediaItem
import xyz.sam1112220.silvra.tv.ui.BadgeRow
import xyz.sam1112220.silvra.tv.ui.FullBleedArt
import xyz.sam1112220.silvra.tv.ui.Ink
import xyz.sam1112220.silvra.tv.ui.Mist
import xyz.sam1112220.silvra.tv.ui.Silver
import xyz.sam1112220.silvra.tv.ui.artRequest
import xyz.sam1112220.silvra.tv.ui.badgesOf
import xyz.sam1112220.silvra.tv.ui.requestWhenReady

// ------------------------------------------------------------------ tuning (see the on-device notes in the report)

/** Focused poster: spring scale. */
private const val FOCUS_SCALE = 1.10f
private const val FOCUS_DAMPING = 0.62f
private const val FOCUS_STIFFNESS = 420f
/** Rim light, glow, shadow and the dimming of the other posters fade over this time. */
private const val LIGHT_MS = 220
private const val UNFOCUSED_DIM = 0.30f
/** Metadata and backdrop cross-fades. */
private const val INFO_FADE_MS = 350
private const val ART_FADE_MS = 380
/** Settle times while the D-pad is held: text follows almost at once, artwork only once the row rests. */
private const val INFO_SETTLE_MS = 90L
private const val ART_SETTLE_MS = 220L
private const val ART_PRELOAD_TIMEOUT_MS = 700L
private const val SHELF_SCROLL_MS = 320
private val SHELF_START = 64.dp
/** Clear air between the overview and the top of the shelf (the focused card grows ~10 dp into the shelf padding). */
private val HERO_GAP = 24.dp
/** Synopsis line height: 16 sp text at 1.5x. */
private const val SYNOPSIS_LINE = 24f

/**
 * Home: one borderless, full-screen scene. The focused title's artwork fills the screen under layered scrims, its
 * full overview sits above a single poster shelf (last watched first), OK plays at once, Menu / long-press OK opens
 * the detail page. No buttons, sections or category headers.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun HomeTab(push: (Screen) -> Unit, nav: Nav, navSpace: Dp) {
    val state by Library.state.collectAsState()
    val c = LocalContext.current
    val resume = rememberResumeTick()
    val items = state.items
    if (items.isEmpty()) {
        HomeEmpty(state, navSpace)
        return
    }
    // Watch history first (most recent at index 0), then everything never played, newest additions first.
    val shelf = remember(items, resume) { sortForShelf(c, items) }
    val lastPlayed = remember(shelf, resume) { shelf.associate { m -> m.id to (m.files.maxOfOrNull { Positions.lastPlayed(c, it.url) } ?: 0L) } }

    val focusedId = remember { mutableStateOf(nav.homeFocus?.takeIf { id -> shelf.any { it.id == id } } ?: shelf.first().id) }
    val info = remember { mutableStateOf(shelf.firstOrNull { it.id == focusedId.value }) }
    val art = remember { mutableStateOf(info.value) }
    val anchor = remember { FocusRequester() }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = shelf.indexOfFirst { it.id == focusedId.value }.coerceAtLeast(0))
    var shelfHasFocus by remember { mutableStateOf(false) }

    val anchorAttached = remember { intArrayOf(0) }
    FocusFollower(shelf, focusedId, info, art)
    // A rescan may drop the focused title: fall back to the first one.
    LaunchedEffect(shelf) { if (shelf.none { it.id == focusedId.value }) focusedId.value = shelf.first().id }
    // Launch and Back from a detail page: focus the remembered title (index 0 = last watched on a fresh start).
    LaunchedEffect(Unit) {
        if (nav.restoreFocus) {
            nav.restoreFocus = false
            nav.lastOpened?.let { id -> if (shelf.any { it.id == id }) focusedId.value = id }
            val idx = shelf.indexOfFirst { it.id == focusedId.value }.coerceAtLeast(0)
            list.scrollToItem(idx)
            anchor.requestWhenReady()
        }
    }
    // Back from the player: the title just watched moved to the front; follow it there.
    var seenResume by remember { mutableStateOf(resume) }
    LaunchedEffect(resume) {
        if (resume != seenResume) {
            seenResume = resume
            if (shelfHasFocus && shelf.isNotEmpty() && (lastPlayed[shelf[0].id] ?: 0L) > 0L) {
                focusedId.value = shelf[0].id
                list.scrollToItem(0)
                anchor.requestWhenReady()
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val posterH = (maxHeight * 0.34f).coerceIn(150.dp, 232.dp)
        val screenW = maxWidth
        val posterW = posterH / 1.5f
        val shelfPad = 20.dp
        // 1. Full-bleed artwork, cross-faded.
        Crossfade(targetState = art.value, animationSpec = tween(ART_FADE_MS), label = "art") { m ->
            FullBleedArt(m, Modifier.fillMaxSize())
        }
        // 2. Layered scrims: crisp upper right, dark and legible behind the text (left) and the shelf (bottom).
        Box(Modifier.fillMaxSize().drawWithCache {
            val top = Brush.verticalGradient(0f to Ink.copy(alpha = 0.72f), 0.24f to Color.Transparent)
            val left = Brush.horizontalGradient(0f to Ink.copy(alpha = 0.90f), 0.30f to Ink.copy(alpha = 0.66f), 0.58f to Ink.copy(alpha = 0.14f), 0.78f to Color.Transparent)
            val bottom = Brush.verticalGradient(0.34f to Color.Transparent, 0.60f to Ink.copy(alpha = 0.55f), 0.82f to Ink.copy(alpha = 0.86f), 1f to Ink.copy(alpha = 0.95f))
            onDrawBehind {
                drawRect(left)
                drawRect(bottom)
                drawRect(top)
            }
        })
        // 3. Overview above the shelf, then the shelf.
        Column(Modifier.fillMaxSize()) {
            // Zone 1: the floating navigation bar sits above this spacer.
            Spacer(Modifier.height(navSpace))
            // Zone 2: the overview, centred between the bar and the shelf (47 % bias: optically centred, a touch high).
            // HERO_GAP keeps clear air above the enlarged, glowing focused poster.
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(start = SHELF_START, end = 48.dp, bottom = HERO_GAP)) {
                // Title (~54) + gaps (12 + 14) + metadata row (~28) above a synopsis of 24 dp lines: 3 lines at 1080p, 4 on taller screens.
                val lines = (((maxHeight.value - 108f) / SYNOPSIS_LINE).toInt()).coerceIn(2, 4)
                Overview(info, lines, screenW * 0.58f, Modifier.align(BiasAlignment(-1f, -0.06f)))
            }
            // Zone 3: the single shelf.
            Box(
                Modifier.fillMaxWidth().height(posterH + shelfPad * 2)
                    .onFocusChanged { shelfHasFocus = it.hasFocus }
                    // D-pad Down from the navigation bar lands on the remembered poster, never on whatever is nearest.
                    .focusProperties { enter = { if (anchorAttached[0] > 0) anchor else FocusRequester.Default } }
                    .focusGroup(),
            ) {
                Shelf(shelf, lastPlayed, focusedId, anchor, anchorAttached, list, posterW, shelfPad,
                    onFocus = { m -> focusedId.value = m.id; nav.homeFocus = m.id },
                    play = { m -> if (m.files.isNotEmpty()) play(c, m, nextFile(c, m)) },
                    details = { m -> push(Screen.Detail(m.id)) })
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/**
 * Follows the focused poster: the overview after [INFO_SETTLE_MS], the backdrop once the row rests for
 * [ART_SETTLE_MS] and its image is decoded (so a held key never flashes through half-loaded artwork), then warms the
 * neighbours' artwork. Kept in its own scope so a D-pad step recomposes only this, not the screen.
 */
@Composable
private fun FocusFollower(shelf: List<MediaItem>, focusedId: MutableState<String>, info: MutableState<MediaItem?>, art: MutableState<MediaItem?>) {
    val c = LocalContext.current
    val focusedItem = shelf.firstOrNull { it.id == focusedId.value }
    // Keyed on the item itself: a rescan that changes its plot or artwork refreshes it too.
    LaunchedEffect(focusedItem) {
        delay(INFO_SETTLE_MS)
        info.value = focusedItem
    }
    LaunchedEffect(focusedItem) {
        delay(ART_SETTLE_MS)
        val req = focusedItem?.let { artRequest(c, it) }
        if (req != null) withTimeoutOrNull(ART_PRELOAD_TIMEOUT_MS) { c.imageLoader.execute(req) }
        art.value = focusedItem
        val i = shelf.indexOfFirst { it.id == focusedItem?.id }
        listOf(i - 1, i + 1, i + 2).mapNotNull { shelf.getOrNull(it) }.forEach { n -> artRequest(c, n)?.let { c.imageLoader.enqueue(it) } }
    }
}

/** Watch history first (most recent at index 0), then never-played titles by date added, newest first. */
internal fun sortForShelf(c: Context, items: List<MediaItem>): List<MediaItem> {
    val last = HashMap<String, Long>(items.size * 2)
    for (m in items) last[m.id] = m.files.maxOfOrNull { Positions.lastPlayed(c, it.url) } ?: 0L
    return items.sortedWith(compareByDescending<MediaItem> { last[it.id] ?: 0L }.thenByDescending { it.addedAt }.thenBy { it.title })
}

@Composable
private fun Overview(info: MutableState<MediaItem?>, lines: Int, width: Dp, modifier: Modifier) {
    val c = LocalContext.current
    AnimatedContent(targetState = info.value, modifier = modifier, contentKey = { it?.id },
        transitionSpec = { fadeIn(tween(INFO_FADE_MS)) togetherWith fadeOut(tween(INFO_FADE_MS - 100)) }, label = "overview") { m ->
        if (m == null) return@AnimatedContent
        Column(Modifier.width(width)) {
            Text(m.title, style = MaterialTheme.typography.displaySmall.copy(shadow = Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 3f), 14f)),
                fontSize = 46.sp, lineHeight = 54.sp, fontWeight = FontWeight.ExtraBold, color = Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis, letterSpacing = 0.3.sp)
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(metaLine(c, m), fontSize = 15.sp, color = Mist, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(14.dp))
                BadgeRow(badgesOf(m))
            }
            // Fixed slot for the synopsis so titles never jump while browsing.
            Text(m.plot ?: m.originalTitle ?: "", Modifier.padding(top = 14.dp).width(width).height((SYNOPSIS_LINE * lines).dp),
                fontSize = 16.sp, lineHeight = SYNOPSIS_LINE.sp, color = Silver.copy(alpha = 0.88f), maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The single shelf; the focused card stays at the left edge (tvOS-style pivot) and the last card clips at the right. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Shelf(
    shelf: List<MediaItem>, lastPlayed: Map<String, Long>, focusedId: MutableState<String>, anchor: FocusRequester,
    anchorAttached: IntArray, list: androidx.compose.foundation.lazy.LazyListState, posterW: Dp, pad: Dp,
    onFocus: (MediaItem) -> Unit, play: (MediaItem) -> Unit, details: (MediaItem) -> Unit,
) {
    val c = LocalContext.current
    val leadPx = with(LocalDensity.current) { SHELF_START.toPx() }
    val pivot = remember(leadPx) {
        object : BringIntoViewSpec {
            override val scrollAnimationSpec = tween<Float>(SHELF_SCROLL_MS, easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f))
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - leadPx
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides pivot) {
        LazyRow(
            state = list, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = SHELF_START, end = SHELF_START, top = pad, bottom = pad),
            horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(shelf, key = { _, m -> m.id }) { i, m ->
                val isAnchor by remember(m.id) { derivedStateOf { focusedId.value == m.id } }
                // Counts attached anchors, so "enter from the nav bar" never targets a poster that is not composed.
                if (isAnchor) androidx.compose.runtime.DisposableEffect(Unit) {
                    anchorAttached[0]++
                    onDispose { anchorAttached[0]-- }
                }
                val watched = (lastPlayed[m.id] ?: 0L) > 0L
                val progress = remember(m, lastPlayed) { m.files.maxOfOrNull { Positions.progress(c, it.url) } ?: 0f }
                ShelfCard(
                    m, posterW,
                    lastWatched = i == 0 && watched,
                    progress = progress,
                    modifier = if (isAnchor) Modifier.focusRequester(anchor) else Modifier,
                    onFocus = { onFocus(m) }, onClick = { play(m) }, onDetails = { details(m) },
                )
            }
        }
    }
}

/**
 * Poster with tvOS-like light: spring scale-up, raised above its neighbours, specular rim, soft white ambient glow,
 * deep drop shadow and a faint sheen; unfocused posters are slightly dimmed.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ShelfCard(
    m: MediaItem, width: Dp, lastWatched: Boolean, progress: Float, modifier: Modifier,
    onFocus: () -> Unit, onClick: () -> Unit, onDetails: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (focused) FOCUS_SCALE else 1f, spring(dampingRatio = FOCUS_DAMPING, stiffness = FOCUS_STIFFNESS), label = "scale")
    val light by animateFloatAsState(if (focused) 1f else 0f, tween(LIGHT_MS), label = "light")
    val shape = RoundedCornerShape(16.dp)
    val radius = with(LocalDensity.current) { 16.dp.toPx() }
    Card(
        onClick = onClick,
        onLongClick = onDetails,
        interactionSource = interaction,
        modifier = modifier
            .zIndex(if (focused) 1f else 0f)
            .width(width).height(width * 1.5f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            // Ambient glow: soft white rings behind the card, fading out (cheap, no blur needed on any Android).
            .drawBehind {
                if (light > 0.01f) {
                    val step = 3.dp.toPx()
                    for (k in 1..7) {
                        val g = step * k
                        drawRoundRect(Color.White.copy(alpha = 0.055f * light * (1f - k / 8f)), topLeft = Offset(-g, -g),
                            size = Size(size.width + 2 * g, size.height + 2 * g), cornerRadius = CornerRadius(radius + g))
                    }
                }
            }
            .shadow(elevation = 26.dp * light, shape = shape, clip = false, ambientColor = Color.Black, spotColor = Color.Black)
            .onFocusChanged { if (it.isFocused) onFocus() }
            // Hidden shortcut: Menu (or Info) opens the detail / episode page.
            .onPreviewKeyEvent { e ->
                if (e.key == Key.Menu || e.key == Key.Info) {
                    if (e.type == KeyEventType.KeyUp) onDetails()
                    true
                } else false
            },
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = Color(0xFF1B2130), focusedContainerColor = Color(0xFF1B2130)),
        scale = CardDefaults.scale(scale = 1f, focusedScale = 1f, pressedScale = 0.98f),
        border = CardDefaults.border(border = Border.None, focusedBorder = Border.None, pressedBorder = Border.None),
        glow = CardDefaults.glow(glow = Glow.None, focusedGlow = Glow.None, pressedGlow = Glow.None),
    ) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A3552), Color(0xFF141925))))) {
            Text(m.title, Modifier.align(Alignment.Center).padding(12.dp), style = MaterialTheme.typography.titleSmall, color = Silver,
                maxLines = 4, overflow = TextOverflow.Ellipsis)
            m.posterUrl?.let { AsyncImage(model = it, contentDescription = m.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            // Dim the unfocused, add a faint diagonal sheen to the focused.
            Box(Modifier.fillMaxSize().drawWithCache {
                val sheen = Brush.linearGradient(0f to Color.White.copy(alpha = 0.16f), 0.42f to Color.Transparent, start = Offset.Zero, end = Offset(size.width, size.height))
                onDrawBehind {
                    if (light < 0.99f) drawRect(Color.Black.copy(alpha = UNFOCUSED_DIM * (1f - light)))
                    if (light > 0.01f) drawRect(sheen, alpha = light)
                }
            })
            if (lastWatched) {
                Text(stringResource(R.string.last_watched),
                    Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(50)).background(Color(0x99262C3A))
                        .drawBehind { drawRoundRect(Color.White.copy(alpha = 0.22f), cornerRadius = CornerRadius(size.height / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx())) }
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color.White)
            }
            if (progress > 0f) {
                Box(Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 12.dp).fillMaxWidth().height(4.dp)
                    .clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.28f))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0.03f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.95f)))
                }
            }
            // Specular rim: bright top-left edge falling off along the sides; a hairline when unfocused.
            Box(Modifier.fillMaxSize().drawWithCache {
                val rim = Brush.linearGradient(
                    0f to Color.White.copy(alpha = 0.95f), 0.35f to Color.White.copy(alpha = 0.40f),
                    0.70f to Color.White.copy(alpha = 0.16f), 1f to Color.White.copy(alpha = 0.60f),
                    start = Offset.Zero, end = Offset(size.width, size.height))
                val w = 2.dp.toPx()
                val hair = 1.dp.toPx()
                onDrawBehind {
                    if (light > 0.01f) drawRoundRect(rim, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w),
                        cornerRadius = CornerRadius(radius - w / 2), alpha = light, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
                    if (light < 0.99f) drawRoundRect(Color.White.copy(alpha = 0.10f * (1f - light)), topLeft = Offset(hair / 2, hair / 2),
                        size = Size(size.width - hair, size.height - hair), cornerRadius = CornerRadius(radius - hair / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(hair))
                }
            })
        }
    }
}

@Composable
private fun HomeEmpty(state: Library.State, navSpace: Dp) {
    Box(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, top = navSpace, bottom = 48.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
