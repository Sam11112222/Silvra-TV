package xyz.sam1112220.silvra.tv

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import xyz.sam1112220.silvra.core.Http
import xyz.sam1112220.silvra.core.Silvra
import xyz.sam1112220.silvra.core.config.LibraryConfig
import xyz.sam1112220.silvra.core.library.LibraryScanner
import xyz.sam1112220.silvra.core.meta.Tmdb
import xyz.sam1112220.silvra.core.model.MediaItem
import xyz.sam1112220.silvra.core.model.SourceConfig
import xyz.sam1112220.silvra.core.vfs.AListClient
import xyz.sam1112220.silvra.core.vfs.ErrorKind
import xyz.sam1112220.silvra.core.vfs.Errors
import xyz.sam1112220.silvra.core.vfs.Sources
import java.io.File
import java.util.Locale

/**
 * Feature toggles of Silvra TV (PROJECT_SPEC §7). Every toggle defaults to OFF: a fresh install runs only SMB browsing,
 * read-only folder posters and the native player. Reading a toggle loads or starts nothing.
 */
object Features {
    const val POSTER_API = "poster_api"
    const val READ_DIR_CONFIG = "read_dir_config"
    const val ALIST = "alist"
    const val REMOTE = "remote"
    const val FFMPEG_AUDIO = "ffmpeg_audio"
    const val SOFTWARE_VIDEO = "software_video"
    const val PASSTHROUGH = "passthrough"
    /** 多线程下载加速 for online http(s) videos (off by default). */
    const val ACCEL = "accel"

    private fun prefs(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences("features", Context.MODE_PRIVATE)
    fun isOn(c: Context, key: String) = try { prefs(c).getBoolean(key, false) } catch (t: Throwable) { false }
    fun set(c: Context, key: String, on: Boolean) = prefs(c).edit().putBoolean(key, on).apply()

    /** The LibVLC software engine may be used (forced, or as fallback for video the hardware cannot decode). */
    fun softwareAllowed(c: Context) = isOn(c, FFMPEG_AUDIO) || isOn(c, SOFTWARE_VIDEO)

    /** 并发线程数 (1-64) used while [ACCEL] is on. */
    fun accelThreads(c: Context): Int = try {
        prefs(c).getInt("accel_threads", xyz.sam1112220.silvra.core.player.Accelerator.DEFAULT_THREADS)
    } catch (t: Throwable) { xyz.sam1112220.silvra.core.player.Accelerator.DEFAULT_THREADS }
        .coerceIn(xyz.sam1112220.silvra.core.player.Accelerator.MIN_THREADS, xyz.sam1112220.silvra.core.player.Accelerator.MAX_THREADS)

    fun setAccelThreads(c: Context, n: Int) = prefs(c).edit()
        .putInt("accel_threads", n.coerceIn(xyz.sam1112220.silvra.core.player.Accelerator.MIN_THREADS, xyz.sam1112220.silvra.core.player.Accelerator.MAX_THREADS)).apply()

    /** Connections for the player: 0 when acceleration is off (the loopback proxy is then bypassed entirely). */
    fun accelThreadCount(c: Context): Int = if (isOn(c, ACCEL)) accelThreads(c) else 0

    fun tmdbKey(c: Context): String = prefs(c).getString("tmdb_key", "").orEmpty()
    fun setTmdbKey(c: Context, k: String) = prefs(c).edit().putString("tmdb_key", k.trim()).apply()
}

/** Library sources, scanning and the poster wall state. Read-only towards SMB and AList. */
object Library {
    data class State(val items: List<MediaItem> = emptyList(), val scanning: Boolean = false, val progress: String? = null, val error: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
        android.util.Log.e("Library", "background task failed", t)
        _state.value = _state.value.copy(scanning = false, error = friendly(app, t))
    })
    private var scanJob: Job? = null
    private lateinit var app: Context
    @Volatile private var configs: Map<String, LibraryConfig> = emptyMap()

    val userAgent: String get() = Http.userAgent("SilvraTV", BuildConfig.VERSION_NAME)

    fun init(c: Context) {
        app = c.applicationContext
        register()
        val cached = MediaItem.listFromJson(cacheFile().takeIf { it.exists() }?.readText())
        _state.value = State(items = cached)
    }

    private fun cacheFile() = File(app.filesDir, "library.json")
    private fun metaFile() = File(app.filesDir, "meta.json")
    private fun prefs() = app.getSharedPreferences("sources", Context.MODE_PRIVATE)

    fun sources(): List<SourceConfig> = SourceConfig.listFromJson(prefs().getString("list", "[]"))

    fun saveSources(list: List<SourceConfig>) {
        prefs().edit().putString("list", SourceConfig.listToJson(list)).apply()
        register()
    }

    /** SMB sources always; AList sources only while the AList toggle is on. */
    fun activeSources(): List<SourceConfig> = sources().filter { it.type == SourceConfig.Type.SMB || Features.isOn(app, Features.ALIST) }

    fun register() {
        Sources.register(activeSources()) { s -> alistClient(s) }
    }

    /** AList client; a source marked "Behind Cloudflare Proxy" goes through the preferred IP (also before it is saved). */
    fun alistClient(s: SourceConfig) = AListClient(xyz.sam1112220.silvra.core.net.CloudflareIp.clientFor(s), s.alistBase(), s.user, s.password, userAgent)

    fun find(id: String): MediaItem? = _state.value.items.firstOrNull { it.id == id }

    fun config(sourceId: String): LibraryConfig? = configs[sourceId]

    fun rescan() {
        if (scanJob?.isActive == true) return
        scanJob = scope.launch { scan() }
    }

    private fun scan() {
        val sources = activeSources()
        _state.value = _state.value.copy(scanning = true, error = null)
        val all = ArrayList<MediaItem>()
        val errors = ArrayList<String>()
        val found = HashMap<String, LibraryConfig>()
        val readConfig = Features.isOn(app, Features.READ_DIR_CONFIG)
        for (s in sources) {
            try {
                val vfs = Sources.forSource(s.id) ?: continue
                val root = s.rootUrl()
                var items: List<MediaItem> = LibraryScanner(vfs, s.id, { n, name ->
                    _state.value = _state.value.copy(progress = app.getString(R.string.scan_progress, s.name, n, name))
                }).scan(root).items
                if (readConfig) {
                    // silvra-library.json from the phone app: missing or broken files just keep the scan result.
                    val cfg = try {
                        if (vfs.exists(root + Silvra.CONFIG_FILE)) LibraryConfig.parse(vfs.readAll(root + Silvra.CONFIG_FILE, Silvra.CONFIG_MAX_BYTES)) else null
                    } catch (t: Throwable) { null }
                    if (cfg != null) {
                        items = cfg.apply(items, root)
                        found[s.id] = cfg
                    }
                }
                all += items
            } catch (t: Throwable) {
                errors += s.name + ": " + friendly(app, t)
            }
        }
        configs = found
        applyMeta(all)
        all.sortByDescending { it.addedAt }
        try { cacheFile().writeText(MediaItem.listToJson(all)) } catch (t: Throwable) { }
        _state.value = State(items = if (all.isEmpty() && errors.isNotEmpty()) _state.value.items else all, scanning = false,
            error = errors.takeIf { it.isNotEmpty() }?.joinToString("  ·  "))
        if (Features.isOn(app, Features.POSTER_API)) fetchMeta(all)
    }

    // ------------------------------------------------------------------ poster API (text only, toggle)

    private fun loadMeta(): JSONObject = try { JSONObject(metaFile().readText()) } catch (t: Throwable) { JSONObject() }

    private fun applyMeta(items: List<MediaItem>) {
        if (!Features.isOn(app, Features.POSTER_API)) return
        val meta = loadMeta()
        for (m in items) {
            val e = meta.optJSONObject(m.id) ?: continue
            if (m.hasNfo) continue
            if (m.plot == null) m.plot = e.optString("plot").ifEmpty { null }
            if (m.rating <= 0) m.rating = e.optDouble("rating", 0.0)
            if (m.genres == null) m.genres = e.optString("genres").ifEmpty { null }
            if (m.year == 0) m.year = e.optInt("year")
        }
    }

    /** Looks up text info (plot, rating, genres) for titles without it. Never downloads or writes posters. */
    private fun fetchMeta(items: List<MediaItem>) {
        val key = Features.tmdbKey(app).ifEmpty { configs.values.firstNotNullOfOrNull { it.api.posterKey.ifEmpty { null } } ?: "" }
        if (key.isEmpty()) return
        val meta = loadMeta()
        val tmdb = Tmdb(Http.client(), key, Tmdb.languageFor(Locale.getDefault()))
        var changed = false
        for (m in items) {
            if (m.hasNfo || meta.has(m.id)) continue
            try {
                val match = tmdb.find(m.title, m.year, m.isSeries)
                val e = JSONObject().put("at", System.currentTimeMillis())
                if (match != null) {
                    tmdb.details(match)
                    e.put("plot", match.overview ?: "").put("rating", match.rating).put("genres", match.genres ?: "").put("year", match.year).put("tmdb", match.id)
                }
                meta.put(m.id, e)
                changed = true
            } catch (t: Tmdb.AuthException) {
                break
            } catch (t: Throwable) {
                if (t.message?.contains("429") == true) break
            }
        }
        if (changed) {
            try { metaFile().writeText(meta.toString()) } catch (t: Throwable) { }
            val current = _state.value.items
            applyMeta(current)
            _state.value = _state.value.copy(items = current.toList())
        }
    }

    fun friendly(c: Context, t: Throwable): String = try {
        when (Errors.kindOf(t)) {
            ErrorKind.NOT_FOUND -> c.getString(R.string.err_not_found)
            ErrorKind.RATE_LIMIT -> c.getString(R.string.err_rate_limit)
            ErrorKind.FORBIDDEN -> c.getString(R.string.err_forbidden)
            ErrorKind.AUTH -> c.getString(R.string.err_auth)
            ErrorKind.NETWORK -> c.getString(R.string.err_network)
            ErrorKind.HOST_NOT_FOUND -> c.getString(R.string.err_host_not_found)
            ErrorKind.TIMEOUT -> c.getString(R.string.err_timeout)
            ErrorKind.BAD_SHARE -> c.getString(R.string.err_bad_share)
            ErrorKind.DIALECT -> c.getString(R.string.err_dialect)
            ErrorKind.GUEST_DENIED -> c.getString(R.string.err_guest_denied)
            ErrorKind.ACCOUNT -> c.getString(R.string.err_account)
            else -> c.getString(R.string.err_server, Errors.detail(t))
        }
    } catch (e: Throwable) {
        t.message ?: t.javaClass.simpleName
    }
}
