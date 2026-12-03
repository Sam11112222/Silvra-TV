package xyz.sam1112220.silvra.core.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Concurrent latency benchmark for Cloudflare anycast IPs.
 *
 * Per candidate and port: [Config.attempts] TCP connects (packet loss + average connect time), and on the first good
 * connection of each HTTPS port a TLS handshake with the real server name as SNI (handshake time; with a strict SNI
 * the certificate must also match). Optional phases: a download speed check for the fastest few, and an end-to-end
 * check that the user's own server answers through Cloudflare on that IP (Host header and SNI unchanged).
 *
 * All socket work runs on a private pool; cancelling the calling coroutine closes in-flight sockets at once.
 */
class CloudflareScanner(private val http: OkHttpClient, private val userAgent: String) {

    data class Port(val port: Int, val tls: Boolean)
    data class Verify(val host: String, val port: Int, val https: Boolean)

    data class Config(
        val candidates: List<String>,
        val ports: List<Port>,
        /** TLS server name for the handshake test. */
        val sni: String,
        /** [sni] is the user's own host: the certificate must be valid for it. */
        val strictCert: Boolean,
        val attempts: Int = 3,
        val connectTimeoutMs: Int = 1000,
        val handshakeTimeoutMs: Int = 2000,
        val parallelism: Int = 32,
        val speedTest: Boolean = false,
        val speedTop: Int = 5,
        val verify: Verify? = null,
        val verifyTop: Int = 6,
    )

    data class Result(
        val ip: String,
        val sent: Int,
        val received: Int,
        val tcpMs: Int,
        val tlsMs: Int,
        /** KiB/s from the speed phase; -1 not tested, 0 failed. */
        val speedKBps: Int = -1,
        /** null not checked, true the server answered through Cloudflare, false it did not. */
        val verified: Boolean? = null,
    ) {
        val lossPercent: Int get() = if (sent == 0) 100 else ((sent - received) * 100 + sent / 2) / sent
        val latencyMs: Int get() = tcpMs + tlsMs
    }

    enum class Phase { LATENCY, SPEED, VERIFY }

    data class Progress(val phase: Phase, val done: Int, val total: Int, val reachable: Int, val top: List<Result>)

    private lateinit var pool: ExecutorService

    /** Runs the whole benchmark; returns usable results, best first. Cancellable at any point. */
    suspend fun run(cfg: Config, progress: (Progress) -> Unit): List<Result> = withContext(Dispatchers.Default) {
        pool = Executors.newFixedThreadPool(cfg.parallelism.coerceIn(1, 64)) { r -> Thread(r, "cf-scan").apply { isDaemon = true } }
        try {
            val found = java.util.Collections.synchronizedList(ArrayList<Result>())
            val done = AtomicInteger()
            val lastEmit = AtomicLong(0)
            val total = cfg.candidates.size
            val gate = Semaphore(cfg.parallelism.coerceIn(1, 64))
            progress(Progress(Phase.LATENCY, 0, total, 0, emptyList()))
            coroutineScope {
                for (ip in cfg.candidates) launch {
                    gate.withPermit {
                        probe(ip, cfg)?.let { found += it }
                        val d = done.incrementAndGet()
                        val now = System.nanoTime()
                        val last = lastEmit.get()
                        if (d == total || now - last > 150_000_000L && lastEmit.compareAndSet(last, now)) {
                            val snapshot = synchronized(found) { found.toList() }
                            progress(Progress(Phase.LATENCY, d, total, snapshot.size, rank(snapshot).take(TOP)))
                        }
                    }
                }
            }
            var ranked = rank(found.toList())

            if (cfg.speedTest && ranked.isNotEmpty()) {
                val pick = ranked.take(cfg.speedTop)
                val measured = HashMap<String, Int>()
                pick.forEachIndexed { i, r ->
                    progress(Progress(Phase.SPEED, i, pick.size, ranked.size, ranked.take(TOP)))
                    measured[r.ip] = speed(r.ip)
                }
                ranked = rank(ranked.map { r -> measured[r.ip]?.let { r.copy(speedKBps = it) } ?: r })
            }

            val v = cfg.verify
            if (v != null && ranked.isNotEmpty()) {
                val checked = HashMap<String, Boolean>()
                for ((i, r) in ranked.take(cfg.verifyTop).withIndex()) {
                    progress(Progress(Phase.VERIFY, i, minOf(cfg.verifyTop, ranked.size), ranked.size, ranked.take(TOP)))
                    val ok = verify(r.ip, v)
                    checked[r.ip] = ok
                    if (ok) break
                }
                ranked = ranked.map { r -> checked[r.ip]?.let { r.copy(verified = it) } ?: r }
            }
            ranked
        } finally {
            pool.shutdownNow()
        }
    }

    // ------------------------------------------------------------------ latency

    private suspend fun probe(ip: String, cfg: Config): Result? {
        val bytes = IpLiteral.parse(ip) ?: return null
        val addr = InetAddress.getByAddress(bytes)
        var sent = 0
        var received = 0
        var tcpTotal = 0L
        var tlsWorst = 0
        for (p in cfg.ports) {
            var handshakeDone = !p.tls
            for (a in 0 until cfg.attempts) {
                sent++
                val sock = Socket()
                try {
                    val t0 = System.nanoTime()
                    blocking(sock) { sock.connect(InetSocketAddress(addr, p.port), cfg.connectTimeoutMs) }
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    received++
                    tcpTotal += ms
                    if (!handshakeDone) {
                        handshakeDone = true
                        val tls = handshake(sock, p.port, cfg)
                        if (tls < 0) return null                       // TCP works but HTTPS does not: useless
                        tlsWorst = maxOf(tlsWorst, tls)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // timeout / refused / reset = one lost probe
                } finally {
                    quietly(sock)
                }
            }
            if (!handshakeDone) return null                            // never reached the port at all
        }
        if (received == 0) return null
        return Result(ip, sent, received, (tcpTotal / received).toInt(), tlsWorst)
    }

    /** TLS handshake on a connected socket; milliseconds, or -1 when it fails (or the certificate does not match). */
    private suspend fun handshake(sock: Socket, port: Int, cfg: Config): Int {
        val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(sock, cfg.sni, port, true) as SSLSocket
        try {
            ssl.soTimeout = cfg.handshakeTimeoutMs
            if (IpLiteral.parse(cfg.sni) == null) {
                ssl.sslParameters = ssl.sslParameters.apply { serverNames = listOf(SNIHostName(cfg.sni)) }
            }
            val t0 = System.nanoTime()
            blocking(ssl) { ssl.startHandshake() }
            val ms = ((System.nanoTime() - t0) / 1_000_000).toInt()
            if (cfg.strictCert && !HttpsURLConnection.getDefaultHostnameVerifier().verify(cfg.sni, ssl.session)) return -1
            return ms
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return -1
        } finally {
            quietly(ssl)
        }
    }

    // ------------------------------------------------------------------ speed and end-to-end check

    /** Downloads up to [SPEED_BYTES] (max [SPEED_MS]) from speed.cloudflare.com through [ip]; KiB/s, 0 on failure. */
    private suspend fun speed(ip: String): Int {
        val bytes = IpLiteral.parse(ip) ?: return 0
        val client = pinned(SPEED_HOST, bytes).newBuilder().readTimeout(4, TimeUnit.SECONDS).callTimeout(SPEED_MS + 4000L, TimeUnit.MILLISECONDS).build()
        val call = client.newCall(Request.Builder().url("https://$SPEED_HOST/__down?bytes=$SPEED_BYTES").header("User-Agent", userAgent).build())
        return try {
            blockingCall(call) {
                call.execute().use { r ->
                    val body = r.body
                    if (!r.isSuccessful || body == null) return@use 0
                    val input = body.byteStream()
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    val t0 = System.nanoTime()
                    while (read < SPEED_BYTES) {
                        val n = input.read(buf)
                        if (n < 0) break
                        read += n
                        if ((System.nanoTime() - t0) / 1_000_000 >= SPEED_MS) break
                    }
                    val ms = maxOf(1L, (System.nanoTime() - t0) / 1_000_000)
                    if (read < 64 * 1024) 0 else (read * 1000 / ms / 1024).toInt()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            0
        }
    }

    /** True when [v] answers through Cloudflare on [ip] (Server: cloudflare / CF-RAY), with Host and SNI unchanged. */
    private suspend fun verify(ip: String, v: Verify): Boolean {
        val bytes = IpLiteral.parse(ip) ?: return false
        val url = HttpUrl.Builder().scheme(if (v.https) "https" else "http").host(v.host).port(v.port).addPathSegment("ping").build()
        val call = pinned(v.host, bytes).newCall(Request.Builder().url(url).header("User-Agent", userAgent).build())
        return try {
            blockingCall(call) {
                call.execute().use { r ->
                    val viaCloudflare = r.header("CF-RAY") != null || r.header("Server")?.contains("cloudflare", ignoreCase = true) == true
                    // Cloudflare's own 1xxx errors (1001 DNS, 1003 direct IP, 1014 CNAME …) mean the host is not
                    // served on this IP. Origin errors (52x) still prove the route works.
                    val cfError = r.code >= 400 && r.peekBody(4096).string().let { CF_ERROR.containsMatchIn(it) }
                    viaCloudflare && !cfError
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            false
        }
    }

    /** One-off client that resolves exactly [host] to [ip] (everything else is refused), without pooling. */
    private fun pinned(host: String, ip: ByteArray): OkHttpClient = http.newBuilder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                if (hostname.equals(host, ignoreCase = true)) listOf(InetAddress.getByAddress(hostname, ip))
                else throw java.net.UnknownHostException("$hostname is not part of this test")
        })
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(3, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS)
        .build()

    // ------------------------------------------------------------------ helpers

    /** Runs a blocking socket step on the scan pool; cancellation closes [c] so the step ends immediately. */
    private suspend fun <T> blocking(c: Closeable, block: () -> T): T = suspendCancellableCoroutine { cont ->
        val f = pool.submit { cont.resumeWith(runCatching(block)) }
        cont.invokeOnCancellation { quietly(c); f.cancel(true) }
    }

    private suspend fun <T> blockingCall(call: Call, block: () -> T): T = suspendCancellableCoroutine { cont ->
        val f = pool.submit { cont.resumeWith(runCatching(block)) }
        cont.invokeOnCancellation { call.cancel(); f.cancel(true) }
    }

    private fun quietly(c: Closeable) {
        try { c.close() } catch (t: Throwable) { }
    }

    companion object {
        const val TOP = 40
        private val CF_ERROR = Regex("""(?i)error(?: code)?[: ]+1\d{3}\b""")
        const val SPEED_HOST = "speed.cloudflare.com"
        const val SPEED_BYTES = 8L * 1024 * 1024
        const val SPEED_MS = 4000L

        /**
         * Lowest packet loss first; among equal loss, IPs with a measured speed (fastest first), then untested ones,
         * then those whose download failed; ties broken by the lowest TCP + TLS latency.
         */
        val ORDER: Comparator<Result> = compareBy<Result>(
            { it.lossPercent },
            { when { it.speedKBps > 0 -> 0; it.speedKBps < 0 -> 1; else -> 2 } },
            { if (it.speedKBps > 0) -it.speedKBps else 0 },
            { it.latencyMs },
            { it.ip },
        )

        fun rank(list: List<Result>): List<Result> = list.sortedWith(ORDER)
    }
}
