package xyz.sam1112220.silvra.core.net

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import xyz.sam1112220.silvra.core.Http
import xyz.sam1112220.silvra.core.model.SourceConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Cloudflare Preferred IP for AList / OpenList servers behind Cloudflare's proxy (orange cloud).
 *
 * Per-device setting (it depends on the network the device is on). Nothing is loaded until a server is marked as
 * proxied or the settings screen is opened, so with the feature unused it costs one empty-set check per DNS lookup.
 * Changing the IP or the marked servers takes effect at once: idle pooled connections are evicted.
 */
object CloudflareIp {

    data class Settings(
        val enabled: Boolean = false,
        val ip: String = "",
        /** HTTPS ports to test; empty = automatic (ports of the marked servers, else 443). */
        val ports: List<Int> = emptyList(),
        val sampleSize: Int = SAMPLE_STANDARD,
        val speedTest: Boolean = false,
        val builtInRanges: Boolean = true,
        val customCandidates: String = "",
        val importUrl: String = "",
        val lastScanAt: Long = 0,
        val results: List<CloudflareScanner.Result> = emptyList(),
    )

    data class Server(val host: String, val port: Int, val https: Boolean)

    enum class Note { NONE, SELECTED, NOTHING_REACHABLE, NOT_VERIFIED, NO_CANDIDATES, CANCELLED, FAILED }

    /** Live scan state; [phase] null while running means "preparing candidates". */
    data class ScanState(
        val running: Boolean = false,
        val phase: CloudflareScanner.Phase? = null,
        val done: Int = 0,
        val total: Int = 0,
        val reachable: Int = 0,
        val top: List<CloudflareScanner.Result> = emptyList(),
        val note: Note = Note.NONE,
        val detail: String? = null,
    )

    const val SAMPLE_QUICK = 128
    const val SAMPLE_STANDARD = 384
    const val SAMPLE_DEEP = 1024
    private const val KEEP = 50
    private const val MAX_PORTS = 3
    private const val MAX_IMPORT = 512L * 1024
    private const val PREFS = "cloudflare_ip"

    @Volatile private var app: Context? = null
    private val lock = Any()
    @Volatile private var loaded = false
    private val _settings = MutableStateFlow(Settings())
    @Volatile private var servers: List<Server> = emptyList()
    @Volatile private var routing = PreferredRouting.NONE
    private val running = AtomicBoolean(false)
    private val _scan = MutableStateFlow(ScanState())

    /** DNS installed in the app's shared OkHttp client. */
    val dns = CloudflarePreferredDns({ currentRouting() })

    val scan: StateFlow<ScanState> = _scan

    val settings: StateFlow<Settings>
        get() { ensureLoaded(); return _settings }

    /** Called from Application.onCreate; stores the context only (no I/O). */
    fun attach(c: Context) { app = c.applicationContext }

    // ------------------------------------------------------------------ routing

    private fun currentRouting(): PreferredRouting {
        if (servers.isEmpty()) return PreferredRouting.NONE
        ensureLoaded()
        return routing
    }

    /** Called whenever the library sources are (re)registered. Only AList sources marked as proxied count. */
    fun setServers(sources: List<SourceConfig>) {
        val list = sources.filter { it.type == SourceConfig.Type.ALIST && it.isCloudflareProxied }.mapNotNull(::serverOf).distinct()
        synchronized(lock) {
            if (list == servers) return
            servers = list
            if (loaded) rebuild()
        }
        evict()
    }

    fun servers(): List<Server> = servers

    /** Host, port and scheme of an AList source; null for bare IP addresses (Cloudflare cannot proxy those). */
    fun serverOf(s: SourceConfig): Server? {
        val u = s.alistBase().toHttpUrlOrNull() ?: return null
        if (IpLiteral.parse(u.host) != null) return null
        return Server(u.host, u.port, u.isHttps)
    }

    /** The preferred IP when the optimisation is on and the address is valid. */
    fun activeIp(): String? = settings.value.let { s -> if (s.enabled && IpLiteral.isValid(s.ip)) s.ip else null }

    /** Whether requests to [url] currently go through the preferred IP (used to send LibVLC through the proxy). */
    fun routesUrl(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host ?: return false
        return currentRouting().addressFor(host) != null
    }

    /**
     * Client for one source: the shared client, or — for a source marked as proxied — one that routes its host even
     * before the source is saved (the "Test and save" check in the source editors).
     */
    fun clientFor(s: SourceConfig): OkHttpClient {
        val server = if (s.type == SourceConfig.Type.ALIST && s.isCloudflareProxied) serverOf(s) else null
        if (server == null) return Http.client()
        return Http.client().newBuilder().dns(CloudflarePreferredDns({
            ensureLoaded()
            PreferredRouting(routing.hosts + server.host, activeBytes())
        })).build()
    }

    private fun activeBytes(): ByteArray? = _settings.value.let { s -> if (s.enabled) IpLiteral.parse(s.ip) else null }

    private fun rebuild() {
        routing = PreferredRouting(servers.map { it.host }, activeBytes())
    }

    /** Drops idle pooled connections so the next request resolves again (new IP, or back to system DNS). */
    private fun evict() {
        try { Http.client().connectionPool.evictAll() } catch (t: Throwable) { }
    }

    // ------------------------------------------------------------------ settings

    fun update(transform: (Settings) -> Settings) {
        ensureLoaded()
        var routingChanged = false
        synchronized(lock) {
            val old = _settings.value
            val new = transform(old)
            if (new == old) return
            _settings.value = new
            write(new)
            if (old.enabled != new.enabled || old.ip != new.ip) {
                rebuild()
                routingChanged = true
            }
        }
        if (routingChanged) evict()
    }

    /** Uses [ip] from now on; false when it is not an IPv4 / IPv6 literal. */
    fun select(ip: String): Boolean {
        val n = IpLiteral.normalize(ip) ?: return false
        update { it.copy(ip = n, enabled = true) }
        return true
    }

    fun setEnabled(on: Boolean) = update { it.copy(enabled = on && IpLiteral.isValid(it.ip)) }

    /** Forgets the IP: every host goes back to the system resolver. */
    fun clear() = update { it.copy(ip = "", enabled = false) }

    /** Ports the automatic mode tests: those of the marked servers, else 443. */
    fun autoPorts(): List<Pair<Int, Boolean>> = servers.map { it.port to it.https }.distinct().ifEmpty { listOf(443 to true) }.take(MAX_PORTS)

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            prefs()?.let { _settings.value = read(it) }
            loaded = true
            rebuild()
        }
    }

    private fun prefs(): SharedPreferences? = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(p: SharedPreferences): Settings = try {
        Settings(
            enabled = p.getBoolean("enabled", false),
            ip = p.getString("ip", "").orEmpty(),
            ports = p.getString("ports", "").orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..65535 },
            sampleSize = p.getInt("sample", SAMPLE_STANDARD).coerceIn(16, 4096),
            speedTest = p.getBoolean("speed", false),
            builtInRanges = p.getBoolean("builtin", true),
            customCandidates = p.getString("custom", "").orEmpty(),
            importUrl = p.getString("import_url", "").orEmpty(),
            lastScanAt = p.getLong("last_scan", 0),
            results = resultsFromJson(p.getString("results", null)),
        )
    } catch (t: Throwable) {
        Settings()
    }

    private fun write(s: Settings) {
        prefs()?.edit()
            ?.putBoolean("enabled", s.enabled)?.putString("ip", s.ip)?.putString("ports", s.ports.joinToString(","))
            ?.putInt("sample", s.sampleSize)?.putBoolean("speed", s.speedTest)?.putBoolean("builtin", s.builtInRanges)
            ?.putString("custom", s.customCandidates)?.putString("import_url", s.importUrl)
            ?.putLong("last_scan", s.lastScanAt)?.putString("results", resultsToJson(s.results))
            ?.apply()
    }

    fun resultsToJson(list: List<CloudflareScanner.Result>): String = JSONArray().apply {
        list.forEach { r ->
            put(JSONObject().put("ip", r.ip).put("s", r.sent).put("r", r.received).put("t", r.tcpMs).put("h", r.tlsMs)
                .put("k", r.speedKBps).put("v", r.verified ?: JSONObject.NULL))
        }
    }.toString()

    fun resultsFromJson(text: String?): List<CloudflareScanner.Result> = try {
        val a = JSONArray(text ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val ip = IpLiteral.normalize(o.optString("ip")) ?: return@mapNotNull null
            CloudflareScanner.Result(ip, o.optInt("s"), o.optInt("r"), o.optInt("t"), o.optInt("h"), o.optInt("k", -1),
                if (o.isNull("v")) null else o.optBoolean("v"))
        }
    } catch (t: Throwable) {
        emptyList()
    }

    // ------------------------------------------------------------------ scan

    /** All candidates for one scan: current IP (re-measured), the user's IPs, and a sample of the ranges. */
    fun candidates(s: Settings): List<String> {
        val parsed = CloudflareRanges.parseList(s.customCandidates)
        val ranges = (if (s.builtInRanges) CloudflareRanges.builtIn else emptyList()) + parsed.cidrs
        val out = LinkedHashSet<String>()
        if (IpLiteral.isValid(s.ip)) out += s.ip
        out += parsed.ips
        out += CloudflareRanges.sample(ranges, s.sampleSize)
        return out.toList()
    }

    /**
     * Benchmarks the candidates and switches to the best IP. Must run in a scope tied to the settings screen: leaving
     * the screen cancels it (sockets are closed at once). With a marked server present, only an IP that served that
     * server through Cloudflare is chosen automatically.
     */
    suspend fun runScan(userAgent: String) {
        ensureLoaded()
        if (!running.compareAndSet(false, true)) return
        _scan.value = ScanState(running = true)
        try {
            val s = _settings.value
            val list = withContext(Dispatchers.Default) { candidates(s) }
            if (list.isEmpty()) {
                _scan.value = ScanState(note = Note.NO_CANDIDATES)
                return
            }
            val srv = servers
            val ports = if (s.ports.isNotEmpty()) s.ports.take(MAX_PORTS).map { CloudflareScanner.Port(it, it !in CloudflareRanges.HTTP_PORTS) }
            else autoPorts().map { (p, tls) -> CloudflareScanner.Port(p, tls) }
            val sniServer = srv.firstOrNull { it.https }
            val verify = srv.firstOrNull()?.let { CloudflareScanner.Verify(it.host, it.port, it.https) }
            val cfg = CloudflareScanner.Config(
                candidates = list, ports = ports,
                sni = sniServer?.host ?: CloudflareScanner.SPEED_HOST, strictCert = sniServer != null,
                speedTest = s.speedTest, verify = verify,
            )
            val results = CloudflareScanner(Http.client(), userAgent).run(cfg) { p ->
                _scan.value = ScanState(running = true, phase = p.phase, done = p.done, total = p.total, reachable = p.reachable, top = p.top)
            }
            val top = results.take(KEEP)
            val best = if (verify != null) results.firstOrNull { it.verified == true } else results.firstOrNull()
            update { it.copy(results = top, lastScanAt = System.currentTimeMillis()) }
            if (best != null) select(best.ip)
            _scan.value = ScanState(
                top = top,
                note = when {
                    results.isEmpty() -> Note.NOTHING_REACHABLE
                    best == null -> Note.NOT_VERIFIED
                    else -> Note.SELECTED
                },
                detail = best?.ip ?: verify?.host,
            )
        } catch (e: CancellationException) {
            _scan.value = ScanState(top = _scan.value.top, note = Note.CANCELLED)
            throw e
        } catch (t: Throwable) {
            _scan.value = ScanState(note = Note.FAILED, detail = t.message ?: t.javaClass.simpleName)
        } finally {
            running.set(false)
        }
    }

    /** Replaces the custom candidates with the IPs / ranges found at [url] (plain text, one per line, or CSV). */
    suspend fun importCandidates(url: String, userAgent: String): CloudflareRanges.Parsed {
        val u = url.trim().toHttpUrlOrNull() ?: throw IOException("not an http(s) address")
        val call = Http.client().newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(u).header("User-Agent", userAgent).build())
        val text = await(call) { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val src = r.body?.source() ?: throw IOException("empty response")
            val buf = Buffer()
            while (buf.size < MAX_IMPORT) if (src.read(buf, MAX_IMPORT - buf.size) < 0) break
            buf.readUtf8()
        }
        val parsed = withContext(Dispatchers.Default) { CloudflareRanges.parseList(text) }
        if (parsed.ips.isEmpty() && parsed.cidrs.isEmpty()) throw IOException("no IP addresses found")
        val normalized = (parsed.ips + parsed.cidrs.map { CloudflareRanges.toText(it.base) + "/" + it.prefix }).joinToString("\n")
        update { it.copy(customCandidates = normalized, importUrl = u.toString()) }
        return parsed
    }

    /** Runs an OkHttp call asynchronously; cancelling the coroutine cancels the call. */
    private suspend fun <T> await(call: Call, read: (Response) -> T): T = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val v = response.use(read)
                    if (cont.isActive) cont.resume(v)
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(t)
                }
            }
        })
    }
}
