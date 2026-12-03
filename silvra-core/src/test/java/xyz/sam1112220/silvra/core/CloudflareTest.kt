package xyz.sam1112220.silvra.core

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.sam1112220.silvra.core.model.SourceConfig
import xyz.sam1112220.silvra.core.net.CloudflareIp
import xyz.sam1112220.silvra.core.net.CloudflarePreferredDns
import xyz.sam1112220.silvra.core.net.CloudflareRanges
import xyz.sam1112220.silvra.core.net.CloudflareScanner
import xyz.sam1112220.silvra.core.net.IpLiteral
import xyz.sam1112220.silvra.core.net.PreferredRouting
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.random.Random

class CloudflareTest {

    @Test fun parsesIpLiteralsWithoutDns() {
        assertArrayEquals(byteArrayOf(104, 16, 1, 2), IpLiteral.parse("104.16.1.2"))
        assertNull(IpLiteral.parse("256.1.1.1"))
        assertNull(IpLiteral.parse("01.2.3.4"))
        assertNull(IpLiteral.parse("1.2.3"))
        assertNull(IpLiteral.parse("alist.example.com"))
        assertNull(IpLiteral.parse("1::2::3"))
        assertNull(IpLiteral.parse("fe80::1%wlan0"))
        val v6 = IpLiteral.parse("2606:4700::1111")!!
        assertEquals(16, v6.size)
        assertEquals(0x26.toByte(), v6[0]); assertEquals(0x47.toByte(), v6[2]); assertEquals(0x11.toByte(), v6[14]); assertEquals(0x11.toByte(), v6[15])
        val mapped = IpLiteral.parse("[::ffff:1.2.3.4]")!!
        assertEquals(0xFF.toByte(), mapped[10]); assertEquals(4.toByte(), mapped[15])
        assertEquals(1.toByte(), IpLiteral.parse("::1")!![15])
    }

    @Test fun parsesCandidateLists() {
        val p = CloudflareRanges.parseList("# mine\n104.16.0.0/13\n1.1.1.1:443, [2606:4700::1]:8443 hello 300.1.1.1\n1.1.1.1")
        assertEquals(2, p.ips.size)
        assertEquals("1.1.1.1", p.ips[0])
        assertEquals(1, p.cidrs.size)
        assertEquals(13, p.cidrs[0].prefix)
        assertEquals(2, p.ignored)
    }

    @Test fun samplesDistinctCloudflareAddresses() {
        val s = CloudflareRanges.sample(CloudflareRanges.builtIn, 200, Random(7))
        assertEquals(200, s.size)
        assertEquals(200, s.toSet().size)
        for (ip in s) {
            assertTrue(ip, CloudflareRanges.isCloudflare(ip))
            val last = ip.substringAfterLast('.').toInt()
            assertTrue(ip, last in 1..254)
        }
        val small = CloudflareRanges.sample(listOf(CloudflareRanges.parseCidr("198.51.100.0/30")!!), 10, Random(1))
        assertEquals(1, small.size)
        assertTrue(small[0].startsWith("198.51.100."))
    }

    @Test fun dnsRoutesOnlyMarkedHostsAndKeepsTheHostname() {
        val fallback = object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByAddress(hostname, byteArrayOf(10, 0, 0, 9)))
        }
        val routing = PreferredRouting(listOf("alist.example.com"), byteArrayOf(104, 16, 1, 2))
        val dns = CloudflarePreferredDns({ routing }, fallback)
        val a = dns.lookup("ALIST.example.com").single()
        assertEquals("ALIST.example.com", a.hostName)                 // SNI / Host stay on the domain
        assertArrayEquals(byteArrayOf(104, 16, 1, 2), a.address)
        assertArrayEquals(byteArrayOf(10, 0, 0, 9), dns.lookup("cdn.drive.example.net").single().address)   // 302 target
        val off = CloudflarePreferredDns({ PreferredRouting(listOf("alist.example.com"), null) }, fallback)
        assertArrayEquals(byteArrayOf(10, 0, 0, 9), off.lookup("alist.example.com").single().address)
        assertFalse(PreferredRouting.NONE.active)
    }

    @Test fun sourceFlagIsBackwardCompatible() {
        val legacy = SourceConfig.fromJson(JSONObject("{\"id\":\"a\",\"type\":\"ALIST\",\"name\":\"n\",\"url\":\"https://alist.example.com\"}"))!!
        assertFalse(legacy.isCloudflareProxied)
        val s = legacy.copy(isCloudflareProxied = true)
        assertTrue(SourceConfig.fromJson(s.toJson())!!.isCloudflareProxied)
        assertTrue(s.normalized().isCloudflareProxied)
        assertEquals(CloudflareIp.Server("alist.example.com", 8443, true), CloudflareIp.serverOf(s.copy(url = "https://alist.example.com:8443/")))
        assertEquals(CloudflareIp.Server("alist.example.com", 80, false), CloudflareIp.serverOf(s.copy(url = "alist.example.com")))
        assertNull(CloudflareIp.serverOf(s.copy(url = "http://192.168.1.2:5244")))
    }

    @Test fun ranksByLossThenSpeedThenLatency() {
        fun r(ip: String, recv: Int, tcp: Int, speed: Int = -1) = CloudflareScanner.Result(ip, 3, recv, tcp, 0, speed)
        val ranked = CloudflareScanner.rank(listOf(r("a", 2, 10), r("b", 3, 80), r("c", 3, 40), r("d", 3, 90, speed = 5000), r("e", 3, 20, speed = 0)))
        assertEquals(listOf("d", "c", "b", "e", "a"), ranked.map { it.ip })
    }

    @Test fun resultsSurviveJson() {
        val list = listOf(CloudflareScanner.Result("104.16.1.2", 3, 3, 30, 60, 4096, true), CloudflareScanner.Result("172.64.0.9", 3, 2, 50, 0))
        assertEquals(list, CloudflareIp.resultsFromJson(CloudflareIp.resultsToJson(list)))
    }

    @Test fun scansRealSocketsAndCancelsQuickly() = runBlocking {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val accept = Thread { try { while (true) server.accept().close() } catch (t: Throwable) { } }.apply { isDaemon = true; start() }
        try {
            val scanner = CloudflareScanner(OkHttpClient(), "test")
            val cfg = CloudflareScanner.Config(listOf("127.0.0.1", "127.0.0.2"), listOf(CloudflareScanner.Port(server.localPort, false)),
                sni = "example.com", strictCert = false, parallelism = 4)
            val results = scanner.run(cfg) { }
            val local = results.firstOrNull { it.ip == "127.0.0.1" }
            assertNotNull(local)
            assertEquals(0, local!!.lossPercent)

            // A connect that would hang for 5 s must end as soon as the scan is cancelled.
            val slow = CloudflareScanner.Config(listOf("10.255.255.1", "192.0.2.1"), listOf(CloudflareScanner.Port(443, false)),
                sni = "example.com", strictCert = false, connectTimeoutMs = 5000, parallelism = 2)
            val job = launch { CloudflareScanner(OkHttpClient(), "test").run(slow) { } }
            delay(200)
            val t0 = System.nanoTime()
            job.cancelAndJoin()
            assertTrue("cancel took too long", (System.nanoTime() - t0) / 1_000_000 < 1500)
        } finally {
            server.close()
            accept.interrupt()
        }
    }
}
