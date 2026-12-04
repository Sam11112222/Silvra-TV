package xyz.sam1112220.silvra.core.player

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class AcceleratorTest {

    private val mb = 1 shl 20
    private val data = ByteArray(9 * mb + 123_457) { i -> ((i * 31) xor (i ushr 9)).toByte() }
    private val servers = mutableListOf<RangeServer>()
    private val client = OkHttpClient()

    @After fun tearDown() = servers.forEach { it.close() }

    private fun server(ranges: Boolean = true, delayMs: Long = 0, failFirst: Map<Long, Int> = emptyMap()) =
        RangeServer(data, ranges, delayMs, failFirst).also { servers += it }

    private fun fetcher(cap: Long = 64L * mb) = MultiRangeFetcher(client, "SilvraTest", memoryCap = cap, retryBaseMs = 5)

    /** Runs one player request through the fetcher; returns (status line + headers, body). */
    private fun play(f: MultiRangeFetcher, s: RangeServer, threads: Int, range: String? = null, head: Boolean = false, out: OutputStream = ByteArrayOutputStream()): Pair<String, ByteArray> {
        assertTrue(f.serve(out, s.url, s.url, s.url, emptyMap(), range, head, "video/x-matroska", threads))
        val bytes = (if (out is Recorder) out.buf else out as ByteArrayOutputStream).toByteArray()
        val split = (0 until bytes.size - 3).first { bytes[it] == '\r'.code.toByte() && bytes[it + 1] == '\n'.code.toByte() && bytes[it + 2] == '\r'.code.toByte() && bytes[it + 3] == '\n'.code.toByte() }
        return String(bytes, 0, split, Charsets.ISO_8859_1) to bytes.copyOfRange(split + 4, bytes.size)
    }

    @Test fun deliversTheExactBytesForAnyThreadCount() {
        for (threads in listOf(1, 4, 16, 32)) {
            val s = server()
            val f = fetcher()
            assertTrue(f.probe(s.url, s.url, emptyMap()))
            val (head, body) = play(f, s, threads)
            assertTrue(head, head.startsWith("HTTP/1.1 200"))
            assertTrue(head.contains("Content-Length: ${data.size}"))
            assertArrayEquals("threads=$threads", data, body)
            val from = 3 * mb + 777
            val (h2, tail) = play(f, s, threads, "bytes=$from-")
            assertTrue(h2.startsWith("HTTP/1.1 206"))
            assertTrue(h2.contains("Content-Range: bytes $from-${data.size - 1}/${data.size}"))
            assertArrayEquals("threads=$threads from=$from", data.copyOfRange(from, data.size), tail)
            f.cancelAll()
        }
    }

    @Test fun reallyUsesParallelConnectionsWithinTheThreadLimit() {
        val s = server(delayMs = 40)
        val f = fetcher()
        val (_, body) = play(f, s, 4)
        assertArrayEquals(data, body)
        assertEquals(4, f.peakWorkers())
        // Server side: the lead connection plus workers overlap (a finished socket may still be counted for a moment).
        assertTrue("peak ${s.peak.get()}", s.peak.get() in 3..7)
        f.cancelAll()
    }

    @Test fun memoryCapLimitsTheWindow() {
        val plan = Accelerator.plan(16, 8L * mb)
        assertEquals(4, plan.windowChunks)
        assertEquals(4, plan.parallel)
        val s = server(delayMs = 30)
        val f = fetcher(cap = 8L * mb)
        val (_, body) = play(f, s, 16)
        assertArrayEquals(data, body)
        assertTrue("16 threads under an 8 MB cap run 4 chunk requests at most, saw ${f.peakWorkers()}", f.peakWorkers() in 1..4)
        f.cancelAll()
    }

    @Test fun smallReadsPassThroughAsOneRequest() {
        val s = server()
        val f = fetcher()
        assertTrue(f.probe(s.url, s.url, emptyMap()))
        val before = s.requests.get()
        val (head, body) = play(f, s, 8, "bytes=-65536")
        assertTrue(head.startsWith("HTTP/1.1 206"))
        assertArrayEquals(data.copyOfRange(data.size - 65536, data.size), body)
        assertEquals(1, s.requests.get() - before)
        assertEquals(0, f.windowCount())
    }

    @Test fun headAndUnsatisfiableRanges() {
        val s = server()
        val f = fetcher()
        val (head, body) = play(f, s, 4, "bytes=0-", head = true)
        assertTrue(head.contains("Content-Length: ${data.size}"))
        assertEquals(0, body.size)
        val (bad, _) = play(f, s, 4, "bytes=${data.size}-")
        assertTrue(bad.startsWith("HTTP/1.1 416"))
    }

    @Test fun serversWithoutRangesAreLeftToTheDirectPath() {
        val s = server(ranges = false)
        val f = fetcher()
        assertFalse(f.probe(s.url, s.url, emptyMap()))
        assertFalse(f.serve(ByteArrayOutputStream(), s.url, s.url, s.url, emptyMap(), null, false, "video/mp4", 8))
        assertFalse("off means no proxying", fetcher().serve(ByteArrayOutputStream(), s.url, s.url, s.url, emptyMap(), null, false, "video/mp4", 0))
    }

    @Test fun busyAnswersAreRetriedWithBackoff() {
        val s = server(failFirst = mapOf(2L * 2 * mb to 2, 3L * 2 * mb to 1))
        val f = fetcher()
        val (_, body) = play(f, s, 4)
        assertArrayEquals(data, body)
        assertTrue(s.busy.get() >= 3)
    }

    @Test fun chunksThatKeepFailingFallBackToOneStream() {
        // Chunks 1 and 2 fail all six worker attempts; the player's own connection then fetches them (and the rest).
        val s = server(failFirst = mapOf(1L * 2 * mb to 6, 2L * 2 * mb to 6))
        val f = fetcher()
        val (_, body) = play(f, s, 4)
        assertArrayEquals(data, body)
    }

    @Test fun seeksReuseOrRestartTheWindowAndCancelFreesIt() {
        val s = server(delayMs = 5)
        val f = fetcher(cap = 8L * mb)          // 8 threads under 8 MB: a window of four 2 MB chunks
        val hungUp = Recorder(limit = 1 * mb)
        try {
            play(f, s, 8, "bytes=0-", out = hungUp)
            fail("the player hung up")
        } catch (e: IOException) {
            // expected: the first response is cut short, like a player that seeks away
        }
        assertEquals(1, f.windowCount())
        // A short seek forward stays inside the window and reuses the chunks already fetched.
        val near = 3 * mb + 11
        val before = s.requests.get()
        val (_, mid) = play(f, s, 8, "bytes=$near-${5 * mb}")
        assertArrayEquals(data.copyOfRange(near, 5 * mb + 1), mid)
        assertTrue("reused chunks, requests ${s.requests.get() - before}", s.requests.get() - before <= 2)
        // A seek far ahead (outside the window) starts a new one.
        val from = 8 * mb + 5
        val (_, tail) = play(f, s, 8, "bytes=$from-")
        assertArrayEquals(data.copyOfRange(from, data.size), tail)
        assertEquals(1, f.windowCount())
        f.cancel(s.url)
        assertEquals(0, f.windowCount())
        val deadline = System.currentTimeMillis() + 3000
        while (f.upstreamConnections() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals("no upstream sockets left open", 0, f.upstreamConnections())
    }

    @Test fun releaseWaitsUntilThePlayersConnectionIsQuiet() {
        val s = server(delayMs = 5)
        val f = fetcher()
        val hangUp = java.util.concurrent.CountDownLatch(1)
        // Takes the response header, then stalls on the body like a paused player until it hangs up.
        val stuck = object : OutputStream() {
            var headerDone = false
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (!headerDone) { headerDone = true; return }
                hangUp.await()
                throw SocketException("Broken pipe")
            }
        }
        val player = thread { try { f.serve(stuck, "token-1", s.url, s.url, emptyMap(), "bytes=0-", false, "video/mp4", 8) } catch (e: IOException) { } }
        Thread.sleep(200)
        // A busy stream is not torn down by a quick release (it would belong to a new player on the same address).
        f.release("token-1", s.url, waitMs = 300)
        assertEquals(1, f.windowCount())
        // The proper release waits for the player's socket to close, then frees everything.
        val releaser = thread { f.release("token-1", s.url, waitMs = 10_000) }
        Thread.sleep(300)
        assertEquals(1, f.windowCount())
        hangUp.countDown()
        player.join(5000)
        releaser.join(5000)
        assertEquals(0, f.windowCount())
    }

    @Test fun parsesRanges() {
        assertEquals(0L to 99L, MultiRangeFetcher.parseRange(null, 100))
        assertEquals(10L to 99L, MultiRangeFetcher.parseRange("bytes=10-", 100))
        assertEquals(10L to 20L, MultiRangeFetcher.parseRange("bytes=10-20", 100))
        assertEquals(90L to 99L, MultiRangeFetcher.parseRange("bytes=-10", 100))
        assertEquals(50L to 99L, MultiRangeFetcher.parseRange("bytes=50-1000", 100))
        assertNull(MultiRangeFetcher.parseRange("bytes=100-", 100))
        assertNull(MultiRangeFetcher.parseRange("bytes=20-10", 100))
    }

    @Test fun threadCountMapsToChunksWindowAndMemory() {
        assertEquals(Accelerator.Plan(2 * mb, 4, 2), Accelerator.plan(2, 64L * mb))
        assertEquals(Accelerator.Plan(2 * mb, 8, 4), Accelerator.plan(4, 64L * mb))
        assertEquals(Accelerator.Plan(2 * mb, 16, 8), Accelerator.plan(8, 64L * mb))
        assertEquals(Accelerator.Plan(2 * mb, 24, 12), Accelerator.plan(12, 64L * mb))
        assertEquals(Accelerator.Plan(2 * mb, 32, 16), Accelerator.plan(16, 64L * mb))
        assertEquals(Accelerator.Plan(1 * mb, 64, 32), Accelerator.plan(32, 64L * mb))
        assertEquals(Accelerator.Plan(1 * mb, 64, 64), Accelerator.plan(64, 64L * mb))
        assertEquals(Accelerator.Plan(2 * mb, 16, 16), Accelerator.plan(16, 32L * mb))
        assertEquals(Accelerator.Plan(1 * mb, 32, 32), Accelerator.plan(64, 32L * mb))
        assertTrue(Accelerator.plan(64, 64L * mb).windowBytes <= 64L * mb)
        assertEquals(32L * mb, Accelerator.memoryCap(96L * mb))
        assertEquals(48L * mb, Accelerator.memoryCap(192L * mb))
        assertEquals(64L * mb, Accelerator.memoryCap(512L * mb))
    }

    @Test fun onlyHttpLinksAreEligible() {
        assertTrue(Accelerator.eligible("https://cdn.example.com/movies/a.mkv?sign=1"))
        assertTrue(Accelerator.eligible("http://8.8.8.8/a.mp4"))
        assertTrue("AList on the LAN redirects to the cloud", Accelerator.eligible("http://192.168.1.5:5244/d/a.mp4"))
        assertFalse(Accelerator.eligible("http://127.0.0.1:8080/v/1/a.mkv"))
        assertFalse(Accelerator.eligible("http://localhost:8080/a.mkv"))
        assertFalse("the phone's SMB relay", Accelerator.eligible("http://192.168.1.20:38123/v/3/a.mkv"))
        assertFalse(Accelerator.eligible("https://cdn.example.com/live/index.m3u8"))
        assertFalse(Accelerator.eligible("https://cdn.example.com/dash/stream.mpd"))
        assertFalse(Accelerator.eligible("smb://nas/share/a.mkv"))
        assertFalse(Accelerator.eligible("file:///sdcard/a.mp4"))
    }

    /** Player socket that hangs up after [limit] bytes. */
    private class Recorder(private val limit: Int) : OutputStream() {
        val buf = ByteArrayOutputStream()
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (buf.size() + len > limit) throw SocketException("Broken pipe")
            buf.write(b, off, len)
        }
    }

    /** Minimal HTTP/1.1 file server: byte ranges, optional latency and scripted 503s per range start. */
    private class RangeServer(
        private val data: ByteArray, private val ranges: Boolean, private val delayMs: Long, private val failFirst: Map<Long, Int>,
    ) : Closeable {
        private val server = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        private val failures = ConcurrentHashMap<Long, AtomicInteger>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val requests = AtomicInteger()
        val busy = AtomicInteger()
        val url = "http://127.0.0.1:${server.localPort}/movie.mkv"

        init {
            thread(isDaemon = true, name = "range-server") {
                while (!server.isClosed) {
                    val s = try { server.accept() } catch (e: IOException) { break }
                    thread(isDaemon = true) { handle(s) }
                }
            }
        }

        private fun handle(s: Socket) {
            s.use {
                try {
                    val input = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    input.readLine() ?: return
                    var range: String? = null
                    while (true) {
                        val l = input.readLine() ?: break
                        if (l.isEmpty()) break
                        if (l.lowercase().startsWith("range:")) range = l.substring(6).trim()
                    }
                    requests.incrementAndGet()
                    val now = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, now) }
                    try {
                        respond(s.getOutputStream(), range)
                    } finally {
                        active.decrementAndGet()
                    }
                } catch (e: IOException) {
                    // client cancelled
                }
            }
        }

        private fun respond(out: OutputStream, range: String?) {
            if (delayMs > 0) Thread.sleep(delayMs)
            if (!ranges || range == null) {
                out.write("HTTP/1.1 200 OK\r\nContent-Type: video/x-matroska\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(data)
                return
            }
            val (a, b) = MultiRangeFetcher.parseRange(range, data.size.toLong()) ?: run {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val limit = failFirst[a]
            if (limit != null && failures.getOrPut(a) { AtomicInteger() }.incrementAndGet() <= limit) {
                busy.incrementAndGet()
                out.write("HTTP/1.1 503 Service Unavailable\r\nRetry-After: 0\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            out.write(("HTTP/1.1 206 Partial Content\r\nContent-Type: video/x-matroska\r\nAccept-Ranges: bytes\r\n" +
                "Content-Range: bytes $a-$b/${data.size}\r\nContent-Length: ${b - a + 1}\r\nConnection: close\r\n\r\n").toByteArray())
            out.write(data, a.toInt(), (b - a + 1).toInt())
        }

        override fun close() = server.close()
    }
}
