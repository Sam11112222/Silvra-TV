package xyz.sam1112220.silvra.core.vfs

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Locale

/**
 * AList v3 / OpenList HTTP API. Read calls (login, list, get, search, /d/ download) are used by every app; the generic
 * [post] is what the phone app's file operations build on. The TV apps never call a write endpoint.
 * Cloud drives (123Pan …) are only ever reached through this server.
 */
class AListClient(private val http: OkHttpClient, base: String, private val user: String, private val password: String,
                  private val userAgent: String) {

    data class Item(val name: String, val dir: Boolean, val size: Long, val modified: Long, val sign: String)

    val base: String = base.trimEnd('/')

    @Volatile private var token: String? = null

    fun list(path: String): List<Item> {
        val out = ArrayList<Item>()
        var page = 1
        var perPage = 0                                  // 0 = everything; some servers still page large folders
        while (true) {
            val data = post("/api/fs/list", JSONObject().put("path", path).put("password", "").put("page", page).put("per_page", perPage).put("refresh", false))
            val content = data?.optJSONArray("content") ?: break   // empty folder: AList sends null
            out += items(content)
            val total = data.optInt("total", out.size)
            if (content.length() == 0 || out.size >= total || page >= 200) break
            if (perPage == 0) perPage = content.length()
            page++
        }
        return out
    }

    private fun items(content: JSONArray): List<Item> {
        return (0 until content.length()).mapNotNull { i ->
            val o = content.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name")
            if (name.isEmpty() || name.contains('/')) null
            else Item(name, o.optBoolean("is_dir"), o.optLong("size"), parseTime(o.optString("modified")), o.optString("sign"))
        }
    }

    fun get(path: String): Item {
        val d = post("/api/fs/get", JSONObject().put("path", path).put("password", ""))
            ?: throw AListException(AListException.Kind.BAD_RESPONSE, 0, "empty response")
        return Item(d.optString("name"), d.optBoolean("is_dir"), d.optLong("size"), parseTime(d.optString("modified")), d.optString("sign"))
    }

    /** Server-side search (only when the AList search index is enabled); returns full paths. */
    fun search(parent: String, keywords: String, max: Int = 100): List<Pair<String, Item>> {
        val d = post("/api/fs/search", JSONObject().put("parent", parent).put("keywords", keywords).put("scope", 0)
            .put("page", 1).put("per_page", max).put("password", ""))
        val content: JSONArray = d?.optJSONArray("content") ?: return emptyList()
        return (0 until content.length()).mapNotNull { i ->
            val o = content.optJSONObject(i) ?: return@mapNotNull null
            val p = o.optString("parent").trimEnd('/') + "/" + o.optString("name")
            p to Item(o.optString("name"), o.optBoolean("is_dir"), o.optLong("size"), 0, "")
        }
    }

    /** Playable link through AList's own /d/ path. {@code sign} may be empty when the server does not sign links. */
    fun downloadUrl(path: String, sign: String?): String =
        base + "/d" + encodePath(path) + if (!sign.isNullOrEmpty()) "?sign=" + enc(sign) else ""

    fun download(path: String, sign: String?, maxBytes: Int): ByteArray {
        val req = Request.Builder().url(downloadUrl(path, sign)).header("User-Agent", userAgent).build()
        try {
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw AListException(AListException.classify(r.code, r.message), r.code, "HTTP ${r.code}")
                return readLimited(r.body?.byteStream() ?: throw AListException(AListException.Kind.BAD_RESPONSE, r.code, "empty"), maxBytes)
            }
        } catch (e: AListException) {
            throw e
        } catch (e: IOException) {
            throw AListException(AListException.Kind.NETWORK, 0, e.message ?: "network")
        }
    }

    /** Opens an http(s) URL from {@code offset} with a Range request. */
    fun openRange(url: String, offset: Long): InputStream {
        val b = Request.Builder().url(url).header("User-Agent", userAgent)
        if (offset > 0) b.header("Range", "bytes=$offset-")
        val r = http.newCall(b.build()).execute()
        if (!r.isSuccessful) {
            r.close()
            throw AListException(AListException.classify(r.code, r.message), r.code, "HTTP ${r.code}")
        }
        return r.body?.byteStream() ?: throw AListException(AListException.Kind.BAD_RESPONSE, r.code, "empty")
    }

    /** POSTs JSON to an AList API endpoint and returns {@code data}; non-200 codes become [AListException]. */
    fun post(endpoint: String, body: JSONObject): JSONObject? = try {
        callOnce(endpoint, body)
    } catch (e: AListException) {
        if (e.kind == AListException.Kind.AUTH && user.isNotBlank()) {
            token = null       // expired token: log in again once
            callOnce(endpoint, body)
        } else throw e
    }

    /** Authorization header value (null for guest). */
    fun authToken(): String? {
        if (user.isBlank()) return null
        token?.let { return it }
        synchronized(this) {
            token?.let { return it }
            val req = Request.Builder().url("$base/api/auth/login").header("User-Agent", userAgent)
                .post(JSONObject().put("username", user.trim()).put("password", password).toString().toRequestBody(JSON)).build()
            val data = try {
                parseEnvelope(execute(req))
            } catch (e: AListException) {
                if (e.kind == AListException.Kind.NETWORK) throw e
                throw AListException(AListException.Kind.AUTH, e.code, e.message ?: "login failed")
            }
            val tk = data?.optString("token").orEmpty()
            if (tk.isEmpty()) throw AListException(AListException.Kind.AUTH, 401, "no token")
            token = tk
            return tk
        }
    }

    private fun callOnce(endpoint: String, body: JSONObject): JSONObject? {
        val rb = Request.Builder().url(base + endpoint).header("User-Agent", userAgent).post(body.toString().toRequestBody(JSON))
        authToken()?.let { rb.header("Authorization", it) }
        return parseEnvelope(execute(rb.build()))
    }

    /** Runs a request and returns the body text; used by the phone app's upload as well. */
    fun execute(req: Request): String = try {
        http.newCall(req).execute().use { r ->
            val text = r.body?.byteStream()?.let { String(readLimited(it, 8 * 1024 * 1024), Charsets.UTF_8) } ?: ""
            if (!r.isSuccessful && !text.trim().startsWith("{")) {
                throw AListException(AListException.classify(r.code, r.message), r.code, "HTTP ${r.code}")
            }
            text
        }
    } catch (e: AListException) {
        throw e
    } catch (e: IOException) {
        throw AListException(AListException.Kind.NETWORK, 0, e.message ?: "network")
    }

    companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()

        fun parseEnvelope(text: String): JSONObject? {
            val o = try {
                JSONObject(text)
            } catch (t: Throwable) {
                throw AListException(AListException.Kind.BAD_RESPONSE, 0, "not JSON")
            }
            val code = o.optInt("code", -1)
            if (code != 200) {
                val msg = o.optString("message")
                throw AListException(AListException.classify(code, msg), code, msg)
            }
            return o.optJSONObject("data")
        }

        fun parseTime(s: String?): Long = try {
            if (s.isNullOrEmpty()) 0 else java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli()
        } catch (t: Throwable) {
            0
        }

        /** Percent-encodes each path segment (UTF-8), keeping '/' separators. */
        fun encodePath(path: String): String {
            val segs = path.split('/').filter { it.isNotEmpty() }
            return if (segs.isEmpty()) "/" else segs.joinToString("") { "/" + enc(it) }
        }

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}

/** AList / network error with a kind, so the UI shows a short friendly message instead of crashing. */
class AListException(val kind: Kind, val code: Int, message: String) : IOException(message) {
    enum class Kind { NOT_FOUND, RATE_LIMIT, FORBIDDEN, AUTH, SERVER, NETWORK, BAD_RESPONSE, EXISTS }

    companion object {
        fun classify(code: Int, message: String?): Kind {
            val m = (message ?: "").lowercase(Locale.ROOT)
            return when {
                m.contains("object not found") || m.contains("not found") || m.contains("not exist") || code == 404 -> Kind.NOT_FOUND
                code == 429 || m.contains("rate limit") || m.contains("too many") || m.contains("频繁") || m.contains("限流") ||
                    m.contains("frequent") || m.contains("throttl") -> Kind.RATE_LIMIT
                code == 401 || (m.contains("token") && (m.contains("invalid") || m.contains("expired"))) ||
                    m.contains("password is incorrect") || m.contains("unauthorized") -> Kind.AUTH
                code == 403 || m.contains("permission") || m.contains("not allowed") || m.contains("read only") ||
                    m.contains("read-only") || m.contains("forbidden") || m.contains("denied") -> Kind.FORBIDDEN
                m.contains("already exist") || m.contains("exists") -> Kind.EXISTS
                else -> Kind.SERVER
            }
        }

        fun kindOf(t: Throwable): Kind = when (t) {
            is AListException -> t.kind
            is UnknownHostException, is ConnectException, is InterruptedIOException -> Kind.NETWORK
            else -> Kind.SERVER
        }
    }
}
