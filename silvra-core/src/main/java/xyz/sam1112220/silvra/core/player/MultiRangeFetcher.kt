package xyz.sam1112220.silvra.core.player

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 多线程下载加速: limits, presets, eligibility and how a thread count maps to chunk size, window and memory. */
object Accelerator {
    const val MIN_THREADS = 1
    const val MAX_THREADS = 64
    const val DEFAULT_THREADS = 8
    val PRESETS = listOf(2, 4, 8, 12, 16, 32)

    /** One window: chunk size, chunks buffered or in flight at most, and parallel connections. */
    data class Plan(val chunkBytes: Int, val windowChunks: Int, val parallel: Int) {
        val windowBytes: Long get() = chunkBytes.toLong() * windowChunks
    }

    /**
     * 2 MB chunks up to 16 threads (1 MB above, so 32-64 connections still fit the budget); the window holds two chunks per
     * thread (at least four) but never more than [capBytes]; connections = min(threads, window).
     */
    fun plan(threads: Int, capBytes: Long): Plan {
        val n = threads.coerceIn(MIN_THREADS, MAX_THREADS)
        val chunk = if (n <= 16) 2 shl 20 else 1 shl 20
        val window = minOf(capBytes / chunk, maxOf(4, n * 2).toLong()).toInt().coerceAtLeast(2)
        return Plan(chunk, window, minOf(n, window))
    }

    /** RAM for buffered chunks: a quarter of the heap, between 32 MB and 64 MB. */
    fun memoryCap(maxHeap: Long = Runtime.getRuntime().maxMemory()): Long = (maxHeap / 4).coerceIn(32L shl 20, 64L shl 20)

    /**
     * Only http(s) links are accelerated: never SMB or files (they never reach here), the loopback proxy, Silvra's own
     * phone-to-TV relay of SMB files (`/v/` on a private address) or adaptive playlists (HLS / DASH segments resolve
     * against the origin). An AList server on the LAN qualifies: its `/d/` link usually redirects to a cloud drive, and
     * the range probe decides the rest.
     */
    fun eligible(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        val path = u.encodedPath.lowercase()
        if (path.endsWith(".m3u8") || path.endsWith(".m3u") || path.endsWith(".mpd") || path.endsWith(".ism") || path.endsWith("/manifest")) return false
        val host = u.host.lowercase()
        if (host == "localhost") return false
        if (host.all { it.isDigit() || it == '.' } || host.contains(':')) {
            val a = try { InetAddress.getByName(host) } catch (e: Exception) { return false }   // a literal: no DNS lookup
            if (a.isLoopbackAddress || a.isAnyLocalAddress) return false
            if (StreamProxy.isLocal(a) && path.startsWith("/v/")) return false
        }
        return true
    }

    /** Playlists and API answers that happen to allow ranges are not videos. */
    internal fun isPlaylistType(type: String?): Boolean {
        val t = type?.lowercase() ?: return false
        return t.contains("mpegurl") || t.contains("dash+xml") || t.contains("json") || t.startsWith("text/html")
    }
}

/**
 * IDM-style multi-connection reader for one http(s) video, served through the local loopback proxy ([StreamProxy]).
 *
 * - [probe] (`Range: bytes=0-0`) decides first: without `206`, a total length or a video-sized file the player gets the
 *   direct URL and the proxy is not involved at all.
 * - The file is split into fixed chunks aligned to absolute offsets. For the player's current request a window of chunks
 *   ([Accelerator.plan]) is fetched concurrently, each on its own HTTP/1.1 connection (HTTP/2 is off, so every worker is an
 *   independent TCP stream), into an ordered in-memory buffer; a chunk is released the moment the player has it.
 * - The first chunk of a new window streams straight to the player (fast start and fast seeks) while workers fetch the
 *   following ones; small reads (container headers / trailers such as an MP4 `moov` or MKV cues) pass through as one request
 *   and leave the main window alone.
 * - A seek inside the window keeps the chunks already fetched; outside it the old window's requests are cancelled and a
 *   new window starts at the new offset. Windows belong to one proxy URL (one player), so two players never disturb
 *   each other; [release] frees a player's window once its connection has gone quiet.
 * - Memory is capped: new chunks are dispatched only while (buffered + in flight) chunks fit the window.
 * - 429 / 408 / 5xx / timeouts back off exponentially (honouring Retry-After) and retry that chunk; expired signed links
 *   (401 / 403 / 410) are renewed once; a chunk that still fails is streamed by the player's own connection, and after two
 *   failures the request continues as a single stream instead of stalling.
 */
class MultiRangeFetcher(
    client: OkHttpClient,
    private val userAgent: String,
    private val memoryCap: Long = Accelerator.memoryCap(),
    private val passthroughBytes: Long = 1L shl 20,
    private val minLength: Long = 4L shl 20,
    private val stallMs: Long = 45_000,
    private val retryBaseMs: Long = 250,
) {
    private val http: OkHttpClient = client.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(Accelerator.MAX_THREADS + 4, 30, TimeUnit.SECONDS))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private class Probe(val ranges: Boolean, val length: Long = -1, val type: String? = null, val url: String = "")

    private val probes = ConcurrentHashMap<String, Probe>()
    private val windows = HashMap<String, Window>()
    private val peakWorkers = java.util.concurrent.atomic.AtomicInteger()

    /**
     * Whether [url] can be fetched in ranges and is worth it (cached per [probeKey], the library URL). Network errors
     * answer false without caching, so the next play asks again.
     */
    fun probe(probeKey: String, url: String, headers: Map<String, String>, refresh: (() -> String)? = null): Boolean {
        probes[probeKey]?.let { return it.ranges }
        val p = probeNow(url, headers, refresh) ?: return false
        probes[probeKey] = p
        return p.ranges
    }

    /**
     * Serves the player's request for [url] with [threads] connections. [key] names the player's stream (its proxy
     * token: one window each), [probeKey] the library URL. Returns false, before writing anything, when acceleration does
     * not apply; the caller then relays a single stream.
     */
    fun serve(
        out: OutputStream, key: String, probeKey: String, url: String, headers: Map<String, String>, range: String?, head: Boolean,
        fallbackType: String, threads: Int, refresh: (() -> String)? = null,
    ): Boolean {
        if (threads <= 0) return false
        val p = probes[probeKey] ?: probeNow(url, headers, refresh)?.also { probes[probeKey] = it } ?: return false
        if (!p.ranges) return false
        val len = p.length
        val r = parseRange(range, len)
        if (r == null) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$len\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            return true
        }
        val (start, end) = r
        val count = end - start + 1
        var type = p.type
        if (type == null || type.startsWith("application/octet-stream") || type.startsWith("text/")) type = fallbackType
        val h = StringBuilder(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            .append("Content-Type: ").append(type).append("\r\n")
            .append("Accept-Ranges: bytes\r\nContent-Length: ").append(count).append("\r\n")
        if (range != null) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n")
        out.write(h.append("Connection: close\r\n\r\n").toString().toByteArray())
        out.flush()
        if (head) return true
        val source = Source(url, p.url, headers, refresh)
        if (count <= passthroughBytes) {
            // Header / trailer read (MP4 moov, MKV cues …): one request, the main window keeps running.
            source.stream(out, start, end, { true }, {})
        } else {
            val (w, gen) = windowFor(key, source, len, start, end, threads)
            w.consume(out, start, end, gen)
        }
        out.flush()
        return true
    }

    /** Stops [key]'s window at once: in-flight requests cancelled, buffer freed. */
    fun cancel(key: String) {
        val w = synchronized(windows) { windows.remove(key) }
        w?.close()
        if (synchronized(windows) { windows.isEmpty() }) http.connectionPool.evictAll()
    }

    /**
     * The player of stream [key] closed or moved to another video: once no request of it is being served any more (its
     * socket is gone; at most [waitMs]), the window is cancelled and the probe of [probeKey] forgotten. Blocks: call it
     * on a background thread. A window still busy after [waitMs] belongs to a new player on the same stream and stays.
     */
    fun release(key: String, probeKey: String?, waitMs: Long = 60_000) {
        val deadline = System.currentTimeMillis() + waitMs
        while (true) {
            var gone: Window? = null
            var empty = false
            val done = synchronized(windows) {
                val w = windows[key]
                if (w == null || w.idle()) {
                    if (w != null) gone = windows.remove(key)
                    empty = windows.isEmpty()
                    true
                } else false
            }
            if (done) {
                gone?.close()
                probeKey?.let { probes.remove(it) }
                if (empty) http.connectionPool.evictAll()
                return
            }
            if (System.currentTimeMillis() >= deadline) return
            try { Thread.sleep(250) } catch (e: InterruptedException) { return }
        }
    }

    /** Stops every window and closes idle upstream connections. */
    fun cancelAll() {
        val all = synchronized(windows) { windows.values.toList().also { windows.clear() } }
        all.forEach { it.close() }
        probes.clear()
        http.connectionPool.evictAll()
    }

    /** Open windows (tests). */
    internal fun windowCount() = synchronized(windows) { windows.size }

    /** Upstream connections pooled or in use (tests). */
    internal fun upstreamConnections() = http.connectionPool.connectionCount()

    /** Most chunk requests ever in flight at once in one window (tests). */
    internal fun peakWorkers() = peakWorkers.get()

    // ------------------------------------------------------------------ probe and plain requests

    private fun probeNow(url: String, headers: Map<String, String>, refresh: (() -> String)?): Probe? {
        var target = url
        for (attempt in 0..1) {
            val r = try { http.newCall(request(target, headers, 0, 0)).execute() } catch (e: IOException) { return null }
            r.use {
                if ((r.code == 401 || r.code == 403 || r.code == 410) && refresh != null && attempt == 0) {
                    target = try { refresh() } catch (e: Exception) { return null }
                } else {
                    val total = r.header("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: -1L
                    val type = r.header("Content-Type")
                    val final = r.request.url.toString()
                    // Custom headers (Authorization, Cookie …) never follow a redirect to another host: keep the original URL then.
                    val direct = if (headers.isEmpty() || sameHost(target, final)) final else target
                    return Probe(r.code == 206 && total >= minLength && !Accelerator.isPlaylistType(type), total, type, direct)
                }
            }
        }
        return null
    }

    private fun sameHost(a: String, b: String) = a.toHttpUrlOrNull()?.host.equals(b.toHttpUrlOrNull()?.host, ignoreCase = true)

    private fun request(url: String, headers: Map<String, String>, from: Long, to: Long): Request {
        val b = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept-Encoding", "identity")
        headers.forEach { (k, v) -> b.header(k, v) }
        return b.header("Range", "bytes=$from-$to").build()
    }

    /** Ends a response at once, without retries: the player hung up, or the server answered with a final error. */
    private class Abort(cause: IOException) : IOException(cause)

    private fun backoff(attempt: Int, retryAfterMs: Long): Long =
        if (retryAfterMs >= 0) minOf(retryAfterMs, 5000L) else minOf(4000L, retryBaseMs shl (attempt - 1).coerceIn(0, 6))

    private fun retryAfter(r: Response): Long = r.header("Retry-After")?.trim()?.toLongOrNull()?.times(1000) ?: -1L

    /** Where a window reads from: the resolved URL, renewed after an expired link. */
    private inner class Source(private val origin: String, resolved: String, val headers: Map<String, String>, private val refresh: (() -> String)?) {
        @Volatile var url: String = resolved
        private val renewLock = Any()

        /** New link after 401 / 403 / 410: the re-sign callback (AList), else the original address (redirects again). */
        fun renew(seenUrl: String) {
            synchronized(renewLock) {
                if (url != seenUrl) return      // another worker already renewed it
                url = try { refresh?.invoke() ?: origin } catch (t: Throwable) { origin }
            }
        }

        fun call(from: Long, to: Long): Call = http.newCall(request(url, headers, from, to))

        /**
         * Streams [from]..[to] to the player on one connection, resuming after network errors and 429 / 5xx with backoff.
         * Returns early (response cut short) once [alive] turns false.
         */
        fun stream(out: OutputStream, from: Long, to: Long, alive: () -> Boolean, onCall: (Call?) -> Unit) {
            var pos = from
            var attempt = 0
            var renewed = false
            val buf = ByteArray(64 * 1024)
            while (pos <= to) {
                if (!alive()) return
                val seen = url
                var wait = -1L
                var renewNow = false
                val before = pos
                try {
                    val c = call(pos, to)
                    onCall(c)
                    if (!alive()) { c.cancel(); return }
                    c.execute().use { r ->
                        when {
                            r.code == 206 || (r.code == 200 && pos == 0L) -> {
                                val input = r.body?.byteStream() ?: throw IOException("empty body")
                                while (pos <= to) {
                                    val n = input.read(buf, 0, minOf(buf.size.toLong(), to - pos + 1).toInt())
                                    if (n < 0) throw IOException("upstream ended early")
                                    try { out.write(buf, 0, n) } catch (e: IOException) { throw Abort(e) }
                                    pos += n
                                }
                            }
                            (r.code == 401 || r.code == 403 || r.code == 410) && !renewed -> { renewed = true; renew(seen); renewNow = true }
                            r.code == 429 || r.code == 408 || r.code >= 500 -> wait = retryAfter(r)
                            else -> throw Abort(IOException("HTTP ${r.code}"))
                        }
                    }
                } catch (e: Abort) {
                    throw e
                } catch (e: IOException) {
                    if (!alive()) return
                } finally {
                    onCall(null)
                }
                if (pos > to) return
                if (pos > before) attempt = 0
                if (renewNow) continue
                attempt++
                if (attempt > MAX_RETRIES) throw IOException("upstream keeps failing")
                try {
                    Thread.sleep(backoff(attempt, wait))
                } catch (e: InterruptedException) {
                    // Never end quietly short of [to]: the caller would carry on after a gap.
                    Thread.currentThread().interrupt()
                    throw java.io.InterruptedIOException("stopped")
                }
            }
        }
    }

    // ------------------------------------------------------------------ windows

    private fun windowFor(key: String, source: Source, length: Long, start: Long, end: Long, threads: Int): Pair<Window, Int> {
        val plan = Accelerator.plan(threads, memoryCap)
        val stale: Window?
        val w: Window
        synchronized(windows) {
            val existing = windows[key]
            if (existing != null && existing.plan == plan && existing.covers(start)) {
                existing.retarget(start, end)?.let { existing.enter(); return existing to it }
            }
            stale = existing
            w = Window(source, length, plan)
            windows[key] = w
            w.enter()          // counted under the same lock as release(), so it never frees a window being joined
        }
        stale?.close()        // a seek outside the window: drop the old one's requests
        return w to (w.retarget(start, end) ?: 0)
    }

    private class Chunk(val index: Long) {
        @Volatile var data: ByteArray? = null
        @Volatile var failed = false
        @Volatile var loading = true
        @Volatile var call: Call? = null
        var future: Future<*>? = null
    }

    private sealed interface Step {
        data object Stop : Step
        data object Lead : Step
        data object Single : Step
        data object Rest : Step
        class Data(val bytes: ByteArray) : Step
    }

    private inner class Window(private val source: Source, private val length: Long, val plan: Accelerator.Plan) {
        private val chunk = plan.chunkBytes.toLong()
        private val lock = ReentrantLock()
        private val changed = lock.newCondition()
        private val pool: ExecutorService = Executors.newFixedThreadPool(plan.parallel) { r -> Thread(r, "accel-worker").apply { isDaemon = true } }
        private val chunks = HashMap<Long, Chunk>()
        private val lastIndex = (length - 1) / chunk
        private var next = 0L
        private var last = 0L
        private var lead = -1L
        private var generation = 0
        private var failures = 0
        private val consumers = java.util.concurrent.atomic.AtomicInteger()
        @Volatile private var leadCall: Call? = null
        @Volatile private var closed = false

        /** No player request is being served from this window. Read under the windows lock. */
        fun idle() = consumers.get() == 0

        /** A player request joins this window (paired with the decrement at the end of [consume]). */
        fun enter() { consumers.incrementAndGet() }

        /** True when [offset] lies in the chunks this window is filling (a short seek reuses them). */
        fun covers(offset: Long): Boolean = lock.withLock {
            val i = offset / chunk
            !closed && i >= next && i < next + plan.windowChunks
        }

        /** Points the window at a new request; returns the consumer's generation token (null if closed meanwhile). */
        fun retarget(start: Long, end: Long): Int? {
            lock.withLock {
                if (closed) return null
                val first = start / chunk
                val lastWanted = minOf(lastIndex, end / chunk)
                chunks.keys.filter { it < first || it > lastWanted }.forEach { drop(it) }
                next = first
                last = lastWanted
                // Fast start: the request's own connection streams the first chunk unless a worker already has it.
                lead = if (chunks[first] == null) first else -1L
                generation++
                pump()
                changed.signalAll()
                return generation
            }
        }

        private fun drop(i: Long) {
            chunks.remove(i)?.let { c ->
                c.call?.cancel()
                c.future?.cancel(true)
            }
        }

        /** Dispatches workers for missing chunks while connections and the memory budget allow. Holds [lock]. */
        private fun pump() {
            if (closed || failures >= 2) return
            val limit = minOf(last, next + plan.windowChunks - 1)
            var loading = chunks.values.count { it.loading }
            var i = next
            while (i <= limit && loading < plan.parallel) {
                if (i != lead && !chunks.containsKey(i)) {
                    val c = Chunk(i)
                    chunks[i] = c
                    try {
                        c.future = pool.submit { work(c) }
                    } catch (e: RejectedExecutionException) {
                        chunks.remove(i)
                        return
                    }
                    loading++
                }
                i++
            }
            peakWorkers.accumulateAndGet(loading) { a, b -> maxOf(a, b) }
        }

        private fun wanted(c: Chunk) = lock.withLock { !closed && chunks[c.index] === c }

        private fun work(c: Chunk) {
            try {
                fetch(c)
            } catch (e: InterruptedException) {
                // dropped or closed: nobody waits for it
            } catch (t: Throwable) {
                fail(c)            // out of memory, bad renewed URL …: the consumer streams this chunk itself
            }
        }

        private fun fetch(c: Chunk) {
            val from = c.index * chunk
            val to = minOf(length, from + chunk) - 1
            var attempt = 0
            var renewed = false
            while (wanted(c)) {
                val seen = source.url
                var wait = -1L
                var renewNow = false
                try {
                    val call = source.call(from, to)
                    c.call = call
                    if (!wanted(c)) { call.cancel(); return }
                    call.execute().use { r ->
                        when {
                            r.code == 206 && startsAt(r, from) -> { deliver(c, readExactly(r, (to - from + 1).toInt())); return }
                            (r.code == 401 || r.code == 403 || r.code == 410) && !renewed -> { renewed = true; source.renew(seen); renewNow = true }
                            r.code == 429 || r.code == 408 || r.code >= 500 -> wait = retryAfter(r)
                            else -> { fail(c); return }      // 200 (range ignored), 404, 416 …
                        }
                    }
                } catch (e: IOException) {
                    if (!wanted(c)) return
                } finally {
                    c.call = null
                }
                if (renewNow) continue
                attempt++
                if (attempt > MAX_RETRIES) { fail(c); return }
                try { Thread.sleep(backoff(attempt, wait)) } catch (e: InterruptedException) { return }
            }
        }

        private fun startsAt(r: Response, from: Long): Boolean {
            val cr = r.header("Content-Range") ?: return true
            return cr.substringAfter("bytes", "").trim().substringBefore('-').trim().toLongOrNull() == from
        }

        private fun readExactly(r: Response, size: Int): ByteArray {
            val input = r.body?.byteStream() ?: throw IOException("empty body")
            val out = ByteArray(size)
            var read = 0
            while (read < size) {
                val n = input.read(out, read, size - read)
                if (n < 0) throw IOException("chunk ended early")
                read += n
            }
            return out
        }

        private fun deliver(c: Chunk, bytes: ByteArray) {
            lock.withLock {
                if (chunks[c.index] !== c) return
                c.data = bytes
                c.loading = false
                pump()
                changed.signalAll()
            }
        }

        private fun fail(c: Chunk) {
            lock.withLock {
                if (chunks[c.index] !== c) return
                c.failed = true
                c.loading = false
                failures++
                pump()
                changed.signalAll()
            }
        }

        private fun current(gen: Int) = lock.withLock { generation == gen && !closed }

        /** What the consumer does for chunk [i]: take it from the buffer once fetched, stream it itself, or stop. */
        private fun step(i: Long, gen: Int): Step {
            lock.lock()
            try {
                var waitedNs = 0L
                while (true) {
                    if (generation != gen || closed) return Step.Stop
                    if (failures >= 2) return Step.Rest
                    if (lead == i) return Step.Lead
                    val c = chunks[i] ?: return Step.Single
                    c.data?.let { return Step.Data(it) }
                    if (c.failed || waitedNs > stallMs * 1_000_000) {
                        drop(i)
                        return Step.Single
                    }
                    val t0 = System.nanoTime()
                    changed.await(250, TimeUnit.MILLISECONDS)
                    waitedNs += System.nanoTime() - t0
                }
            } finally {
                lock.unlock()
            }
        }

        /** Chunk [i] is with the player: free it and let the workers move on. */
        private fun advance(i: Long, gen: Int) {
            lock.withLock {
                if (generation != gen) return
                chunks.remove(i)
                if (lead == i) lead = -1L
                next = i + 1
                pump()
            }
        }

        /** Writes [start]..[end] to the player in order; returns when done, superseded by a newer request, or closed. */
        fun consume(out: OutputStream, start: Long, end: Long, gen: Int) {
            try {
                feed(out, start, end, gen)
            } finally {
                consumers.decrementAndGet()
            }
        }

        private fun feed(out: OutputStream, start: Long, end: Long, gen: Int) {
            var pos = start
            val alive = { current(gen) }
            val track: (Call?) -> Unit = { leadCall = it }
            while (pos <= end) {
                val i = pos / chunk
                val to = minOf(end, (i + 1) * chunk - 1, length - 1)
                when (val s = step(i, gen)) {
                    Step.Stop -> return
                    Step.Rest -> { source.stream(out, pos, end, alive, track); return }
                    Step.Lead, Step.Single -> source.stream(out, pos, to, alive, track)
                    is Step.Data -> try {
                        out.write(s.bytes, (pos - i * chunk).toInt(), (to - pos + 1).toInt())
                    } catch (e: IOException) {
                        throw Abort(e)
                    }
                }
                if (!current(gen)) return
                advance(i, gen)
                pos = to + 1
            }
        }

        fun close() {
            lock.withLock {
                if (closed) return
                closed = true
                chunks.keys.toList().forEach { drop(it) }
                changed.signalAll()
            }
            leadCall?.cancel()
            pool.shutdownNow()
        }
    }

    companion object {
        private const val MAX_RETRIES = 5

        /** (start, endInclusive) of a `bytes=a-b`, `bytes=a-` or `bytes=-n` header; the whole file without one; null if unsatisfiable. */
        fun parseRange(range: String?, length: Long): Pair<Long, Long>? {
            if (length <= 0) return null
            if (range == null) return 0L to length - 1
            val m = Regex("bytes=(\\d*)-(\\d*)").find(range) ?: return 0L to length - 1
            val a = m.groupValues[1]
            val b = m.groupValues[2]
            val (start, end) = when {
                a.isEmpty() && b.isNotEmpty() -> maxOf(0L, length - b.toLong()) to length - 1
                a.isNotEmpty() -> a.toLong() to (if (b.isNotEmpty()) minOf(length - 1, b.toLong()) else length - 1)
                else -> 0L to length - 1
            }
            return if (start >= length || start > end) null else start to end
        }
    }
}
