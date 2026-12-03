package xyz.sam1112220.silvra.core.player

import xyz.sam1112220.silvra.core.net.CloudflareIp
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File

/**
 * Software decoding engine: prebuilt LibVLC 3.x (FFmpeg inside; no NDK build). Used for video formats the device has no
 * hardware decoder for (MPEG-2, VC-1, Hi10P…) or when software video is forced. Video decoding is software, audio is
 * decoded to PCM, downmixed with VLC's normvol leveller and a speech-band equalizer, or passed through when enabled.
 * Native libraries load on the first [create] only.
 */
class VlcEngine private constructor(private val context: Context, private val options: EngineOptions,
                                    private val listener: PlaybackEngine.Listener,
                                    private val proxy: (String, Map<String, String>) -> String) : PlaybackEngine {

    override val name = "libvlc"
    private val main = Handler(Looper.getMainLooper())
    private val mp = MediaPlayer(lib(context))
    private val layout = VLCVideoLayout(context)
    private var attached = false
    private var ready = false
    private var buffering = 100f
    private var ended = false
    private var slaveCount = 0
    override var subtitleDelayMs = 0L
        set(v) { field = v; mp.setSpuDelay(v * 1000) }

    init {
        mp.setEventListener { e -> if (Looper.myLooper() == Looper.getMainLooper()) handle(e) else main.post { handle(e) } }
    }

    private fun handle(e: MediaPlayer.Event) {
        if (mp.isReleased) return
        when (e.type) {
            MediaPlayer.Event.Playing -> {
                if (!ready) { ready = true; listener.onReady() }
                listener.onPlayingChanged(true); listener.onBuffering(false)
            }
            MediaPlayer.Event.Paused -> listener.onPlayingChanged(false)
            MediaPlayer.Event.Buffering -> { buffering = e.buffering; listener.onBuffering(buffering < 100f) }
            MediaPlayer.Event.EndReached -> if (!ended) { ended = true; listener.onEnded() }
            MediaPlayer.Event.EncounteredError -> listener.onError("The software decoder could not play this file", false)
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected -> listener.onTracksChanged()
            else -> Unit
        }
    }

    override fun attach(container: FrameLayout) {
        (layout.parent as? FrameLayout)?.removeView(layout)
        container.addView(layout, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        if (!attached) {
            mp.attachViews(layout, null, true, false)
            attached = true
        }
    }

    override fun open(url: String, headers: Map<String, String>, startMs: Long) {
        // LibVLC resolves names itself: extra headers, and hosts on the Cloudflare preferred IP, go through the local
        // proxy, which uses the app's OkHttp client (and so its DNS) with the original URL.
        val target = if (headers.isNotEmpty() || CloudflareIp.routesUrl(url)) proxy(url, headers) else url
        val media = Media(lib(context), Uri.parse(target))
        media.setHWDecoderEnabled(false, false)
        media.addOption(":network-caching=1500")
        if (startMs > 0) media.addOption(":start-time=" + startMs / 1000.0)
        mp.media = media
        media.release()
        mp.setAudioDigitalOutputEnabled(options.passthrough)
        if (options.downmix && options.dialogueBoost > 0) mp.setEqualizer(dialogueEqualizer(options.dialogueBoost))
        mp.play()
    }

    override fun play() { if (!mp.isReleased) mp.play() }
    override fun pause() { if (!mp.isReleased && mp.isPlaying) mp.pause() }
    override val isPlaying get() = !mp.isReleased && mp.isPlaying
    override val position get() = if (mp.isReleased) 0 else mp.time.coerceAtLeast(0)
    override val duration get() = if (mp.isReleased) 0 else mp.length.coerceAtLeast(0)
    override val bufferedPercent get() = buffering.toInt().coerceIn(0, 100)
    override fun seekTo(ms: Long) { if (!mp.isReleased) mp.setTime(ms.coerceAtLeast(0)) }

    override fun audioTracks(): List<Track> =
        mp.audioTracks.orEmpty().filter { it.id >= 0 }.map { Track(it.id.toString(), it.name, languageOf(it.name)) }

    override fun selectedAudio(): String? = mp.audioTrack.takeIf { it >= 0 }?.toString()
    override fun selectAudio(id: String) = id.toIntOrNull()?.let { mp.setAudioTrack(it) } ?: false

    override fun subtitleTracks(): List<Track> =
        mp.spuTracks.orEmpty().filter { it.id >= 0 }.map { Track(it.id.toString(), it.name, languageOf(it.name)) }

    override fun selectedSubtitle(): String? = mp.spuTrack.takeIf { it >= 0 }?.toString()
    override fun selectSubtitle(id: String?) = mp.setSpuTrack(id?.toIntOrNull() ?: -1)

    override fun addSubtitle(file: File, label: String, language: String?, select: Boolean): String {
        mp.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(file), select)
        slaveCount++
        return "pending:$slaveCount"
    }

    override fun videoSize(): String = mp.currentVideoTrack?.let { if (it.width > 0) "${it.width}x${it.height}" else "" } ?: ""

    override fun release() {
        main.removeCallbacksAndMessages(null)
        if (!mp.isReleased) {
            mp.setEventListener(null)
            mp.stop()
            if (attached) mp.detachViews()
            mp.release()
        }
        (layout.parent as? FrameLayout)?.removeView(layout)
    }

    companion object {
        @Volatile private var libVLC: LibVLC? = null

        @Synchronized
        private fun lib(c: Context): LibVLC = libVLC ?: LibVLC(c.applicationContext, arrayListOf(
            "--audio-time-stretch", "--audio-filter=normvol", "--norm-buff-size=20", "--norm-max-level=2.0",
            "--subsdec-encoding=GB18030", "--no-stats",
        )).also { libVLC = it }

        fun create(c: Context, options: EngineOptions, listener: PlaybackEngine.Listener, proxy: (String, Map<String, String>) -> String) =
            VlcEngine(c, options, listener, proxy)

        private fun dialogueEqualizer(boost: Int): MediaPlayer.Equalizer {
            val eq = MediaPlayer.Equalizer.create()
            val lift = if (boost >= StereoDownmixProcessor.BOOST_HIGH) 6f else 4f
            for (i in 0 until MediaPlayer.Equalizer.getBandCount()) {
                val f = MediaPlayer.Equalizer.getBandFrequency(i)
                when {
                    f in 1000f..4000f -> eq.setAmp(i, lift)
                    f >= 500f && f < 1000f -> eq.setAmp(i, lift / 2)
                    f < 100f -> eq.setAmp(i, -2f)
                }
            }
            eq.setPreAmp(-3f)
            return eq
        }

        fun languageOf(name: String?): String? {
            if (name == null) return null
            val a = name.lastIndexOf('['); val b = name.lastIndexOf(']')
            val l = (if (a >= 0 && b > a) name.substring(a + 1, b) else name).trim().lowercase()
            return when {
                l.startsWith("chinese") || l.contains("中文") || l.startsWith("mandarin") || l.startsWith("chi") || l.startsWith("zho") -> "zh"
                l.startsWith("cantonese") -> "yue"
                l.startsWith("english") || l == "eng" -> "en"
                l.startsWith("japanese") || l == "jpn" -> "ja"
                l.startsWith("korean") || l == "kor" -> "ko"
                else -> l
            }
        }
    }
}
