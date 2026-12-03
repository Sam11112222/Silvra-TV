package xyz.sam1112220.silvra.tv.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Switch
import androidx.tv.material3.SwitchDefaults
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil.compose.AsyncImage
import coil.request.ImageRequest
import xyz.sam1112220.silvra.core.model.MediaItem
import java.util.Locale

// ------------------------------------------------------------------ cinema palette

val Charcoal = Color(0xFF14161B)
val Midnight = Color(0xFF0B1426)
val Ink = Color(0xFF0A0D14)
val Silver = Color(0xFFE8ECF2)
val Mist = Color(0xFFA9B3C4)
val Accent = Color(0xFF9DBBFF)
val AccentDeep = Color(0xFF5B7FD6)
/** Frosted glass: a translucent light veil over the gradient, with a hairline edge. */
val Glass = Color(0x1AFFFFFF)
val GlassStrong = Color(0x2EFFFFFF)
val GlassEdge = Color(0x24FFFFFF)
/** Player OSD glass: darker so it stays readable over any video frame. */
val OsdGlass = Color(0x9912161F)
val Bg = Charcoal

val CinemaGradient = Brush.verticalGradient(listOf(Charcoal, Color(0xFF111827), Midnight))

@Composable
fun SilvraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, onPrimary = Ink, secondary = Silver, background = Charcoal, surface = Color(0xFF181C24),
            onSurface = Silver, onBackground = Silver, surfaceVariant = Color(0xFF232937), onSurfaceVariant = Mist, border = Accent,
        ),
        content = content,
    )
}

/** Full-screen deep charcoal → midnight blue backdrop with a soft accent bloom, behind every screen. */
@Composable
fun CinemaBackground(content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(CinemaGradient)) {
        Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(AccentDeep.copy(alpha = 0.10f), Color.Transparent), radius = 1400f)))
        content()
    }
}

/** Frosted glass panel (translucent fill, hairline edge, generous rounding). */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun GlassPanel(modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(20.dp), padding: Dp = 24.dp, content: @Composable () -> Unit) {
    Surface(modifier, shape = shape, colors = SurfaceDefaults.colors(containerColor = Glass, contentColor = Silver),
        border = Border(BorderStroke(1.dp, GlassEdge), shape = shape)) {
        Box(Modifier.padding(padding)) { content() }
    }
}

/**
 * Blurred backdrop for a poster: on Android 12+ a real blur; on Android 9–11 a tiny decode of the image scaled up,
 * which gives the same soft look at almost no memory cost. Read-only: the image is only loaded, never stored back.
 */
@Composable
fun Backdrop(url: String?, modifier: Modifier = Modifier, alpha: Float = 0.75f) {
    if (url == null) return
    val c = LocalContext.current
    val request = remember(url) { ImageRequest.Builder(c).data(url).size(if (Build.VERSION.SDK_INT >= 31) 360 else 40, if (Build.VERSION.SDK_INT >= 31) 540 else 60).crossfade(400).build() }
    AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, alpha = alpha,
        modifier = modifier.then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(28.dp) else Modifier))
}

/**
 * Image request for the full-screen artwork of [item]: the folder's widescreen fanart at screen size, else the poster
 * decoded small for a soft blurred fill. Home uses the same request to preload, so the cross-fade hits the memory cache.
 */
fun artRequest(c: android.content.Context, item: MediaItem): ImageRequest? {
    item.backdropUrl?.let { return ImageRequest.Builder(c).data(it).size(1280, 720).crossfade(false).build() }
    val poster = item.posterUrl ?: return null
    return ImageRequest.Builder(c).data(poster).size(800, 1200).crossfade(false).build()
}

/** Alpha mask for the poster-only backdrop: fades its left edge and its bottom into the scene, no hard edges. */
private fun Modifier.posterFade(): Modifier = graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
    drawContent()
    drawRect(Brush.horizontalGradient(0f to Color.Transparent, 0.38f to Color.Black.copy(alpha = 0.85f), 0.6f to Color.Black), blendMode = BlendMode.DstIn)
    drawRect(Brush.verticalGradient(0f to Color.Black, 0.7f to Color.Black.copy(alpha = 0.8f), 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}

/**
 * Crisp artwork, no blur. Widescreen fanart fills the screen edge to edge; a poster-only title shows its poster sharp
 * in the upper right (the upper part of the poster, where faces and titles usually are), fading into the scene.
 */
@Composable
fun FullBleedArt(item: MediaItem?, modifier: Modifier = Modifier) {
    if (item == null) return
    val c = LocalContext.current
    val request = remember(item.backdropUrl, item.posterUrl) { artRequest(c, item) } ?: return
    if (item.backdropUrl != null) {
        AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    } else {
        Box(modifier) {
            AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop,
                alignment = androidx.compose.ui.BiasAlignment(0f, -0.45f), alpha = 0.92f,
                modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(0.62f).fillMaxSize().posterFade())
        }
    }
}

/**
 * Requests focus once the target is attached. Lazy lists compose their items during layout, after effects start,
 * so a plain requestFocus() right away can hit an unattached node; this retries for a few frames instead.
 */
suspend fun androidx.compose.ui.focus.FocusRequester.requestWhenReady(frames: Int = 30) {
    repeat(frames) {
        try {
            requestFocus()
            return
        } catch (t: IllegalStateException) {
            androidx.compose.runtime.withFrameNanos { }
        }
    }
}

// ------------------------------------------------------------------ poster cards

/**
 * Uniform 2:3 poster with 14 dp corners. On focus it lifts (scale 1.1), gets a crisp silver edge and an accent glow;
 * the title below brightens. The title tile behind the artwork doubles as the placeholder when there is no poster.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PosterCard(item: MediaItem, width: Int, onFocus: () -> Unit, onClick: () -> Unit, badge: String? = null, progress: Float = 0f, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val titleColor by animateColorAsState(if (focused) Silver else Mist, label = "title")
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(width.dp)) {
        Card(
            onClick = onClick,
            interactionSource = interaction,
            modifier = modifier.width(width.dp).height((width * 1.5f).dp).onFocusChanged { if (it.isFocused) onFocus() },
            shape = CardDefaults.shape(shape),
            colors = CardDefaults.colors(containerColor = Color(0xFF1B2130), focusedContainerColor = Color(0xFF1B2130)),
            scale = CardDefaults.scale(focusedScale = 1.1f),
            border = CardDefaults.border(
                border = Border(BorderStroke(1.dp, GlassEdge), shape = shape),
                focusedBorder = Border(BorderStroke(2.5.dp, Silver), shape = shape),
            ),
            glow = CardDefaults.glow(focusedGlow = Glow(Accent.copy(alpha = 0.55f), 22.dp)),
        ) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A3552), Color(0xFF141925))))) {
                Text(item.title, Modifier.align(Alignment.Center).padding(12.dp), style = MaterialTheme.typography.titleSmall,
                    color = Silver, maxLines = 4, overflow = TextOverflow.Ellipsis)
                if (item.posterUrl != null) {
                    AsyncImage(model = item.posterUrl, contentDescription = item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (badge != null) {
                    Text(badge, Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(50)).background(Color(0xB30A0D14))
                        .padding(horizontal = 8.dp, vertical = 2.dp), fontSize = 11.sp, color = Silver)
                }
                if (progress > 0f) {
                    Box(Modifier.align(Alignment.BottomStart).padding(8.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x66000000))) {
                        Box(Modifier.fillMaxWidth(progress).height(4.dp).background(Accent))
                    }
                }
            }
        }
        Text(item.title, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = titleColor, fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal)
    }
}

// ------------------------------------------------------------------ badges (from the file name, no probing)

/** Resolution / HDR / audio badges read from release-style file names ("2160p", "HDR10", "TrueHD.Atmos", "DTS-HD.MA.7.1"). */
fun badgesOf(item: MediaItem): List<String> {
    val n = item.files.firstOrNull()?.name?.lowercase(Locale.ROOT) ?: return emptyList()
    fun has(r: String) = Regex("(?<![a-z0-9])($r)(?![a-z0-9])").containsMatchIn(n)
    val out = ArrayList<String>()
    when {
        has("2160p|4k|uhd") -> out += "4K"
        has("1080p|1080i") -> out += "1080p"
        has("720p") -> out += "720p"
    }
    when {
        has("dv|dovi|dolby[ ._-]?vision") -> out += "Dolby Vision"
        has("hdr10\\+|hdr10plus") -> out += "HDR10+"
        has("hdr|hdr10") -> out += "HDR"
    }
    when {
        has("atmos") -> out += "Atmos"
        has("truehd") -> out += "TrueHD"
        has("dts[ ._-]?hd[ ._-]?ma|dts[ ._-]?x") -> out += "DTS-HD MA"
        has("dts") -> out += "DTS"
        has("ddp|dd\\+|e[ ._-]?ac[ ._-]?3") -> out += "Dolby Digital+"
        has("ac3|dd") -> out += "Dolby Digital"
        has("flac") -> out += "FLAC"
    }
    Regex("(?<![0-9])([257])[ ._]([01])(?![0-9])").find(n)?.let { if (out.any { it in setOf("Atmos", "TrueHD", "DTS-HD MA", "DTS", "Dolby Digital+", "Dolby Digital", "FLAC") }) out += "${it.groupValues[1]}.${it.groupValues[2]}" }
    return out
}

/** tvOS-style badge: translucent rounded chip with a specular (top-lit) hairline; the resolution badge is solid. */
@Composable
fun Badge(text: String, strong: Boolean = false) {
    val shape = RoundedCornerShape(8.dp)
    Text(text, Modifier.clip(shape).background(if (strong) Color.White.copy(alpha = 0.90f) else Color(0x33FFFFFF))
        .border(1.dp, if (strong) Brush.verticalGradient(listOf(Color.White, Color.White.copy(alpha = 0.6f)))
            else Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.12f))), shape)
        .padding(horizontal = 9.dp, vertical = 3.dp),
        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (strong) Ink else Color.White, letterSpacing = 0.2.sp)
}

@Composable
fun BadgeRow(items: List<String>, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        items.forEachIndexed { i, b -> Badge(b, strong = i == 0 && (b == "4K" || b == "1080p" || b == "720p")) }
    }
}

// ------------------------------------------------------------------ buttons, rows, fields

/** Prominent rounded primary button (play) with a gentle focus lift. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: String? = "▶", enabled: Boolean = true) {
    Button(onClick = onClick, modifier = modifier, enabled = enabled,
        shape = ButtonDefaults.shape(RoundedCornerShape(50)),
        colors = ButtonDefaults.colors(containerColor = Silver, contentColor = Ink, focusedContainerColor = Color.White, focusedContentColor = Ink),
        scale = ButtonDefaults.scale(focusedScale = 1.06f),
        glow = ButtonDefaults.glow(focusedGlow = Glow(Accent.copy(alpha = 0.5f), 16.dp)),
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 12.dp)) {
        Text((if (icon != null) "$icon  " else "") + text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
    }
}

/** Selectable glass pill (one of several options in a row). */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ChoicePill(text: String, selected: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick,
        shape = ButtonDefaults.shape(RoundedCornerShape(50)),
        colors = ButtonDefaults.colors(containerColor = if (selected) GlassStrong else Color.Transparent, contentColor = if (selected) Silver else Mist,
            focusedContainerColor = Silver, focusedContentColor = Ink),
        border = ButtonDefaults.border(border = Border(BorderStroke(1.dp, if (selected) Silver.copy(alpha = 0.6f) else GlassEdge), shape = RoundedCornerShape(50))),
        scale = ButtonDefaults.scale(focusedScale = 1.05f),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp)) {
        Text((if (selected) "✓ " else "") + text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** Secondary glass pill button. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun GlassButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, modifier = modifier, enabled = enabled,
        shape = ButtonDefaults.shape(RoundedCornerShape(50)),
        colors = ButtonDefaults.colors(containerColor = Glass, contentColor = Silver, focusedContainerColor = Silver, focusedContentColor = Ink),
        scale = ButtonDefaults.scale(focusedScale = 1.05f),
        border = ButtonDefaults.border(border = Border(BorderStroke(1.dp, GlassEdge), shape = RoundedCornerShape(50))),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)) {
        Text(text, fontSize = 16.sp)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(Locale.getDefault()), modifier.padding(top = 28.dp, bottom = 12.dp), style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold, color = Mist, letterSpacing = 1.6.sp)
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = Mist, lineHeight = 18.sp)
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun glassListColors() = ListItemDefaults.colors(
    containerColor = Color.Transparent, contentColor = Silver,
    focusedContainerColor = GlassStrong, focusedContentColor = Color.White,
    selectedContainerColor = Glass, selectedContentColor = Silver,
)

/** A settings row with a switch; the whole row is focusable and toggles on OK. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null) {
    ListItem(
        selected = false,
        onClick = { onChange(!checked) },
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = subtitle?.let { { Text(it, color = Mist) } },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedThumbColor = Ink, checkedTrackColor = Accent, uncheckedThumbColor = Mist, uncheckedTrackColor = Glass))
        },
        colors = glassListColors(),
        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
        scale = ListItemDefaults.scale(focusedScale = 1.02f),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** A focusable row that runs an action (links in About, menu entries). */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ActionRow(title: String, subtitle: String? = null, selected: Boolean = false, onClick: () -> Unit) {
    ListItem(selected = selected, onClick = onClick, headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = subtitle?.let { { Text(it, color = Mist) } },
        colors = glassListColors(), shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
        scale = ListItemDefaults.scale(focusedScale = 1.02f), modifier = Modifier.fillMaxWidth())
}

/** Text field that works with the remote: focus shows a bright edge, OK opens the on-screen keyboard. */
@Composable
fun TvTextField(label: String, value: String, onChange: (String) -> Unit, password: Boolean = false, hint: String? = null) {
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Mist)
        Box(
            Modifier.padding(top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (focused) GlassStrong else Glass)
                .border(BorderStroke(if (focused) 2.dp else 1.dp, if (focused) Silver else GlassEdge), RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            if (value.isEmpty() && hint != null) Text(hint, color = Mist.copy(alpha = 0.6f), style = MaterialTheme.typography.bodyLarge)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(color = Silver, fontSize = 18.sp),
                cursorBrush = SolidColor(Accent),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text),
                modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            )
        }
    }
}

@Composable
fun ButtonRow(content: @Composable () -> Unit) {
    Row(Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) = GlassPanel(modifier, content = content)
