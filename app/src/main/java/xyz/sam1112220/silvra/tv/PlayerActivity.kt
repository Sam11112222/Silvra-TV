package xyz.sam1112220.silvra.tv

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.tv.material3.ListItemDefaults
import xyz.sam1112220.silvra.tv.ui.AccentDeep
import xyz.sam1112220.silvra.tv.ui.Glass
import xyz.sam1112220.silvra.tv.ui.GlassEdge
import xyz.sam1112220.silvra.tv.ui.Mist
import xyz.sam1112220.silvra.tv.ui.OsdGlass
import xyz.sam1112220.silvra.tv.ui.PrimaryButton
import xyz.sam1112220.silvra.tv.ui.glassListColors
import xyz.sam1112220.silvra.tv.ui.requestWhenReady
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import xyz.sam1112220.silvra.core.Positions
import xyz.sam1112220.silvra.core.model.MediaItem
import xyz.sam1112220.silvra.core.player.EngineOptions
import xyz.sam1112220.silvra.core.player.PlayEntry
import xyz.sam1112220.silvra.core.player.PlayerController
import xyz.sam1112220.silvra.core.player.Track
import xyz.sam1112220.silvra.core.remote.RemoteSession
import xyz.sam1112220.silvra.core.remote.RemoteSubtitle
import xyz.sam1112220.silvra.tv.remote.RemoteBridge
import xyz.sam1112220.silvra.tv.remote.RemotePlayer
import xyz.sam1112220.silvra.tv.ui.Accent
import xyz.sam1112220.silvra.tv.ui.Silver
import xyz.sam1112220.silvra.tv.ui.SilvraTheme
import org.json.JSONObject

/**
 * Full-screen player for the remote: OK pause, ◀ ▶ seek (hold to go faster), ▲ info, ▼ / MENU audio and subtitles.
 * Plays library files and queues pushed from the phone, saves resume positions, continues with the next episode.
 */
class PlayerActivity : ComponentActivity(), PlayerController.Host, RemotePlayer {

    companion object {
        const val EXTRA_ITEM = "item"
        const val EXTRA_FILE = "file"
        const val EXTRA_REMOTE = "remote"
        /** Queue pushed with Player.Open (memory only). */
        @Volatile var remoteSession: RemoteSession? = null
    }

    override lateinit var container: FrameLayout
    private lateinit var controller: PlayerController
    private val h = Handler(Looper.getMainLooper())
    private var item: MediaItem? = null
    private var session: RemoteSession? = null
    private var index = 0
    private var tick by mutableIntStateOf(0)
    private var overlay by mutableStateOf(true)
    private var panel by mutableStateOf(false)
    private var subtitle by mutableStateOf<String?>(null)
    private var message by mutableStateOf<String?>(null)
    private var failure by mutableStateOf<String?>(null)
    private var pendingSeek = -1L
    private var seekRepeat = 0

    private val hideOverlay = Runnable { overlay = false }
    private val ticker = object : Runnable {
        override fun run() { tick++; h.postDelayed(this, 500) }
    }
    private val applySeek = Runnable {
        if (pendingSeek >= 0) controller.engine?.seekTo(pendingSeek)
        RemoteBridge.emit("Player.OnSeek", JSONObject().put("player", JSONObject().put("playerid", 1)
            .put("time", xyz.sam1112220.silvra.core.remote.Rpc.time(pendingSeek)).put("seekoffset", xyz.sam1112220.silvra.core.remote.Rpc.time(0))))
        pendingSeek = -1
        seekRepeat = 0
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = FrameLayout(this)
        controller = PlayerController(this,
            EngineOptions(ffmpegAudio = Features.isOn(this, Features.FFMPEG_AUDIO), passthrough = Features.isOn(this, Features.PASSTHROUGH)),
            softwareAllowed = Features.softwareAllowed(this), forceSoftware = Features.isOn(this, Features.SOFTWARE_VIDEO),
            userAgent = Library.userAgent, host = this, accelThreads = Features.accelThreadCount(this))
        setContent { SilvraTheme { PlayerUi() } }
        RemoteBridge.attach(this)
        if (!load(intent.getBooleanExtra(EXTRA_REMOTE, false))) { finish(); return }
        h.post(ticker)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        savePosition()
        load(intent.getBooleanExtra(EXTRA_REMOTE, false))
    }

    /** Starts the library file or the phone queue named by the intent. */
    private fun load(remote: Boolean): Boolean {
        failure = null
        if (remote) {
            val s = remoteSession ?: return false
            session = s
            item = null
            index = s.position
        } else {
            session = null
            val m = Library.find(intent.getStringExtra(EXTRA_ITEM) ?: return false) ?: return false
            item = m
            index = m.files.indexOfFirst { it.url == intent.getStringExtra(EXTRA_FILE) }.coerceAtLeast(0)
        }
        openIndex(index, first = true)
        return true
    }

    private fun openIndex(i: Int, first: Boolean) {
        index = i
        val s = session
        val entry = if (s != null) {
            s.position = i
            val it = s.item() ?: return
            PlayEntry(it.url, it.positionKey(), it.title ?: it.fileName(), it.episodeLabel, it.headers,
                it.smbUser?.let { u -> Triple(it.smbDomain ?: "", u, it.smbPassword ?: "") }, it.subtitles,
                s.requestedSubtitle(it.subtitles), s.preferredAudioLanguage)
        } else {
            val m = item ?: return
            val f = m.files[i]
            PlayEntry(f.url, f.url, m.title, if (m.isSeries) f.label() else null)
        }
        val start = when {
            s != null && first && s.firstResume == RemoteSession.RESUME_START -> 0L
            s != null && first && s.firstResume >= 0 -> s.firstResume
            else -> Positions.get(this, entry.positionKey)
        }
        s?.firstResume = RemoteSession.RESUME_SAVED
        lastPlaying = null
        if (start > 0) flash(getString(R.string.player_resumed, Positions.format(start)))
        controller.open(entry, start)
        showOverlay()
    }

    // ------------------------------------------------------------------ PlayerController.Host

    private var lastPlaying: Boolean? = null

    override fun onChanged() {
        tick++
        if (!controller.ready) return
        val playing = controller.engine?.isPlaying == true
        when {
            lastPlaying == null -> RemoteBridge.emit("Player.OnPlay")
            lastPlaying != playing -> RemoteBridge.emit(if (playing) "Player.OnResume" else "Player.OnPause")
            else -> return
        }
        lastPlaying = playing
    }

    override fun onSubtitle(text: String?) { subtitle = text }

    override fun onFailed(message: String, needSoftware: Boolean) {
        failure = if (needSoftware) getString(R.string.err_need_software) else getString(R.string.err_play, message)
        RemoteBridge.emit("Player.OnStop", JSONObject().put("end", false))
    }

    override fun onEnded() {
        Positions.clear(this, controller.entry?.positionKey ?: return)
        if (index + 1 < queueLength) openIndex(index + 1, first = false)
        else {
            RemoteBridge.emit("Player.OnStop", JSONObject().put("end", true))
            finish()
        }
    }

    // ------------------------------------------------------------------ keys

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (panel || failure != null) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && panel) { panel = false; return true }
            return super.dispatchKeyEvent(e)
        }
        if (e.action != KeyEvent.ACTION_DOWN) return when (e.keyCode) {
            KeyEvent.KEYCODE_BACK -> super.dispatchKeyEvent(e)
            else -> true
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                if (e.repeatCount == 0) setPlaying(!isPlaying)
            KeyEvent.KEYCODE_MEDIA_PLAY -> setPlaying(true)
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> setPlaying(false)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> stepSeek(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> stepSeek(1)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_INFO -> showOverlay()
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> if (e.repeatCount == 0) { panel = true; overlay = false }
            KeyEvent.KEYCODE_MEDIA_NEXT -> goTo(index + 1)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> goTo(index - 1)
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    private fun stepSeek(dir: Int) {
        val eng = controller.engine ?: return
        if (!controller.ready) return
        val base = if (pendingSeek >= 0) pendingSeek else eng.position
        seekRepeat++
        val step = if (seekRepeat > 12) 60_000 else if (seekRepeat > 4) 30_000 else 10_000
        var t = (base + dir * step).coerceAtLeast(0)
        if (eng.duration > 0) t = minOf(t, eng.duration - 1000)
        pendingSeek = t
        h.removeCallbacks(applySeek)
        h.postDelayed(applySeek, 700)
        showOverlay()
    }

    private fun showOverlay() {
        overlay = true
        h.removeCallbacks(hideOverlay)
        if (controller.engine?.isPlaying != false) h.postDelayed(hideOverlay, 4000)
    }

    private fun flash(text: String) {
        message = text
        h.postDelayed({ if (message == text) message = null }, 2500)
    }

    private fun savePosition() {
        val eng = controller.engine ?: return
        val key = controller.entry?.positionKey ?: return
        if (controller.ready && eng.position > 0) Positions.save(this, key, eng.position, eng.duration)
    }

    override fun onPause() {
        super.onPause()
        savePosition()
        controller.engine?.pause()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        RemoteBridge.detach(this)
        controller.release()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ RemotePlayer

    override val isPrepared get() = controller.ready
    override val isPlaying get() = controller.engine?.isPlaying == true
    override val position get() = controller.engine?.position ?: 0
    override val duration get() = controller.engine?.duration ?: 0
    override fun setPlaying(play: Boolean) {
        val eng = controller.engine ?: return
        if (play) eng.play() else eng.pause()
        if (!play) { overlay = true; h.removeCallbacks(hideOverlay); flash(getString(R.string.player_paused)) } else showOverlay()
    }
    override fun seekTo(ms: Long) {
        controller.engine?.seekTo(ms)
        showOverlay()
        RemoteBridge.emit("Player.OnSeek", JSONObject().put("player", JSONObject().put("playerid", 1)
            .put("time", xyz.sam1112220.silvra.core.remote.Rpc.time(ms)).put("seekoffset", xyz.sam1112220.silvra.core.remote.Rpc.time(0))))
    }
    override fun stopPlayback() {
        savePosition()
        RemoteBridge.emit("Player.OnStop", JSONObject().put("end", false))
        finish()
    }
    override val queuePosition get() = index
    override val queueLength get() = session?.queue?.size ?: item?.files?.size ?: 1
    override fun goTo(index: Int): Boolean {
        if (index !in 0 until queueLength) return false
        savePosition()
        openIndex(index, first = false)
        return true
    }
    override val title get() = controller.entry?.title ?: ""
    override val episodeLabel get() = controller.entry?.label
    override val posterUrl: String? get() = session?.item()?.posterUrl
    override val isEpisode get() = controller.entry?.label != null || queueLength > 1
    override fun audioTracks(): List<Track> = controller.engine?.audioTracks().orEmpty()
    override fun currentAudio() = controller.engine?.selectedAudio()
    override fun selectAudio(id: String) = (controller.engine?.selectAudio(id) == true).also { RemoteBridge.emit("Player.OnAVChange") }
    override fun subtitleTracks(): List<Track> = controller.engine?.subtitleTracks().orEmpty()
    override fun currentSubtitle() = controller.engine?.selectedSubtitle()
    override fun selectSubtitle(id: String?) = (controller.engine?.selectSubtitle(id) == true).also {
        if (id == null) subtitle = null
        RemoteBridge.emit("Player.OnAVChange")
    }
    override fun addSubtitle(sub: RemoteSubtitle, select: Boolean) = controller.addSubtitle(sub, select)
    override var subtitleDelay: Long
        get() = controller.engine?.subtitleDelayMs ?: 0
        set(v) { controller.engine?.subtitleDelayMs = v.coerceIn(-600_000, 600_000) }

    // ------------------------------------------------------------------ UI (glass OSD over the video)

    @OptIn(ExperimentalTvMaterial3Api::class)
    @Composable
    private fun PlayerUi() {
        @Suppress("UNUSED_VARIABLE") val t = tick
        val eng = controller.engine
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView({ container }, Modifier.fillMaxSize())
            if (!controller.ready || controller.buffering) {
                Text(stringResource(R.string.loading), Modifier.align(Alignment.Center).clip(RoundedCornerShape(50)).background(OsdGlass)
                    .border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(50)).padding(horizontal = 24.dp, vertical = 10.dp), color = Silver, fontSize = 18.sp)
            }
            subtitle?.let {
                Text(it, Modifier.align(Alignment.BottomCenter).padding(start = 120.dp, end = 120.dp, bottom = if (overlay) 196.dp else 48.dp)
                    .clip(RoundedCornerShape(8.dp)).background(Color(0x66000000)).padding(horizontal = 14.dp, vertical = 4.dp),
                    color = Color.White, fontSize = 28.sp, textAlign = TextAlign.Center, lineHeight = 36.sp)
            }
            message?.let {
                Text(it, Modifier.align(Alignment.Center).clip(RoundedCornerShape(18.dp)).background(OsdGlass)
                    .border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(18.dp)).padding(horizontal = 28.dp, vertical = 16.dp),
                    color = Silver, fontSize = 22.sp, fontWeight = FontWeight.Medium)
            }
            AnimatedVisibility(overlay && eng != null, Modifier.fillMaxSize(), enter = fadeIn(tween(200)), exit = fadeOut(tween(300))) {
                if (eng != null) Box(Modifier.fillMaxSize()) {
                    // Soft scrims top and bottom keep the glass readable over bright scenes.
                    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(140.dp).background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent))))
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(260.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000)))))
                    Row(Modifier.padding(start = 56.dp, top = 36.dp, end = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(controller.entry?.title ?: "", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                        controller.entry?.label?.let {
                            Spacer(Modifier.width(14.dp))
                            Text(it, Modifier.clip(RoundedCornerShape(8.dp)).background(OsdGlass).border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 3.dp), color = Silver, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    val dur = eng.duration
                    val pos = if (pendingSeek >= 0) pendingSeek else eng.position
                    Column(Modifier.align(Alignment.BottomCenter).padding(start = 48.dp, end = 48.dp, bottom = 32.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp)).background(OsdGlass).border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(24.dp))
                        .padding(horizontal = 28.dp, vertical = 20.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (eng.isPlaying) "❚❚" else "▶", color = Silver, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(16.dp))
                            Text(Positions.format(pos), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.weight(1f))
                            Text(if (dur > 0) "−" + Positions.format((dur - pos).coerceAtLeast(0)) else "--:--", color = Mist, fontSize = 16.sp)
                        }
                        GlassProgress(pos, dur, eng.bufferedPercent, seeking = pendingSeek >= 0)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            eng.videoSize().takeIf { it.isNotEmpty() }?.let { OsdChip(it) }
                            eng.audioTracks().firstOrNull { it.id == eng.selectedAudio() }?.name?.takeIf { it.isNotEmpty() }?.let { OsdChip(it) }
                            if (queueLength > 1) OsdChip("${index + 1} / $queueLength")
                            Spacer(Modifier.weight(1f))
                            Text(stringResource(R.string.player_hint), color = Mist, fontSize = 13.sp, maxLines = 1)
                        }
                    }
                }
            }
            AnimatedVisibility(panel && eng != null, Modifier.align(Alignment.CenterEnd),
                enter = fadeIn(tween(180)) + slideInHorizontally(tween(260)) { it / 3 }, exit = fadeOut(tween(160)) + slideOutHorizontally(tween(200)) { it / 3 }) {
                if (eng != null) TracksPanel(eng.audioTracks(), eng.selectedAudio(), eng.subtitleTracks(), eng.selectedSubtitle())
            }
            failure?.let { FailureDialog(it) }
        }
    }

    /** Translucent progress rail: buffered range, played range in an accent gradient and a glowing thumb. */
    @Composable
    private fun GlassProgress(pos: Long, dur: Long, buffered: Int, seeking: Boolean) {
        val played = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
        val height = if (seeking) 8.dp else 6.dp
        BoxWithConstraints(Modifier.padding(vertical = 14.dp).fillMaxWidth().height(16.dp), contentAlignment = Alignment.CenterStart) {
            val w = maxWidth
            Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(Color(0x33FFFFFF))) {
                Box(Modifier.fillMaxWidth(if (dur > 0) (buffered / 100f).coerceIn(0f, 1f) else 0f).fillMaxHeight().background(Color(0x33FFFFFF)))
                Box(Modifier.fillMaxWidth(played).fillMaxHeight().clip(RoundedCornerShape(50)).background(Brush.horizontalGradient(listOf(AccentDeep, Accent))))
            }
            if (dur > 0) Box(Modifier.offset(x = (w - 16.dp) * played).size(16.dp).clip(CircleShape).background(Accent.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                Box(Modifier.size(if (seeking) 12.dp else 10.dp).clip(CircleShape).background(Color.White))
            }
        }
    }

    @Composable
    private fun OsdChip(text: String) {
        Text(text, Modifier.clip(RoundedCornerShape(8.dp)).background(Glass).border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp), color = Silver, fontSize = 13.sp, maxLines = 1)
    }

    @OptIn(ExperimentalTvMaterial3Api::class)
    @Composable
    private fun TracksPanel(audio: List<Track>, curA: String?, subs: List<Track>, curS: String?) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestWhenReady() }
        val shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)
        Row(Modifier.fillMaxHeight().width(700.dp).clip(shape).background(Color(0xD912161F)).border(BorderStroke(1.dp, GlassEdge), shape)
            .padding(horizontal = 28.dp, vertical = 36.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item { TrackHeading(stringResource(R.string.audio)) }
                if (audio.isEmpty()) item { Text(stringResource(R.string.no_tracks), Modifier.padding(horizontal = 12.dp), color = Mist) }
                items(audio, key = { "a" + it.id }) { t ->
                    TrackRow(t.name, t.id == curA, if (t == audio.first()) Modifier.focusRequester(focus) else Modifier) { selectAudio(t.id); panel = false }
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item { TrackHeading(stringResource(R.string.subtitles)) }
                item {
                    TrackRow(stringResource(R.string.off), curS == null, if (audio.isEmpty()) Modifier.focusRequester(focus) else Modifier) { selectSubtitle(null); panel = false }
                }
                items(subs, key = { "s" + it.id }) { t ->
                    TrackRow(t.name, t.id == curS) { selectSubtitle(t.id); panel = false }
                }
            }
        }
    }

    @Composable
    private fun TrackHeading(text: String) {
        Text(text.uppercase(java.util.Locale.getDefault()), Modifier.padding(start = 12.dp, bottom = 10.dp), style = MaterialTheme.typography.labelLarge,
            color = Mist, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp)
    }

    @OptIn(ExperimentalTvMaterial3Api::class)
    @Composable
    private fun TrackRow(name: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
        ListItem(selected = selected, onClick = onClick, modifier = modifier,
            leadingContent = { Text(if (selected) "✓" else " ", Modifier.width(18.dp), color = Accent, fontWeight = FontWeight.Bold) },
            headlineContent = { Text(name, maxLines = 2, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
            colors = glassListColors(), shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)), scale = ListItemDefaults.scale(focusedScale = 1.02f))
    }

    @OptIn(ExperimentalTvMaterial3Api::class)
    @Composable
    private fun FailureDialog(text: String) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(text) { focus.requestWhenReady() }
        Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
            Column(Modifier.width(640.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xE6161B26)).border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(24.dp))
                .padding(32.dp)) {
                Text(stringResource(R.string.error_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Silver)
                Text(text, Modifier.padding(top = 14.dp, bottom = 22.dp), color = Silver.copy(alpha = 0.85f), lineHeight = 22.sp)
                PrimaryButton(stringResource(R.string.ok), onClick = { finish() }, modifier = Modifier.focusRequester(focus), icon = null)
            }
        }
    }
}
