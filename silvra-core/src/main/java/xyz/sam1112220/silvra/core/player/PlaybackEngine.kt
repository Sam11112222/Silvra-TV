package xyz.sam1112220.silvra.core.player

import android.widget.FrameLayout
import java.io.File

/** Options for building a player (TV toggles or the phone's always-on defaults). */
data class EngineOptions(
    /** FFmpeg software audio decoding (Media3 extension renderers ON). */
    val ffmpegAudio: Boolean,
    /** Send AC3/E-AC3/DTS/TrueHD bitstreams to HDMI when the receiver supports them. */
    val passthrough: Boolean = false,
    /** Downmix 5.1/7.1 to stereo with loudness levelling and dialogue boost. */
    val downmix: Boolean = true,
    val dialogueBoost: Int = StereoDownmixProcessor.BOOST_LOW,
)

/** A track the user can pick. {@code id} is engine specific. */
data class Track(val id: String, val name: String, val language: String?, val external: Boolean = false)

/** Common surface of the two engines (Media3 + FFmpeg audio, LibVLC software decoding). Main thread only. */
interface PlaybackEngine {
    interface Listener {
        fun onReady()
        fun onEnded()
        /** {@code canFallback}: the software engine may be able to play this file (unsupported video decoder). */
        fun onError(message: String, canFallback: Boolean)
        fun onTracksChanged()
        fun onBuffering(buffering: Boolean)
        fun onPlayingChanged(playing: Boolean)
        /** Subtitle text to draw (null = none). The LibVLC engine renders its own subtitles and never calls this. */
        fun onSubtitle(text: String?)
    }

    val name: String
    fun attach(container: FrameLayout)
    fun open(url: String, headers: Map<String, String>, startMs: Long)
    fun play()
    fun pause()
    val isPlaying: Boolean
    val position: Long
    val duration: Long
    val bufferedPercent: Int
    fun seekTo(ms: Long)
    fun audioTracks(): List<Track>
    fun selectedAudio(): String?
    fun selectAudio(id: String): Boolean
    fun subtitleTracks(): List<Track>
    fun selectedSubtitle(): String?
    /** null switches subtitles off. */
    fun selectSubtitle(id: String?): Boolean
    /** Adds a UTF-8 subtitle file; returns its track id. */
    fun addSubtitle(file: File, label: String, language: String?, select: Boolean): String
    var subtitleDelayMs: Long
    fun videoSize(): String
    fun release()
}
