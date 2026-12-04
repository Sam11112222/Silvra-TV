package xyz.sam1112220.silvra.core.player

import android.util.Log
import jcifs.CIFSContext
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import okhttp3.OkHttpClient
import okhttp3.Request
import xyz.sam1112220.silvra.core.vfs.AListVfs
import xyz.sam1112220.silvra.core.vfs.Sources
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.util.LinkedList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tiny HTTP server with byte-range support that streams library files to a player: SMB files (no copy to the device),
 * AList files (its /d/ link resolved once and refreshed once on 401/403) and plain http(s) with extra headers.
 * Targets opened with a thread count use the 多线程下载加速 engine ([MultiRangeFetcher]): several connections per video.
 * Bound to 127.0.0.1 for the local players, or to the LAN by the phone app to hand SMB streams to a TV
 * (then only private-network clients are served).
 */
class StreamProxy(private val http: OkHttpClient, private val userAgent: String, lan: Boolean) {

    private class Target(val url: String, val headers: Map<String, String>, val smb: CIFSContext?, val accelThreads: Int = 0) {
        @Volatile var resolved: String? = null
    }

    private val server = ServerSocket(0, 32, if (lan) null else InetAddress.getByName("127.0.0.1"))
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "stream-proxy").apply { isDaemon = true } }
    private val tokens = ConcurrentHashMap<String, Target>()
    private val byUrl = ConcurrentHashMap<String, String>()
    private val lengths = ConcurrentHashMap<String, Long>()
    private val next = AtomicInteger(1)
    private val pushed = LinkedList<String>()
    private val lanOnly = lan
    private val accel by lazy { MultiRangeFetcher(http, userAgent) }

    val port: Int get() = server.localPort

    init {
        Thread({ acceptLoop() }, "stream-proxy-accept").apply { isDaemon = true }.start()
    }

    /**
     * URL that streams {@code url} (smb://, alist:// or http(s)://), optionally with headers / explicit SMB credentials.
     * [accelThreads] > 0 fetches it over that many connections ([probeAccel] must have said yes); [resolved] is an
     * already signed AList link.
     */
    fun urlFor(
        url: String, headers: Map<String, String> = emptyMap(), smb: CIFSContext? = null, host: String = "127.0.0.1",
        accelThreads: Int = 0, resolved: String? = null,
    ): String {
        val token = if (headers.isEmpty() && smb == null && accelThreads <= 0) {
            byUrl.getOrPut(url) { next.getAndIncrement().toString().also { tokens[it] = Target(url, headers, null) } }
        } else {
            next.getAndIncrement().toString().also { t ->
                tokens[t] = Target(url, headers, smb, accelThreads).also { it.resolved = resolved }
                synchronized(pushed) {
                    pushed.addLast(t)
                    while (pushed.size > 8) tokens.remove(pushed.removeFirst())
                }
            }
        }
        val name = url.substringBefore('?').substringAfterLast('/').ifEmpty { "video" }
        return "http://$host:$port/v/$token/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")
    }

    /**
     * 多线程下载加速 pre-check for [key] (the library URL) played from [direct]: true when the server answers ranges with a
     * length and the file is video-sized. Network I/O: call off the main thread.
     */
    fun probeAccel(key: String, direct: String, headers: Map<String, String>): Boolean = accel.probe(key, direct, headers)

    /**
     * The player of [localUrl] (an accelerated address from [urlFor]) closed or moved on: its download window is
     * cancelled and its buffer freed as soon as its connection is quiet. Returns at once.
     */
    fun stopAccel(localUrl: String) {
        val token = localUrl.substringAfter("/v/", "").substringBefore('/')
        if (token.isEmpty()) return
        val key = tokens[token]?.url
        try { pool.execute { accel.release(token, key) } } catch (e: java.util.concurrent.RejectedExecutionException) { }
    }

    fun close() {
        try { server.close() } catch (t: Throwable) { }
        try { accel.cancelAll() } catch (t: Throwable) { }
        pool.shutdownNow()
    }

    private fun acceptLoop() {
        while (!server.isClosed) {
            try {
                val s = server.accept()
                pool.execute { handle(s) }
            } catch (e: Exception) {
                if (!server.isClosed) Log.w(TAG, "accept failed: ${e.message}")
            }
        }
    }

    private fun handle(s: Socket) {
        try {
            if (lanOnly && !isLocal(s.inetAddress)) return
            s.soTimeout = 30000
            val input = BufferedInputStream(s.getInputStream())
            val request = readLine(input) ?: return
            var range: String? = null
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val c = line.indexOf(':')
                if (c > 0 && line.substring(0, c).trim().equals("range", true)) range = line.substring(c + 1).trim()
            }
            val parts = request.split(' ')
            val out = s.getOutputStream()
            if (parts.size < 2) return send(out, "400 Bad Request")
            val head = parts[0].equals("HEAD", true)
            val path = parts[1]
            val token = if (path.startsWith("/v/")) path.substring(3).substringBefore('/') else ""
            val target = tokens[token] ?: return send(out, "404 Not Found")
            if (target.url.startsWith("smb://", true)) serveSmb(out, target, range, head) else relay(out, token, target, range, head)
        } catch (e: SocketException) {
            // player closed the connection (seek or stop)
        } catch (t: Throwable) {
            Log.w(TAG, "stream error: ${t.message}")
        } finally {
            try { s.close() } catch (t: Throwable) { }
        }
    }

    private fun serveSmb(out: OutputStream, t: Target, range: String?, head: Boolean) {
        val length: Long
        val opener: (Long) -> InputStream
        if (t.smb != null) {
            val f = SmbFile(t.url, t.smb)
            length = lengths.getOrPut(t.url) { f.length() }
            opener = { off -> SmbRandomAccessFile(f, "r").let { raf -> raf.seek(off); rafStream(raf, f) } }
        } else {
            val vfs = Sources.forUrl(t.url)
            length = lengths.getOrPut(t.url) { vfs.length(t.url) }
            opener = { off -> vfs.open(t.url, off) }
        }
        var start = 0L
        var end = length - 1
        var partial = false
        range?.let { r ->
            RANGE.find(r)?.let { m ->
                val a = m.groupValues[1]; val b = m.groupValues[2]
                if (a.isEmpty() && b.isNotEmpty()) start = maxOf(0, length - b.toLong())
                else if (a.isNotEmpty()) { start = a.toLong(); if (b.isNotEmpty()) end = minOf(end, b.toLong()) }
                partial = true
            }
        }
        if (partial && length > 0 && (start >= length || start > end)) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$length\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val count = if (length <= 0) 0 else end - start + 1
        val h = StringBuilder(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            .append("Content-Type: ").append(contentType(t.url)).append("\r\nAccept-Ranges: bytes\r\nContent-Length: ").append(count).append("\r\n")
        if (partial) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(length).append("\r\n")
        out.write(h.append("Connection: close\r\n\r\n").toString().toByteArray())
        if (head || count == 0L) return out.flush()
        opener(start).use { input -> copy(input, out, count) }
        out.flush()
    }

    private fun relay(out: OutputStream, token: String, t: Target, range: String?, head: Boolean) {
        val alist = t.url.startsWith("alist://")
        if (alist && t.resolved == null) t.resolved = (Sources.forUrl(t.url) as AListVfs).playUrl(t.url)
        if (t.accelThreads > 0) {
            val refresh: (() -> String)? = if (!alist) null else {
                { (Sources.forUrl(t.url) as AListVfs).playUrl(t.url).also { t.resolved = it } }
            }
            val direct = if (alist) t.resolved!! else t.url
            if (accel.serve(out, token, t.url, direct, t.headers, range, head, contentType(t.url), t.accelThreads, refresh)) return
        }
        var r = http.newCall(request(if (alist) t.resolved!! else t.url, t, range)).execute()
        if (alist && (r.code == 401 || r.code == 403)) {
            r.close()
            t.resolved = (Sources.forUrl(t.url) as AListVfs).playUrl(t.url)
            r = http.newCall(request(t.resolved!!, t, range)).execute()
        }
        r.use { resp ->
            val status = when (resp.code) { 200 -> "200 OK"; 206 -> "206 Partial Content"; 416 -> "416 Range Not Satisfiable"; else -> null }
                ?: return send(out, if (resp.code == 404) "404 Not Found" else "502 Bad Gateway")
            var type = resp.header("Content-Type")
            if (type == null || type.startsWith("application/octet-stream") || type.startsWith("text/")) type = contentType(t.url)
            val h = StringBuilder("HTTP/1.1 ").append(status).append("\r\nContent-Type: ").append(type).append("\r\nAccept-Ranges: bytes\r\n")
            resp.header("Content-Length")?.let { h.append("Content-Length: ").append(it).append("\r\n") }
            resp.header("Content-Range")?.let { h.append("Content-Range: ").append(it).append("\r\n") }
            out.write(h.append("Connection: close\r\n\r\n").toString().toByteArray())
            if (head || resp.code == 416) return out.flush()
            resp.body?.byteStream()?.use { copy(it, out, Long.MAX_VALUE) }
            out.flush()
        }
    }

    private fun request(url: String, t: Target, range: String?): Request {
        val b = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept-Encoding", "identity")
        t.headers.forEach { (k, v) -> b.header(k, v) }
        range?.let { b.header("Range", it) }
        return b.build()
    }

    companion object {
        private const val TAG = "StreamProxy"
        private val RANGE = Regex("bytes=(\\d*)-(\\d*)")

        private fun rafStream(raf: SmbRandomAccessFile, f: SmbFile) = object : InputStream() {
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xFF }
            override fun read(b: ByteArray, off: Int, len: Int) = raf.read(b, off, len)
            override fun close() { try { raf.close() } finally { f.close() } }
        }

        private fun copy(input: InputStream, out: OutputStream, max: Long) {
            val buf = ByteArray(128 * 1024)
            var left = max
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                left -= n
            }
        }

        private fun send(out: OutputStream, status: String) {
            out.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
        }

        private fun readLine(input: InputStream): String? {
            val b = StringBuilder()
            var c: Int
            while (true) {
                c = input.read()
                if (c < 0 || c == '\n'.code) break
                if (c != '\r'.code) b.append(c.toChar())
                if (b.length > 8192) throw java.io.IOException("header too long")
            }
            return if (c < 0 && b.isEmpty()) null else b.toString()
        }

        fun isLocal(a: InetAddress): Boolean = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
            (a.address.size == 16 && (a.address[0].toInt() and 0xFE) == 0xFC)

        fun contentType(name: String): String = when (name.substringBefore('?').substringAfterLast('.').lowercase()) {
            "mkv" -> "video/x-matroska"; "mp4", "m4v" -> "video/mp4"; "avi" -> "video/x-msvideo"
            "ts", "m2ts", "mts" -> "video/mp2t"; "mov" -> "video/quicktime"; "webm" -> "video/webm"; "wmv" -> "video/x-ms-wmv"
            "flv" -> "video/x-flv"; "mpg", "mpeg", "vob", "m2v" -> "video/mpeg"; "3gp" -> "video/3gpp"
            "rmvb", "rm" -> "application/vnd.rn-realmedia-vbr"; "srt" -> "application/x-subrip"; "ass", "ssa" -> "text/x-ssa"
            "vtt" -> "text/vtt"; else -> "application/octet-stream"
        }
    }
}
