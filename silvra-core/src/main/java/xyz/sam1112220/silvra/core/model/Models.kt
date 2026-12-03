package xyz.sam1112220.silvra.core.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** A library source: an SMB share or the user's own AList server. Credentials stay in app-private storage. */
data class SourceConfig(
    val id: String = UUID.randomUUID().toString(),
    val type: Type,
    val name: String,
    // SMB
    val host: String = "",
    val share: String = "",
    val domain: String = "",
    val user: String = "",
    val password: String = "",
    // AList
    val url: String = "",
    // Both: movie folder inside the share / AList (no leading or trailing '/')
    val folder: String = "",
    /** AList / OpenList only: the server's domain is proxied by Cloudflare (orange cloud); use the preferred IP. */
    val isCloudflareProxied: Boolean = false,
) {
    enum class Type { SMB, ALIST }

    /** Library root URL: {@code smb://host/share/folder/} or {@code alist://<id>/folder/} (always ends with '/'). */
    fun rootUrl(): String = when (type) {
        Type.SMB -> buildString {
            append("smb://").append(cleanHost(host)).append('/').append(trimSlashes(share)).append('/')
            val f = trimSlashes(folder)
            if (f.isNotEmpty()) append(f).append('/')
        }
        Type.ALIST -> {
            val f = trimSlashes(folder)
            "alist://$id/" + if (f.isEmpty()) "" else "$f/"
        }
    }

    fun alistBase(): String {
        var u = url.trim()
        if (u.isEmpty()) return ""
        if (!u.lowercase(Locale.ROOT).startsWith("http://") && !u.lowercase(Locale.ROOT).startsWith("https://")) u = "http://$u"
        return u.trimEnd('/')
    }

    /**
     * Cleans what a person typed: "smb://nas/Movies/Films", "\\\\NAS\\Movies" or "nas/Movies" in the host field, a pasted
     * address in the share field, backslashes and stray slashes. Host, share and folder end up separated.
     */
    fun normalized(): SourceConfig {
        if (type != Type.SMB) return copy(url = url.trim(), folder = trimSlashes(folder))
        fun strip(v: String): String {
            var x = v.trim().replace('\\', '/')
            if (x.lowercase(Locale.ROOT).startsWith("smb:")) x = x.substring(4)
            return x.trim('/')
        }
        val hostParts = strip(host).split('/').filter { it.isNotBlank() }
        var shareParts = strip(share).split('/').filter { it.isNotBlank() }
        // A whole address pasted into the share field: drop its host part when it repeats the host.
        if (shareParts.size > 1 && hostParts.isNotEmpty() && shareParts[0].equals(hostParts[0], ignoreCase = true)) shareParts = shareParts.drop(1)
        val h = hostParts.firstOrNull().orEmpty()
        val fromHost = hostParts.drop(1)
        val all = when {
            fromHost.isEmpty() -> shareParts
            shareParts.isEmpty() -> fromHost
            shareParts[0].equals(fromHost[0], ignoreCase = true) -> fromHost.take(1) + shareParts.drop(1)
            else -> fromHost + shareParts
        }
        val sh = all.firstOrNull().orEmpty()
        val extraFolder = all.drop(1).joinToString("/")
        val f = listOf(extraFolder, trimSlashes(folder)).filter { it.isNotEmpty() }.joinToString("/")
        return copy(host = h, share = sh, folder = f, user = user.trim(), domain = domain.trim())
    }

    fun isComplete(): Boolean = when (type) {
        Type.SMB -> cleanHost(host).isNotEmpty() && trimSlashes(share).isNotEmpty()
        Type.ALIST -> alistBase().isNotEmpty()
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("type", type.name).put("name", name)
        .put("host", host).put("share", share).put("domain", domain).put("user", user).put("password", password)
        .put("url", url).put("folder", folder).put("cloudflareProxied", isCloudflareProxied)

    companion object {
        fun fromJson(o: JSONObject): SourceConfig? = try {
            SourceConfig(
                id = o.getString("id"), type = Type.valueOf(o.getString("type")), name = o.optString("name"),
                host = o.optString("host"), share = o.optString("share"), domain = o.optString("domain"),
                user = o.optString("user"), password = o.optString("password"), url = o.optString("url"),
                folder = o.optString("folder"),
                // Absent in sources saved before this option existed: off.
                isCloudflareProxied = o.optBoolean("cloudflareProxied", false),
            )
        } catch (t: Throwable) {
            null
        }

        fun listToJson(list: List<SourceConfig>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String?): List<SourceConfig> = try {
            val a = JSONArray(text ?: "[]")
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }
        } catch (t: Throwable) {
            emptyList()
        }

        fun cleanHost(h: String): String {
            var v = h.trim().replace('\\', '/').trimStart('/')
            if (v.lowercase(Locale.ROOT).startsWith("smb:")) v = v.substring(4).trimStart('/')
            val slash = v.indexOf('/')
            return if (slash >= 0) v.substring(0, slash) else v
        }

        fun trimSlashes(s: String): String = s.trim().replace('\\', '/').trim('/')
    }
}

/** One video file of a poster. Episode fields come from local rules or from silvra-library.json. */
data class VideoFile(
    val url: String,
    val name: String,
    val size: Long,
    val modified: Long = 0,
    var season: Int = 0,
    var episode: Int = -1,
    var episodeEnd: Int = -1,
    var special: Boolean = false,
    var specialLabel: String? = null,
    var part: Int = 0,
    var airDate: String? = null,
    var episodeTitle: String? = null,
) {
    fun hasEpisodeLabel(): Boolean = episode >= 0 || special || airDate != null

    /** "S01E05", "E05", "E01-E02", "SP1", "2024-11-02", or the raw file name when nothing is known. */
    fun label(): String {
        if (special) {
            specialLabel?.takeIf { it.isNotBlank() }?.let { return it }
            return if (episode >= 0) String.format(Locale.ROOT, "SP%02d", episode) else "SP"
        }
        if (episode >= 0) {
            var l = if (season > 0) String.format(Locale.ROOT, "S%02dE%02d", season, episode) else String.format(Locale.ROOT, "E%02d", episode)
            if (episodeEnd > episode) l += String.format(Locale.ROOT, "-E%02d", episodeEnd)
            return l
        }
        return airDate ?: name
    }

    /** Text next to the label: the episode title when known, else the raw file name. */
    fun listName(): String = if (hasEpisodeLabel()) episodeTitle?.takeIf { it.isNotBlank() } ?: name else name

    fun toJson(): JSONObject = JSONObject().put("u", url).put("n", name).put("s", size).put("m", modified)
        .put("se", season).put("ep", episode).put("ee", episodeEnd).put("sp", special).put("sl", specialLabel ?: JSONObject.NULL)
        .put("pt", part).put("ad", airDate ?: JSONObject.NULL).put("et", episodeTitle ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = VideoFile(
            url = o.optString("u"), name = o.optString("n"), size = o.optLong("s"), modified = o.optLong("m"),
            season = o.optInt("se"), episode = o.optInt("ep", -1), episodeEnd = o.optInt("ee", -1),
            special = o.optBoolean("sp"), specialLabel = o.optStringOrNull("sl"), part = o.optInt("pt"),
            airDate = o.optStringOrNull("ad"), episodeTitle = o.optStringOrNull("et"),
        )
    }
}

enum class Kind { MOVIE, SERIES, VARIETY }

/** One poster on the wall: a movie, or a series / variety show (all videos of one folder). */
data class MediaItem(
    val id: String,
    val sourceId: String,
    var kind: Kind,
    var title: String,
    /** Folder holding the videos (ends with '/'). */
    val folderUrl: String,
    val files: MutableList<VideoFile> = mutableListOf(),
    var originalTitle: String? = null,
    var year: Int = 0,
    var plot: String? = null,
    var rating: Double = 0.0,
    var genres: String? = null,
    var posterUrl: String? = null,
    var addedAt: Long = 0,
    var hasNfo: Boolean = false,
    var tmdbId: Int = 0,
    /** Widescreen artwork already in the folder (fanart.jpg, backdrop.jpg, <name>-fanart.jpg …); read only. */
    var backdropUrl: String? = null,
) {
    val isSeries: Boolean get() = kind != Kind.MOVIE

    fun searchText(): String = buildString {
        append(title).append(' ')
        originalTitle?.let { append(it).append(' ') }
        if (year > 0) append(year).append(' ')
        genres?.let { append(it).append(' ') }
        append(folderUrl.trimEnd('/').substringAfterLast('/')).append(' ')
        files.forEach { append(it.name).append(' ') }
    }.lowercase(Locale.ROOT)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("src", sourceId).put("k", kind.name).put("t", title)
        .put("f", folderUrl).put("ot", originalTitle ?: JSONObject.NULL).put("y", year).put("p", plot ?: JSONObject.NULL)
        .put("r", rating).put("g", genres ?: JSONObject.NULL).put("po", posterUrl ?: JSONObject.NULL).put("a", addedAt)
        .put("nf", hasNfo).put("tm", tmdbId).put("bd", backdropUrl ?: JSONObject.NULL)
        .put("v", JSONArray().apply { files.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): MediaItem? = try {
            val v = o.optJSONArray("v") ?: JSONArray()
            MediaItem(
                id = o.getString("id"), sourceId = o.optString("src"), kind = Kind.valueOf(o.optString("k", "MOVIE")),
                title = o.optString("t"), folderUrl = o.optString("f"),
                files = (0 until v.length()).mapNotNull { v.optJSONObject(it)?.let(VideoFile::fromJson) }.toMutableList(),
                originalTitle = o.optStringOrNull("ot"), year = o.optInt("y"), plot = o.optStringOrNull("p"),
                rating = o.optDouble("r", 0.0), genres = o.optStringOrNull("g"), posterUrl = o.optStringOrNull("po"),
                addedAt = o.optLong("a"), hasNfo = o.optBoolean("nf"), tmdbId = o.optInt("tm"),
                backdropUrl = o.optStringOrNull("bd"),
            )
        } catch (t: Throwable) {
            null
        }

        fun listToJson(items: List<MediaItem>): String = JSONArray().apply { items.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String?): List<MediaItem> = try {
            val a = JSONArray(text ?: "[]")
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }
        } catch (t: Throwable) {
            emptyList()
        }
    }
}

fun JSONObject.optStringOrNull(key: String): String? {
    val v = opt(key)
    return if (v is String && v.isNotEmpty()) v else null
}
