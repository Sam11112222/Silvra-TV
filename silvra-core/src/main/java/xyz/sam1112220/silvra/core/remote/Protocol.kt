package xyz.sam1112220.silvra.core.remote

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale

/** JSON-RPC error with its PROTOCOL.md §2.8 code. */
class RpcException(val code: Int, message: String) : Exception(message)

/** PROTOCOL.md §2 constants shared by the TV receiver and the phone client. */
object Rpc {
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603
    const val NOT_PAIRED = -32000
    const val PAIRING_FAILED = -32001
    const val NO_ACTIVE_PLAYER = -32002
    const val SOURCE_NOT_CONFIGURED = -32003
    const val UNSUPPORTED_URL = -32004
    const val APP_NOT_FOREGROUND = -32005
    const val FEATURE_DISABLED = -32006
    const val STREAM_FAILED = -32007
    const val BUSY = -32008
    const val RATE_LIMITED = -32009
    /** Input.SendText while no text field on the TV has focus. */
    const val NO_INPUT_FOCUSED = -32010
    /** Longest text Input.SendText accepts (API keys, URLs, passwords, a line of Chinese text). */
    const val MAX_SEND_TEXT = 4096

    /** Methods a phone may call without a pairing token. */
    val UNAUTHENTICATED = setOf("JSONRPC.Ping", "JSONRPC.Version", "Silvra.GetInfo", "Silvra.Pair", "Silvra.Auth")

    /** Kodi time object {hours, minutes, seconds, milliseconds}. */
    fun time(ms: Long): JSONObject {
        val v = ms.coerceAtLeast(0)
        return JSONObject().put("hours", v / 3_600_000).put("minutes", v / 60_000 % 60).put("seconds", v / 1000 % 60).put("milliseconds", v % 1000)
    }

    fun timeToMs(t: JSONObject): Long =
        ((t.optLong("hours") * 60 + t.optLong("minutes")) * 60 + t.optLong("seconds")) * 1000 + t.optLong("milliseconds")

    /** Target of Player.Seek: Kodi 18+ objects {time}/{percentage}/{seconds}/{step}, plus a bare number or step string. */
    fun seekTarget(value: Any?, position: Long, duration: Long): Long {
        fun clamp(v: Long) = if (v < 0) 0 else if (duration > 0) minOf(v, maxOf(0, duration - 1000)) else v
        fun step(s: String) = when (s) {
            "smallforward" -> clamp(position + 10_000); "smallbackward" -> clamp(position - 10_000)
            "bigforward" -> clamp(position + 60_000); "bigbackward" -> clamp(position - 60_000)
            else -> throw RpcException(INVALID_PARAMS, "Invalid seek step")
        }
        return when (value) {
            is Number -> clamp(Math.round(value.toDouble() / 100.0 * duration))
            is String -> step(value)
            is JSONObject -> when {
                value.optJSONObject("time") != null -> clamp(timeToMs(value.getJSONObject("time")))
                value.has("percentage") -> clamp(Math.round(value.optDouble("percentage", 0.0) / 100.0 * duration))
                value.has("seconds") -> clamp(position + value.optLong("seconds") * 1000)
                value.has("step") -> step(value.optString("step"))
                value.has("hours") || value.has("minutes") || value.has("milliseconds") -> clamp(timeToMs(value))
                else -> throw RpcException(INVALID_PARAMS, "Invalid seek value")
            }
            else -> throw RpcException(INVALID_PARAMS, "Invalid seek value")
        }
    }

    fun resolveIndex(to: Any?, current: Int, length: Int, what: String): Int {
        val t = when {
            to == "next" -> current + 1
            to == "previous" -> current - 1
            to is Number -> to.toInt()
            else -> throw RpcException(INVALID_PARAMS, "Invalid $what")
        }
        if (t < 0 || t >= length) throw RpcException(INVALID_PARAMS, "No such $what")
        return t
    }

    /** Decodes RFC 3986 percent escapes (UTF-8) of a phone-sent smb:// URL; '+' stays '+', stray '%' stays. */
    fun decodeSmbUrl(url: String): String {
        if (!url.contains('%')) return url
        val out = ByteArrayOutputStream()
        val b = StringBuilder()
        var i = 0
        fun flush() { if (out.size() > 0) { b.append(String(out.toByteArray(), Charsets.UTF_8)); out.reset() } }
        while (i < url.length) {
            val c = url[i]
            if (c == '%' && i + 2 < url.length && url[i + 1].isHex() && url[i + 2].isHex()) {
                out.write(url.substring(i + 1, i + 3).toInt(16)); i += 3; continue
            }
            flush(); b.append(c); i++
        }
        flush()
        return b.toString()
    }

    /** Percent-encodes the path of an smb:// URL for sending to a TV (PROTOCOL.md §2.6). */
    fun encodeSmbUrl(url: String): String {
        if (!url.startsWith("smb://", true)) return url
        val rest = url.substring(6)
        val host = rest.substringBefore('/')
        val path = rest.substringAfter('/', "")
        return "smb://$host/" + path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    }

    private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}

/** External subtitle of a phone queue item: a URL (http/https/smb) or inline text. */
data class RemoteSubtitle(val url: String?, val data: String?, val format: String?, val lang: String?, val label: String?, val isDefault: Boolean) {
    fun toJson(): JSONObject = JSONObject().apply {
        url?.let { put("url", if (it.startsWith("smb://", true)) Rpc.encodeSmbUrl(it) else it) }; data?.let { put("data", it) }; format?.let { put("format", it) }
        lang?.let { put("lang", it) }; label?.let { put("label", it) }; put("default", isDefault)
    }

    companion object {
        private const val MAX_INLINE = 1024 * 1024

        fun parse(s: JSONObject): RemoteSubtitle? {
            var url = s.optStr("url")
            val data = s.optStr("data")?.takeIf { it.length <= MAX_INLINE }
            if (url != null) {
                val l = url.lowercase(Locale.ROOT)
                if (!l.startsWith("http://") && !l.startsWith("https://") && !l.startsWith("smb://")) url = null
                else if (l.startsWith("smb://")) url = Rpc.decodeSmbUrl(url)
            }
            if (url == null && data == null) return null
            return RemoteSubtitle(url, data, s.optStr("format"), s.optStr("lang"), s.optStr("label"), s.optBoolean("default"))
        }
    }
}

/** One entry of a phone queue (PROTOCOL.md §2.6 Player.Open). */
data class RemoteItem(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val smbDomain: String? = null, val smbUser: String? = null, val smbPassword: String? = null,
    val title: String? = null, val episodeLabel: String? = null, val posterUrl: String? = null, val durationMs: Long = 0,
    val subtitles: List<RemoteSubtitle> = emptyList(),
) {
    /** Resume key: the URL without its query (sign tokens change). */
    fun positionKey() = "remote:" + url.substringBefore('?')
    fun fileName() = url.substringBefore('?').substringAfterLast('/')
    fun displayTitle(): String {
        val t = title ?: fileName()
        return if (episodeLabel.isNullOrEmpty()) t else "$t · $episodeLabel"
    }

    fun toJson(): JSONObject {
        val stream = JSONObject().put("url", if (url.startsWith("smb://", true)) Rpc.encodeSmbUrl(url) else url)
        if (headers.isNotEmpty()) stream.put("headers", JSONObject(headers))
        if (smbUser != null) stream.put("auth", JSONObject().put("domain", smbDomain ?: "").put("user", smbUser).put("password", smbPassword ?: ""))
        return JSONObject().put("stream", stream).apply {
            title?.let { put("title", it) }; episodeLabel?.let { put("episodeLabel", it) }; posterUrl?.let { put("posterUrl", it) }
            if (durationMs > 0) put("durationMs", durationMs)
            if (subtitles.isNotEmpty()) put("subtitles", JSONArray().apply { subtitles.forEach { put(it.toJson()) } })
        }
    }
}

/** A queue pushed with Player.Open. Memory only: pushed SMB credentials are never stored. */
class RemoteSession(val queue: List<RemoteItem>, @Volatile var position: Int, @Volatile var firstResume: Long,
                    val preferredAudioLanguage: String?, val subtitleOption: String) {
    fun item(): RemoteItem? = queue.getOrNull(position)

    /** Index of the subtitle the phone asked for ("default", "off" or a number), or -1. */
    fun requestedSubtitle(subs: List<RemoteSubtitle>): Int = when (subtitleOption) {
        "off" -> -1
        "default" -> subs.indexOfFirst { it.isDefault }
        else -> subtitleOption.toIntOrNull() ?: -1
    }

    companion object {
        const val RESUME_SAVED = -1L
        const val RESUME_START = -2L
        private const val MAX_QUEUE = 500

        fun parse(params: JSONObject?): RemoteSession {
            val item = params?.optJSONObject("item")
            val queue = item?.optJSONArray("queue")
            if (queue == null || queue.length() == 0) throw RpcException(Rpc.INVALID_PARAMS, "item.queue is required")
            if (queue.length() > MAX_QUEUE) throw RpcException(Rpc.INVALID_PARAMS, "Queue too long")
            val items = (0 until queue.length()).map { i ->
                parseItem(queue.optJSONObject(i) ?: throw RpcException(Rpc.INVALID_PARAMS, "Invalid queue entry $i"), i)
            }
            val position = item.optInt("position", 0)
            if (position !in items.indices) throw RpcException(Rpc.INVALID_PARAMS, "Invalid position")
            val opt = params.optJSONObject("options")
            var resume = RESUME_SAVED
            var subtitle = "default"
            var lang: String? = null
            if (opt != null) {
                when (val r = opt.opt("resume")) { false -> resume = RESUME_START; is Number -> resume = maxOf(0, r.toLong()) }
                lang = opt.optStr("preferredAudioLanguage")
                when (val s = opt.opt("subtitle")) { is Number -> subtitle = s.toInt().toString(); "off" -> subtitle = "off" }
            }
            return RemoteSession(items, position, resume, lang, subtitle)
        }

        private fun parseItem(q: JSONObject, i: Int): RemoteItem {
            val stream = q.optJSONObject("stream")
            val url = stream?.optStr("url") ?: throw RpcException(Rpc.INVALID_PARAMS, "queue[$i].stream.url is required")
            val headers = LinkedHashMap<String, String>()
            stream.optJSONObject("headers")?.let { h ->
                for (k in h.keys()) {
                    val v = h.opt(k) as? String ?: continue
                    // No line breaks: they would inject headers into the upstream request.
                    if (k.matches(Regex("[A-Za-z0-9-]{1,64}")) && !v.contains('\r') && !v.contains('\n')) headers[k] = v
                }
            }
            val auth = stream.optJSONObject("auth")
            val subs = q.optJSONArray("subtitles")
            return RemoteItem(
                url = if (url.startsWith("smb://", true)) Rpc.decodeSmbUrl(url) else url, headers = headers,
                smbDomain = auth?.optString("domain"), smbUser = auth?.optStr("user"), smbPassword = auth?.optString("password"),
                title = q.optStr("title"), episodeLabel = q.optStr("episodeLabel"), posterUrl = q.optStr("posterUrl"),
                durationMs = q.optLong("durationMs", 0),
                subtitles = if (subs == null) emptyList() else (0 until minOf(subs.length(), 32)).mapNotNull { subs.optJSONObject(it)?.let(RemoteSubtitle::parse) },
            )
        }
    }
}

fun JSONObject.optStr(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotEmpty() }
