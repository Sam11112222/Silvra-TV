package xyz.sam1112220.silvra.core.player

import xyz.sam1112220.silvra.core.net.CloudflareIp
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import jcifs.CIFSContext
import okhttp3.Request
import xyz.sam1112220.silvra.core.Http
import xyz.sam1112220.silvra.core.remote.RemoteSubtitle
import xyz.sam1112220.silvra.core.vfs.AListVfs
import xyz.sam1112220.silvra.core.vfs.Errors
import xyz.sam1112220.silvra.core.vfs.SmbVfs
import xyz.sam1112220.silvra.core.vfs.Sources
import xyz.sam1112220.silvra.core.vfs.readLimited
import java.io.File
import java.util.concurrent.Executors

/** One playable thing: a library file (smb:// or alist://) or an address pushed from the phone (http/https/smb). */
data class PlayEntry(
    val url: String,
    val positionKey: String,
    val title: String,
    val label: String? = null,
    val headers: Map<String, String> = emptyMap(),
    /** Credentials pushed with a remote request (memory only); null = the configured SMB source. */
    val smbAuth: Triple<String, String, String>? = null,
    val subtitles: List<RemoteSubtitle> = emptyList(),
    /** Index in [subtitles] to show at start, or -1. */
    val subtitle: Int = -1,
    val preferredAudioLanguage: String? = null,
)

/**
 * Runs one engine for a player screen: resolves addresses, picks Media3 (hardware video, FFmpeg audio per option) or
 * LibVLC (software video), switches to LibVLC at the same position when the hardware cannot decode the video (if
 * allowed), and loads external subtitles off the main thread. Main thread only.
 *
 * [accelThreads] > 0 turns on 多线程下载加速 for online http(s) links: they play through the loopback proxy, which fetches
 * them over that many connections ([MultiRangeFetcher]). 0 = off: the proxy is not involved at all.
 */
class PlayerController(
    private val context: Context,
    private val options: EngineOptions,
    private val softwareAllowed: Boolean,
    private val forceSoftware: Boolean,
    private val userAgent: String,
    private val host: Host,
    private val accelThreads: Int = 0,
) {
    interface Host {
        val container: FrameLayout
        fun onChanged()
        fun onSubtitle(text: String?)
        /** {@code needSoftware}: playback failed because the video needs software decoding, which is not allowed. */
        fun onFailed(message: String, needSoftware: Boolean)
        fun onEnded()
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    var engine: PlaybackEngine? = null
        private set
    /** Accelerated proxy address this player streams from (its window is released on the next video and on release). */
    @Volatile private var accelUrl: String? = null
    var entry: PlayEntry? = null
        private set
    var ready = false
        private set
    var buffering = true
        private set
    private var fellBack = false
    private var openedUrl: String = ""
    /** External subtitle files added for the current entry (replayed after an engine switch). */
    private val loaded = ArrayList<Sub>()

    private data class Sub(val file: File, val label: String, val lang: String?, val select: Boolean)

    private val listener = object : PlaybackEngine.Listener {
        override fun onReady() {
            ready = true
            entry?.preferredAudioLanguage?.let { lang -> engine?.audioTracks()?.firstOrNull { matches(it.language, lang) }?.let { engine?.selectAudio(it.id) } }
            host.onChanged()
        }
        override fun onEnded() = host.onEnded()
        override fun onError(message: String, canFallback: Boolean) {
            val e = engine
            if (canFallback && e is Media3Engine && !fellBack) {
                if (softwareAllowed) {
                    fellBack = true
                    val at = e.position
                    e.release()
                    start(VlcEngine.create(context, options, this, proxyHeaders), at)
                    // External subtitles belonged to the old engine: hand the same files to LibVLC.
                    loaded.forEach { (f, label, lang, sel) -> engine?.addSubtitle(f, label, lang, sel) }
                    return
                }
                host.onFailed(message, true)
                return
            }
            host.onFailed(message, false)
        }
        override fun onTracksChanged() = host.onChanged()
        override fun onBuffering(buffering: Boolean) { this@PlayerController.buffering = buffering; host.onChanged() }
        override fun onPlayingChanged(playing: Boolean) = host.onChanged()
        override fun onSubtitle(text: String?) = host.onSubtitle(text)
    }

    private val proxyHeaders: (String, Map<String, String>) -> String = { url, headers -> localProxy(context, userAgent).urlFor(url, headers) }

    fun open(e: PlayEntry, startMs: Long) {
        entry = e
        ready = false
        fellBack = false
        loaded.clear()
        engine?.release()
        stopAccel()
        if (io.isShutdown) return
        io.execute {
            val resolved = try { resolve(e) } catch (t: Throwable) { main.post { host.onFailed(Errors.detail(t), false) }; return@execute }
            // LibVLC (forced or as fallback) reaches header-carrying URLs through the loopback proxy; bind it here, off the main thread.
            if ((e.headers.isNotEmpty() || CloudflareIp.routesUrl(resolved)) && softwareAllowed) try { localProxy(context, userAgent) } catch (t: Throwable) { }
            main.post {
                openedUrl = resolved
                val eng = if (forceSoftware) VlcEngine.create(context, options, listener, proxyHeaders)
                else Media3Engine(context, Http.client(), userAgent, options, listener)
                start(eng, startMs)
                loadSubtitles(e)
            }
        }
    }

    private fun start(e: PlaybackEngine, startMs: Long) {
        engine = e
        e.attach(host.container)
        val headers = if (openedUrl.startsWith("http://127.0.0.1")) emptyMap() else entry?.headers.orEmpty()
        e.open(openedUrl, headers, startMs)
        host.onChanged()
    }

    /** Network address the engines can open (SMB through the local proxy, AList through its signed /d/ link). */
    private fun resolve(e: PlayEntry): String {
        val u = e.url
        return when {
            u.startsWith("smb://", true) -> {
                val ctx: CIFSContext? = e.smbAuth?.let { (d, user, pw) -> SmbVfs.buildContext(d, user, pw) }
                if (ctx == null && Sources.sourceIdOf(u) == null) throw IllegalStateException("SMB share not configured")
                localProxy(context, userAgent).urlFor(u, emptyMap(), ctx)
            }
            u.startsWith("alist://") -> (Sources.forUrl(u) as AListVfs).playUrl(u).let { play -> accelerated(u, play, emptyMap()) ?: play }
            else -> accelerated(u, u, e.headers) ?: u
        }
    }

    /**
     * 多线程下载加速: the loopback address that fetches [direct] (for library URL [key]) over [accelThreads] connections, or
     * null to play it directly (off, not an online http(s) link, or the server cannot serve ranges). Network I/O.
     */
    private fun accelerated(key: String, direct: String, headers: Map<String, String>): String? {
        if (accelThreads <= 0 || !Accelerator.eligible(direct)) return null
        val proxy = try { localProxy(context, userAgent) } catch (t: Throwable) { return null }
        if (!proxy.probeAccel(key, direct, headers)) return null
        return proxy.urlFor(key, headers, accelThreads = accelThreads, resolved = direct.takeIf { key != direct }).also { accelUrl = it }
    }

    private fun stopAccel() {
        val url = accelUrl ?: return
        accelUrl = null
        proxy?.stopAccel(url)
    }

    private fun loadSubtitles(e: PlayEntry) {
        e.subtitles.forEachIndexed { i, s -> addSubtitle(s, i == e.subtitle) }
    }

    /** Fetches a subtitle (URL, library file or inline text) in the background and hands it to the engine. */
    fun addSubtitle(s: RemoteSubtitle, select: Boolean) {
        if (io.isShutdown) return
        try { io.execute {
            val file = try { subtitleFile(context, s) } catch (t: Throwable) { null } ?: return@execute
            main.post {
                val label = s.label ?: s.lang ?: file.nameWithoutExtension
                loaded += Sub(file, label, s.lang, select)
                engine?.addSubtitle(file, label, s.lang, select)
                host.onChanged()
            }
        } } catch (e: java.util.concurrent.RejectedExecutionException) {
            // the player closed meanwhile
        }
    }

    fun release() {
        engine?.release()
        engine = null
        stopAccel()
        io.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    companion object {
        @Volatile private var proxy: StreamProxy? = null

        /** Local (127.0.0.1) proxy used for SMB and for http streams that need extra headers on LibVLC. */
        fun localProxy(c: Context, ua: String): StreamProxy = proxy ?: synchronized(this) {
            proxy ?: StreamProxy(Http.client(), ua, lan = false).also { proxy = it }
        }

        private fun matches(trackLang: String?, wanted: String): Boolean {
            val t = trackLang?.lowercase() ?: return false
            val w = wanted.lowercase()
            return t == w || t.startsWith(w) || w.startsWith(t) || (w.startsWith("zh") && (t == "chi" || t == "zho"))
        }

        /** Downloads / decodes a subtitle into the cache as UTF-8, keeping its format (ASS styling for LibVLC). */
        fun subtitleFile(c: Context, s: RemoteSubtitle): File {
            val bytes: ByteArray = when {
                s.data != null -> s.data.toByteArray(Charsets.UTF_8)
                s.url == null -> throw IllegalArgumentException("no subtitle source")
                s.url.startsWith("http://", true) || s.url.startsWith("https://", true) ->
                    Http.client().newCall(Request.Builder().url(s.url).build()).execute().use { r ->
                        if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                        readLimited(r.body!!.byteStream(), 4 * 1024 * 1024)
                    }
                else -> Sources.readAll(s.url, 4 * 1024 * 1024)
            }
            val text = SubtitleParser.decode(bytes)
            val ext = (s.format ?: s.url?.substringBefore('?')?.substringAfterLast('.') ?: "srt").lowercase().takeIf { it in setOf("srt", "ass", "ssa", "vtt") } ?: "srt"
            val dir = File(c.cacheDir, "subs").apply { mkdirs() }
            val f = File(dir, "sub-" + Integer.toHexString((s.url ?: s.data ?: "").hashCode()) + "-" + System.nanoTime() + "." + ext)
            f.writeText(text, Charsets.UTF_8)
            return f
        }
    }
}
