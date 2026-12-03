package xyz.sam1112220.silvra.core.net

import java.net.InetAddress
import kotlin.random.Random

/** Cloudflare anycast address space, its proxy ports, and the parser for user / imported candidate lists. */
object CloudflareRanges {

    /** Cloudflare's published IPv4 ranges (https://www.cloudflare.com/ips-v4). */
    val IPV4 = listOf(
        "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18",
        "108.162.192.0/18", "190.93.240.0/20", "188.114.96.0/20", "197.234.240.0/22", "198.41.128.0/17",
        "162.158.0.0/15", "104.16.0.0/13", "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22",
    )

    /** Ports Cloudflare proxies for every orange-cloud hostname. */
    val HTTPS_PORTS = listOf(443, 2053, 2083, 2087, 2096, 8443)
    val HTTP_PORTS = listOf(80, 8080, 8880, 2052, 2082, 2086, 2095)

    /** IPv4 CIDR block. [base] is the network address as an unsigned 32-bit value. */
    data class Cidr(val base: Long, val prefix: Int) {
        val size: Long get() = 1L shl (32 - prefix)
        /** Number of /24 blocks (1 for anything smaller than a /24). */
        val blocks: Long get() = if (prefix <= 24) 1L shl (24 - prefix) else 1L
        operator fun contains(ip: Long) = ip >= base && ip < base + size
    }

    fun parseCidr(text: String): Cidr? {
        val slash = text.indexOf('/')
        if (slash <= 0) return null
        val bytes = IpLiteral.parse4(text.substring(0, slash)) ?: return null
        val prefix = text.substring(slash + 1).toIntOrNull() ?: return null
        if (prefix !in 8..32) return null
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        return Cidr(toLong(bytes) and mask, prefix)
    }

    val builtIn: List<Cidr> by lazy { IPV4.mapNotNull(::parseCidr) }

    fun toLong(b: ByteArray): Long = ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or
        ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)

    fun toText(v: Long): String = "${(v shr 24) and 0xFF}.${(v shr 16) and 0xFF}.${(v shr 8) and 0xFF}.${v and 0xFF}"

    /** Whether an IPv4 literal lies in Cloudflare's published ranges (informational only). */
    fun isCloudflare(ip: String): Boolean {
        val b = IpLiteral.parse(ip) ?: return false
        if (b.size != 4) return false
        val v = toLong(b)
        return builtIn.any { v in it }
    }

    /** Candidates found in free text: single IPs (v4 / v6) and IPv4 ranges. */
    data class Parsed(val ips: List<String>, val cidrs: List<Cidr>, val ignored: Int)

    /**
     * Reads IPs and CIDR ranges from any text: one per line, comma / space separated, "ip:port", "[v6]:port",
     * or a CSV result file from other speed-test tools (the IP column is picked up, everything else ignored).
     */
    fun parseList(text: String, maxIps: Int = 4096, maxCidrs: Int = 1024): Parsed {
        val ips = LinkedHashSet<String>()
        val cidrs = LinkedHashSet<Cidr>()
        var ignored = 0
        val tokens = text.lineSequence().map { it.substringBefore('#') }.flatMap { it.split(Regex("[\\s,;|\"'\\t]+")) }
        for (raw in tokens) {
            var t = raw.trim()
            if (t.isEmpty()) continue
            when {
                '/' in t -> {
                    val c = parseCidr(t)
                    if (c != null) { if (cidrs.size < maxCidrs) cidrs += c } else ignored++
                }
                t.startsWith("[") && "]" in t -> {                       // [v6] or [v6]:port
                    val v6 = IpLiteral.normalize(t.substring(0, t.indexOf(']') + 1))
                    if (v6 != null) { if (ips.size < maxIps) ips += v6 } else ignored++
                }
                else -> {
                    // "1.2.3.4:443" → drop the port; a bare IPv6 literal keeps its colons.
                    if (t.count { it == ':' } == 1 && '.' in t) t = t.substringBefore(':')
                    val ip = IpLiteral.normalize(t)
                    if (ip != null) { if (ips.size < maxIps) ips += ip } else ignored++
                }
            }
        }
        return Parsed(ips.toList(), cidrs.toList(), ignored)
    }

    /**
     * Up to [n] random addresses spread over distinct /24 blocks of [cidrs] (one host per block, never .0 or .255),
     * so a sample covers many Cloudflare points of presence rather than one subnet.
     */
    fun sample(cidrs: List<Cidr>, n: Int, random: Random = Random.Default): List<String> {
        if (cidrs.isEmpty() || n <= 0) return emptyList()
        val list = cidrs.distinct()
        val cumulative = LongArray(list.size)
        var total = 0L
        list.forEachIndexed { i, c -> total += c.blocks; cumulative[i] = total }
        val picks = LinkedHashSet<Long>()
        if (n >= total) {
            for (i in 0 until total) picks += i
        } else {
            var guard = 0
            while (picks.size < n && guard++ < n * 20) picks += random.nextLong(total)
        }
        val out = LinkedHashSet<String>()
        for (index in picks) {
            var k = cumulative.binarySearch(index + 1)
            if (k < 0) k = -k - 1
            val c = list[k]
            val block = index - (if (k == 0) 0L else cumulative[k - 1])
            val addr = if (c.prefix <= 24) c.base + block * 256 + random.nextLong(1, 255)
            else if (c.size > 2) c.base + random.nextLong(1, c.size - 1) else c.base
            out += toText(addr)
        }
        return out.toList()
    }

    /** InetAddress for a literal, without DNS. */
    fun address(ip: String): InetAddress? = IpLiteral.parse(ip)?.let { InetAddress.getByAddress(it) }
}
