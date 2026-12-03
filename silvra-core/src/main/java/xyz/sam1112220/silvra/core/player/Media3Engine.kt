package xyz.sam1112220.silvra.core.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale

/**
 * Media3 ExoPlayer with hardware video decoding and, when [EngineOptions.ffmpegAudio] is on, the prebuilt FFmpeg audio
 * decoders after the platform ones (EXTENSION_RENDERER_MODE_ON): DTS, DTS-HD MA, TrueHD, AC3, E-AC3, MLP, FLAC, Opus.
 * PCM output goes through [StereoDownmixProcessor]; passthrough sends bitstreams to HDMI when the receiver supports them.
 * With the option off no extension class is loaded (EXTENSION_RENDERER_MODE_OFF).
 */
class Media3Engine(private val context: Context, private val http: OkHttpClient, private val userAgent: String,
                   private val options: EngineOptions, private val listener: PlaybackEngine.Listener) : PlaybackEngine {

    override val name = "media3"
    private val downmix = StereoDownmixProcessor(options.dialogueBoost, loudness = true, enabled = options.downmix)
    private val player: ExoPlayer
    private val frame = AspectRatioFrameLayout(context)
    private val surface = SurfaceView(context)
    private val main = Handler(Looper.getMainLooper())
    private var readyOnce = false
    private var checkedVideo = false
    private val external = LinkedHashMap<String, Pair<Track, List<Cue>>>()
    private var selectedExternal: String? = null
    private var embeddedText: String? = null
    override var subtitleDelayMs = 0L

    private val subtitleTick = object : Runnable {
        override fun run() {
            val id = selectedExternal ?: return
            val cues = external[id]?.second ?: return
            listener.onSubtitle(SubtitleParser.find(cues, player.currentPosition - subtitleDelayMs)?.text)
            main.postDelayed(this, 120)
        }
    }

    init {
        val factory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
                val caps = if (options.passthrough) AudioCapabilities.getCapabilities(context) else AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES
                return DefaultAudioSink.Builder()
                    .setAudioCapabilities(caps)
                    .setAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain(downmix))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }.setExtensionRendererMode(if (options.ffmpegAudio) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(context, factory).build()
        player.setVideoSurfaceView(surface)
        frame.addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                listener.onBuffering(state == Player.STATE_BUFFERING)
                if (state == Player.STATE_READY && !readyOnce) { readyOnce = true; listener.onReady() }
                if (state == Player.STATE_ENDED) listener.onEnded()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) = listener.onPlayingChanged(isPlaying)
            override fun onPlayerError(error: PlaybackException) {
                val decoder = error.errorCode in setOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_DECODING_FAILED)
                listener.onError(error.errorCodeName + ": " + (error.cause?.message ?: error.message ?: ""), decoder)
            }
            override fun onTracksChanged(tracks: Tracks) {
                if (!checkedVideo && tracks.groups.isNotEmpty()) {
                    val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                    if (video.isNotEmpty()) {
                        checkedVideo = true
                        if (video.none { it.isSupported }) {
                            listener.onError("No hardware decoder for this video format", true)
                            return
                        }
                    }
                }
                listener.onTracksChanged()
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    frame.setAspectRatio(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
                }
            }
            override fun onCues(cueGroup: CueGroup) {
                embeddedText = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n").ifEmpty { null }
                if (selectedExternal == null) listener.onSubtitle(embeddedText)
            }
        })
    }

    override fun attach(container: FrameLayout) {
        (frame.parent as? FrameLayout)?.removeView(frame)
        container.addView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
    }

    override fun open(url: String, headers: Map<String, String>, startMs: Long) {
        val httpFactory = OkHttpDataSource.Factory(http).setUserAgent(userAgent).setDefaultRequestProperties(headers)
        val source = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, httpFactory)).createMediaSource(MediaItem.fromUri(url))
        player.setMediaSource(source, startMs.coerceAtLeast(0))
        player.prepare()
        player.playWhenReady = true
    }

    override fun play() { player.play() }
    override fun pause() { player.pause() }
    override val isPlaying get() = player.isPlaying
    override val position get() = player.currentPosition.coerceAtLeast(0)
    override val duration get() = player.duration.let { if (it == C.TIME_UNSET) 0 else it }
    override val bufferedPercent get() = player.bufferedPercentage
    override fun seekTo(ms: Long) = player.seekTo(ms.coerceAtLeast(0))

    private fun groups(type: Int) = player.currentTracks.groups.withIndex().filter { it.value.type == type }

    override fun audioTracks(): List<Track> = groups(C.TRACK_TYPE_AUDIO).flatMap { (gi, g) ->
        (0 until g.length).filter { g.isTrackSupported(it) }.map { ti -> Track("a:$gi:$ti", describe(g.getTrackFormat(ti)), g.getTrackFormat(ti).language) }
    }

    override fun selectedAudio(): String? = groups(C.TRACK_TYPE_AUDIO).firstNotNullOfOrNull { (gi, g) ->
        (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { "a:$gi:$it" }
    }

    override fun selectAudio(id: String): Boolean = select(id, C.TRACK_TYPE_AUDIO)

    private fun select(id: String, type: Int): Boolean {
        val p = id.split(':')
        if (p.size != 3) return false
        val g = player.currentTracks.groups.getOrNull(p[1].toIntOrNull() ?: return false) ?: return false
        val ti = p[2].toIntOrNull() ?: return false
        if (g.type != type || ti !in 0 until g.length) return false
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, ti)).build()
        return true
    }

    override fun subtitleTracks(): List<Track> {
        val embedded = groups(C.TRACK_TYPE_TEXT).flatMap { (gi, g) ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { ti -> Track("t:$gi:$ti", describe(g.getTrackFormat(ti)), g.getTrackFormat(ti).language) }
        }
        return embedded + external.values.map { it.first }
    }

    override fun selectedSubtitle(): String? {
        selectedExternal?.let { return it }
        if (player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return null
        return groups(C.TRACK_TYPE_TEXT).firstNotNullOfOrNull { (gi, g) -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { "t:$gi:$it" } }
    }

    override fun selectSubtitle(id: String?): Boolean {
        main.removeCallbacks(subtitleTick)
        if (id == null) {
            selectedExternal = null
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            listener.onSubtitle(null)
            return true
        }
        if (external.containsKey(id)) {
            selectedExternal = id
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            main.post(subtitleTick)
            return true
        }
        selectedExternal = null
        return select(id, C.TRACK_TYPE_TEXT)
    }

    override fun addSubtitle(file: File, label: String, language: String?, select: Boolean): String {
        val cues = SubtitleParser.parse(SubtitleParser.decode(file.readBytes()), file.extension)
        val id = "x:${external.size}"
        external[id] = Track(id, label, language, external = true) to cues
        if (select) selectSubtitle(id)
        listener.onTracksChanged()
        return id
    }

    override fun videoSize(): String = player.videoSize.let { if (it.width > 0) "${it.width}x${it.height}" else "" }

    override fun release() {
        main.removeCallbacksAndMessages(null)
        player.release()
        (frame.parent as? FrameLayout)?.removeView(frame)
    }

    companion object {
        fun describe(f: Format): String {
            val lang = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage.ifEmpty { it } }
            val codec = when (f.sampleMimeType) {
                MimeTypes.AUDIO_TRUEHD -> "TrueHD"; MimeTypes.AUDIO_DTS -> "DTS"; MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
                MimeTypes.AUDIO_DTS_EXPRESS -> "DTS Express"; MimeTypes.AUDIO_AC3 -> "AC3"; MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC3"
                MimeTypes.AUDIO_AC4 -> "AC4"; MimeTypes.AUDIO_FLAC -> "FLAC"; MimeTypes.AUDIO_OPUS -> "Opus"; MimeTypes.AUDIO_AAC -> "AAC"
                MimeTypes.AUDIO_MPEG -> "MP3"; MimeTypes.AUDIO_VORBIS -> "Vorbis"; MimeTypes.AUDIO_RAW -> "PCM"
                MimeTypes.TEXT_SSA -> "ASS"; MimeTypes.APPLICATION_SUBRIP -> "SRT"; MimeTypes.TEXT_VTT -> "VTT"; MimeTypes.APPLICATION_PGS -> "PGS"
                else -> f.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT)
            }
            val ch = when (f.channelCount) { Format.NO_VALUE, 0 -> null; 1 -> "1.0"; 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"; else -> "${f.channelCount}ch" }
            return listOfNotNull(f.label, lang, codec, ch).distinct().joinToString(" · ").ifEmpty { "#${f.id ?: "?"}" }
        }
    }
}
