package xyz.sam1112220.silvra.core.update

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.Locale

/**
 * Where an app looks for updates: its own GitHub repository, optionally through mirrors.
 *
 * @param apiMirror replaces `https://api.github.com` when not empty (e.g. a self-hosted API proxy).
 * @param downloadMirror is put in front of the asset download URL when not empty (e.g. `https://mirror.example/`).
 */
data class UpdateSource(val owner: String, val repo: String, val apiMirror: String = "", val downloadMirror: String = "") {
    fun latestUrl(): String {
        val base = apiMirror.trim().trimEnd('/').ifEmpty { "https://api.github.com" }
        return "$base/repos/$owner/$repo/releases/latest"
    }

    fun downloadUrl(assetUrl: String): String {
        val m = downloadMirror.trim()
        return if (m.isEmpty()) assetUrl else m + assetUrl
    }
}

/** The newest published release and its APK asset. */
data class Release(
    val tag: String,
    val version: String,
    val name: String,
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    val pageUrl: String,
)

/** Why a check, download or install failed; each app maps the kind to its own (Chinese / English) message. */
class UpdateException(val kind: Kind, val code: Int = 0, cause: Throwable? = null) : IOException(kind.name + if (code != 0) " $code" else "", cause) {
    enum class Kind { NETWORK, TIMEOUT, NOT_FOUND, RATE_LIMITED, NO_APK, HTTP, STORAGE, INCOMPLETE, WRONG_PACKAGE, NOT_NEWER, INSTALL_FAILED }
}

/** Semantic-version comparison of release tags ("v1.2.0", "1.2", "v2.0.0-beta.1") with BuildConfig.VERSION_NAME. */
object SemVer {
    private class V(val nums: List<Int>, val pre: String?)

    private fun parse(text: String): V? {
        var s = text.trim()
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1)
        s = s.substringBefore('+')                       // build metadata never counts
        val core = s.substringBefore('-')
        val pre = s.substringAfter('-', "").ifEmpty { null }
        val parts = core.split('.')
        if (parts.isEmpty() || parts.any { it.isEmpty() || !it.all(Char::isDigit) }) return null
        return V(parts.map { it.toIntOrNull() ?: return null }, pre)
    }

    /** Negative when [a] < [b], 0 when equal, positive when [a] > [b]; null when either is not a version. */
    fun compare(a: String, b: String): Int? {
        val x = parse(a) ?: return null
        val y = parse(b) ?: return null
        for (i in 0 until maxOf(x.nums.size, y.nums.size)) {
            val d = (x.nums.getOrNull(i) ?: 0).compareTo(y.nums.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return when {
            x.pre == y.pre -> 0
            x.pre == null -> 1                           // 1.2.0 > 1.2.0-beta
            y.pre == null -> -1
            else -> comparePre(x.pre, y.pre)
        }
    }

    private fun comparePre(a: String, b: String): Int {
        val p = a.split('.')
        val q = b.split('.')
        for (i in 0 until maxOf(p.size, q.size)) {
            val l = p.getOrNull(i) ?: return -1
            val r = q.getOrNull(i) ?: return 1
            val ln = l.toIntOrNull()
            val rn = r.toIntOrNull()
            val d = when {
                ln != null && rn != null -> ln.compareTo(rn)
                ln != null -> -1
                rn != null -> 1
                else -> l.compareTo(r)
            }
            if (d != 0) return d
        }
        return 0
    }

    fun isNewer(remote: String, local: String): Boolean = (compare(remote, local) ?: 0) > 0

    fun clean(tag: String): String = tag.trim().removePrefix("v").removePrefix("V")
}

/** GitHub Releases API: `/repos/{owner}/{repo}/releases/latest` (drafts and pre-releases are never returned). */
class GitHubReleases(private val http: OkHttpClient, private val source: UpdateSource, private val userAgent: String) {

    fun latest(): Release {
        val req = Request.Builder().url(source.latestUrl())
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", userAgent)
            .build()
        val body = try {
            http.newCall(req).execute().use { r ->
                when {
                    r.code == 404 -> throw UpdateException(UpdateException.Kind.NOT_FOUND, 404)
                    (r.code == 403 || r.code == 429) && (r.header("x-ratelimit-remaining") == "0" || r.code == 429) ->
                        throw UpdateException(UpdateException.Kind.RATE_LIMITED, r.code)
                    !r.isSuccessful -> throw UpdateException(UpdateException.Kind.HTTP, r.code)
                }
                r.body?.string() ?: throw UpdateException(UpdateException.Kind.HTTP, r.code)
            }
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            throw network(e)
        }
        return parse(body)
    }

    companion object {
        fun network(e: IOException): UpdateException = when (e) {
            is UnknownHostException -> UpdateException(UpdateException.Kind.NETWORK, cause = e)
            is InterruptedIOException -> UpdateException(UpdateException.Kind.TIMEOUT, cause = e)
            else -> UpdateException(UpdateException.Kind.NETWORK, cause = e)
        }

        /** Reads the release JSON and picks its APK (the only one, else the one whose name says "release" or "universal"). */
        fun parse(json: String): Release {
            val o = try { JSONObject(json) } catch (t: Throwable) { throw UpdateException(UpdateException.Kind.HTTP, 200, t) }
            val tag = o.optString("tag_name")
            if (tag.isEmpty()) throw UpdateException(UpdateException.Kind.NOT_FOUND)
            val assets = o.optJSONArray("assets")
            val apks = (0 until (assets?.length() ?: 0)).mapNotNull { assets!!.optJSONObject(it) }
                .filter { it.optString("name").lowercase(Locale.ROOT).endsWith(".apk") && it.optString("browser_download_url").startsWith("http") }
            val apk = apks.singleOrNull()
                ?: apks.firstOrNull { a -> a.optString("name").lowercase(Locale.ROOT).let { it.contains("release") || it.contains("universal") } }
                ?: apks.firstOrNull()
                ?: throw UpdateException(UpdateException.Kind.NO_APK)
            return Release(
                tag = tag, version = SemVer.clean(tag), name = o.optString("name").ifEmpty { tag },
                notes = o.optString("body").replace("\r\n", "\n").trim(),
                apkName = apk.optString("name"), apkUrl = apk.optString("browser_download_url"), apkSize = apk.optLong("size", -1),
                pageUrl = o.optString("html_url"),
            )
        }
    }
}
