package xyz.sam1112220.silvra.core.meta

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import xyz.sam1112220.silvra.core.library.TitleParser
import xyz.sam1112220.silvra.core.vfs.readLimited
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * The Movie Database (themoviedb.org) API with the user's own key (v3 key or v4 read token).
 * TVs use only the text calls; [posterBytes] is used by the phone app's poster backfill.
 */
class Tmdb(private val http: OkHttpClient, key: String, private val language: String,
           apiBase: String = "https://api.themoviedb.org/3", imageBase: String = "https://image.tmdb.org/t/p/") {

    class AuthException : IOException("TMDB rejected the API key")

    data class Match(
        val id: Int, val tv: Boolean, var title: String?, val originalTitle: String?, val year: Int,
        var overview: String?, var rating: Double, var posterPath: String?, var genres: String? = null,
    )

    private val key = key.trim()
    private val apiBase = apiBase.trimEnd('/')
    private val imageBase = if (imageBase.endsWith("/")) imageBase else "$imageBase/"

    fun search(query: String, year: Int, tv: Boolean): List<Match> {
        val p = StringBuilder(if (tv) "/search/tv?query=" else "/search/movie?query=").append(enc(query))
            .append("&include_adult=false&language=").append(enc(language))
        if (year > 0) p.append(if (tv) "&first_air_date_year=" else "&year=").append(year)
        return parseSearch(call(p.toString()), tv)
    }

    /** Best match for a title (all lookup queries, with the year first), or null. A wrong film is worse than none. */
    fun find(title: String, year: Int, tv: Boolean): Match? {
        for (q in TitleParser.lookupQueries(title)) {
            var r = search(q, year, tv)
            if (r.isEmpty() && year > 0) r = search(q, 0, tv)
            pick(r, q, year)?.let { return it }
        }
        return null
    }

    fun details(m: Match): Match {
        parseDetails(call((if (m.tv) "/tv/" else "/movie/") + m.id + "?language=" + enc(language)), m)
        if (m.overview.isNullOrEmpty() && !language.startsWith("en")) {
            val en = m.copy(overview = null)
            parseDetails(call((if (m.tv) "/tv/" else "/movie/") + m.id + "?language=en-US"), en)
            m.overview = en.overview
        }
        return m
    }

    fun posterBytes(path: String, size: String = "w500"): ByteArray {
        val req = Request.Builder().url(imageBase + size + path).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return readLimited(r.body!!.byteStream(), 8 * 1024 * 1024)
        }
    }

    private fun call(pathAndQuery: String): String {
        val b = Request.Builder().header("Accept", "application/json")
        var q = pathAndQuery
        if (key.startsWith("eyJ")) b.header("Authorization", "Bearer $key")
        else q += (if (q.contains('?')) "&" else "?") + "api_key=" + enc(key)
        http.newCall(b.url(apiBase + q).build()).execute().use { r ->
            if (r.code == 401) throw AuthException()
            if (!r.isSuccessful) throw IOException("TMDB HTTP ${r.code}")
            return String(readLimited(r.body!!.byteStream(), 4 * 1024 * 1024), Charsets.UTF_8)
        }
    }

    companion object {
        fun languageFor(l: Locale): String = when {
            l.language == "zh" -> if (l.country in setOf("TW", "HK", "MO")) "zh-TW" else "zh-CN"
            l.language.isEmpty() -> "en-US"
            l.country.isEmpty() -> l.language
            else -> "${l.language}-${l.country}"
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        fun parseSearch(json: String, tv: Boolean): List<Match> {
            val a = JSONObject(json).optJSONArray("results") ?: return emptyList()
            return (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optInt("id")
                if (id <= 0) null else Match(id, tv, str(o, if (tv) "name" else "title"), str(o, if (tv) "original_name" else "original_title"),
                    yearOf(str(o, if (tv) "first_air_date" else "release_date")), str(o, "overview"), o.optDouble("vote_average", 0.0), str(o, "poster_path"))
            }
        }

        fun parseDetails(json: String, m: Match) {
            val o = JSONObject(json)
            str(o, "overview")?.let { m.overview = it }
            str(o, "poster_path")?.let { m.posterPath = it }
            if (o.has("vote_average")) m.rating = o.optDouble("vote_average", m.rating)
            o.optJSONArray("genres")?.let { g ->
                val names = (0 until g.length()).mapNotNull { g.optJSONObject(it)?.let { x -> str(x, "name") } }
                if (names.isNotEmpty()) m.genres = names.joinToString(" / ")
            }
            str(o, if (m.tv) "name" else "title")?.let { m.title = it }
        }

        fun pick(results: List<Match>, title: String, year: Int): Match? {
            if (results.isEmpty()) return null
            val t = norm(title)
            val best = results.withIndex().maxByOrNull { (i, m) ->
                var s = -i
                if (t == norm(m.title) || t == norm(m.originalTitle)) s += 50
                if (year > 0 && m.year > 0) s += when (Math.abs(m.year - year)) { 0 -> 40; 1 -> 25; else -> -60 }
                if (m.posterPath != null) s += 5
                s
            }?.value ?: return null
            if (t == norm(best.title) || t == norm(best.originalTitle)) return best
            val yearFits = year > 0 && best.year > 0 && Math.abs(best.year - year) <= 1
            if (yearFits && (similar(t, norm(best.title)) || similar(t, norm(best.originalTitle)))) return best
            if (year <= 0 && (contains(t, norm(best.title)) || contains(t, norm(best.originalTitle)))) return best
            return null
        }

        private fun contains(a: String, b: String): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            val (s, l) = if (a.length <= b.length) a to b else b to a
            return l.contains(s) && s.length * 3 >= l.length * 2
        }

        private fun similar(a: String, b: String): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            if (a.contains(b) || b.contains(a)) return true
            var n = 0
            while (n < a.length && n < b.length && a[n] == b[n]) n++
            return n * 2 >= minOf(a.length, b.length)
        }

        fun norm(s: String?): String = s?.lowercase(Locale.ROOT)?.replace(Regex("[\\s\\p{Punct}·：:，,。！!？?'\"“”‘’]+"), "") ?: ""

        private fun yearOf(d: String?): Int = d?.take(4)?.toIntOrNull() ?: 0

        private fun str(o: JSONObject, k: String): String? = if (!o.has(k) || o.isNull(k)) null else o.optString(k).trim().takeIf { it.isNotEmpty() }
    }
}
