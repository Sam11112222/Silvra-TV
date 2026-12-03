package xyz.sam1112220.silvra.core.net

import java.net.InetAddress

/**
 * Strict IPv4 / IPv6 literal parser. Unlike [InetAddress.getByName] it never falls back to a DNS lookup, so it is safe
 * for user input, imported candidate lists and the DNS override itself.
 */
object IpLiteral {

    /** Address bytes (4 or 16) of an IP literal, or null when [text] is not one. Accepts "[v6]" brackets. */
    fun parse(text: String): ByteArray? {
        var s = text.trim()
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length - 1)
        if (s.isEmpty()) return null
        return if (':' in s) parse6(s) else parse4(s)
    }

    fun isValid(text: String) = parse(text) != null

    /** Canonical text form ("104.16.1.2", "2606:4700::1"); null when not an IP literal. */
    fun normalize(text: String): String? = parse(text)?.let { InetAddress.getByAddress(it).hostAddress }

    fun parse4(s: String): ByteArray? {
        val parts = s.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            // No leading zeros: "010" means octal to some parsers and decimal to others.
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' } || (p.length > 1 && p[0] == '0')) return null
            val v = p.toInt()
            if (v > 255) return null
            out[i] = v.toByte()
        }
        return out
    }

    fun parse6(input: String): ByteArray? {
        if ('%' in input) return null                       // zone ids are meaningless for a remote server
        var s = input
        var tail: ByteArray? = null
        val lastColon = s.lastIndexOf(':')
        if (lastColon < 0) return null
        if ('.' in s.substring(lastColon + 1)) {            // ::ffff:1.2.3.4
            tail = parse4(s.substring(lastColon + 1)) ?: return null
            s = s.substring(0, lastColon + 1) + "0:0"
        }
        val dbl = s.indexOf("::")
        if (dbl >= 0 && dbl != s.lastIndexOf("::")) return null
        fun groups(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            return part.split(':').map { g ->
                if (g.isEmpty() || g.length > 4 || !g.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                g.toInt(16)
            }
        }
        val words: List<Int> = if (dbl >= 0) {
            val head = groups(s.substring(0, dbl)) ?: return null
            val rest = groups(s.substring(dbl + 2)) ?: return null
            if (head.size + rest.size > 7) return null
            head + List(8 - head.size - rest.size) { 0 } + rest
        } else {
            val g = groups(s) ?: return null
            if (g.size != 8) return null
            g
        }
        val out = ByteArray(16)
        words.forEachIndexed { i, w ->
            out[2 * i] = (w shr 8).toByte()
            out[2 * i + 1] = w.toByte()
        }
        tail?.copyInto(out, 12)
        return out
    }
}
