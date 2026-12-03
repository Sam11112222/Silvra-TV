package xyz.sam1112220.silvra.core.config

import org.json.JSONObject
import xyz.sam1112220.silvra.core.Silvra
import xyz.sam1112220.silvra.core.model.Kind
import xyz.sam1112220.silvra.core.model.MediaItem
import xyz.sam1112220.silvra.core.model.VideoFile
import xyz.sam1112220.silvra.core.library.TitleParser
import java.text.Normalizer
import java.time.Instant
import java.util.Locale

/**
 * The unified plain-text library config file {@code silvra-library.json} (PROTOCOL.md §1): API settings plus the
 * folder- and filename-keyed episode cache. TVs only [parse] and [apply]; the phone app also builds and writes it.
 * Unknown fields are preserved on rewrite (each entry keeps its original JSON).
 */
class LibraryConfig(
    val api: ApiSettings = ApiSettings(),
    val folders: LinkedHashMap<String, FolderEntry> = LinkedHashMap(),
    var updatedAt: String = now(),
    private val raw: JSONObject = JSONObject(),
) {
    data class ApiSettings(
        var posterProvider: String = "tmdb",
        var posterKey: String = "",
        var posterLanguage: String = "",
        var posterBaseUrl: String = "https://api.themoviedb.org/3",
        var posterImageBaseUrl: String = "https://image.tmdb.org/t/p/",
        var aiBaseUrl: String = "",
        var aiKey: String = "",
        var aiModel: String = "",
        var subtitleLanguages: List<String> = listOf("zh-Hans", "zh-Hant", "en"),
        var openSubtitlesKey: String = "",
        var assrtToken: String = "",
        val raw: JSONObject = JSONObject(),
    )

    class FolderEntry(
        var kind: String = "unknown",
        var title: String? = null,
        var originalTitle: String? = null,
        var year: Int = 0,
        var tmdbId: Int = 0,
        var tmdbType: String? = null,
        var poster: String? = null,
        var parent: String? = null,
        var parsedBy: String? = null,
        var locked: Boolean = false,
        var updatedAt: String? = null,
        val files: LinkedHashMap<String, FileEntry> = LinkedHashMap(),
        val raw: JSONObject = JSONObject(),
    )

    class FileEntry(
        var recognized: Boolean,
        var displayTitle: String,
        var season: Int = -1,
        var episode: Int = -1,
        var episodeEnd: Int = -1,
        var special: Boolean = false,
        var specialLabel: String? = null,
        var part: Int = 0,
        var episodeTitle: String? = null,
        var airDate: String? = null,
        var year: Int = 0,
        var parsedBy: String? = null,
        var confidence: Double = -1.0,
        var locked: Boolean = false,
        var size: Long = -1,
        var mtime: String? = null,
        val raw: JSONObject = JSONObject(),
    )

    private val lowerKeys: Map<String, String> get() = folders.keys.associateBy { it.lowercase(Locale.ROOT) }

    fun folder(key: String): FolderEntry? = folders[key] ?: lowerKeys[key.lowercase(Locale.ROOT)]?.let { folders[it] }

    // ------------------------------------------------------------------ writing (phone app)

    fun toJson(generatorApp: String, generatorVersion: String, device: String): String {
        val o = JSONObject(raw.toString())
        o.put("format", Silvra.CONFIG_FORMAT)
        o.put("schemaVersion", Silvra.CONFIG_SCHEMA_VERSION)
        o.put("minReaderVersion", Silvra.CONFIG_READER_VERSION)
        o.put("generator", JSONObject().put("app", generatorApp).put("version", generatorVersion).put("device", device))
        o.put("updatedAt", updatedAt)
        o.put("api", apiJson())
        val fo = JSONObject()
        for ((k, f) in folders) fo.put(k, folderJson(f))
        o.put("folders", fo)
        return o.toString(2)
    }

    private fun apiJson(): JSONObject {
        val a = JSONObject(api.raw.toString())
        val poster = (a.optJSONObject("poster") ?: JSONObject())
            .put("provider", api.posterProvider).put("apiKey", api.posterKey).put("language", api.posterLanguage)
            .put("baseUrl", api.posterBaseUrl).put("imageBaseUrl", api.posterImageBaseUrl)
        val ai = (a.optJSONObject("ai") ?: JSONObject()).put("baseUrl", api.aiBaseUrl).put("apiKey", api.aiKey).put("model", api.aiModel)
        val subs = (a.optJSONObject("subtitles") ?: JSONObject())
            .put("preferredLanguages", org.json.JSONArray(api.subtitleLanguages))
            .put("opensubtitles", (subsChild(a, "opensubtitles")).put("apiKey", api.openSubtitlesKey))
            .put("assrt", (subsChild(a, "assrt")).put("token", api.assrtToken))
        return a.put("poster", poster).put("ai", ai).put("subtitles", subs)
    }

    private fun subsChild(a: JSONObject, name: String) = a.optJSONObject("subtitles")?.optJSONObject(name) ?: JSONObject()

    private fun folderJson(f: FolderEntry): JSONObject {
        val o = JSONObject(f.raw.toString())
        o.put("kind", f.kind)
        putOpt(o, "title", f.title); putOpt(o, "originalTitle", f.originalTitle)
        if (f.year > 0) o.put("year", f.year) else o.remove("year")
        if (f.tmdbId > 0) o.put("tmdb", JSONObject().put("id", f.tmdbId).put("type", f.tmdbType ?: "movie")) else o.remove("tmdb")
        putOpt(o, "poster", f.poster); putOpt(o, "parent", f.parent); putOpt(o, "parsedBy", f.parsedBy)
        if (f.locked) o.put("locked", true) else o.remove("locked")
        putOpt(o, "updatedAt", f.updatedAt)
        val files = JSONObject()
        for ((n, e) in f.files) files.put(n, fileJson(e))
        o.put("files", files)
        return o
    }

    private fun fileJson(e: FileEntry): JSONObject {
        val o = JSONObject(e.raw.toString())
        o.put("recognized", e.recognized).put("displayTitle", e.displayTitle)
        o.put("season", if (e.season >= 0) e.season else JSONObject.NULL)
        o.put("episode", if (e.episode >= 0) e.episode else JSONObject.NULL)
        if (e.episodeEnd >= 0) o.put("episodeEnd", e.episodeEnd) else o.remove("episodeEnd")
        o.put("special", e.special)
        putOpt(o, "specialLabel", e.specialLabel)
        if (e.part > 0) o.put("part", e.part) else o.remove("part")
        putOpt(o, "episodeTitle", e.episodeTitle); putOpt(o, "airDate", e.airDate)
        if (e.year > 0) o.put("year", e.year) else o.remove("year")
        putOpt(o, "parsedBy", e.parsedBy)
        if (e.confidence >= 0) o.put("confidence", e.confidence) else o.remove("confidence")
        if (e.locked) o.put("locked", true) else o.remove("locked")
        if (e.size >= 0) o.put("size", e.size) else o.remove("size")
        putOpt(o, "mtime", e.mtime)
        return o
    }

    /**
     * Merge before write (PROTOCOL.md §1.6): per folder the newer {@code updatedAt} wins, locked entries survive,
     * folders only present on the server are kept.
     */
    fun mergeFrom(server: LibraryConfig) {
        for ((k, theirs) in server.folders) {
            val mine = folders[k]
            if (mine == null) {
                folders[k] = theirs
                continue
            }
            if (theirs.locked && !mine.locked) { folders[k] = theirs; continue }
            if (!mine.locked && (theirs.updatedAt ?: "") > (mine.updatedAt ?: "")) { folders[k] = theirs; continue }
            for ((n, fe) in theirs.files) {
                val m = mine.files[n]
                if (fe.locked && (m == null || !m.locked)) mine.files[n] = fe
            }
        }
    }

    // ------------------------------------------------------------------ applying (all apps)

    /**
     * Applies the cached episode data to scanned items of the library at {@code rootUrl}. Unknown, stale (size differs)
     * or invalid entries keep the scan result; unrecognised files keep their raw file name. Never throws.
     */
    fun apply(items: List<MediaItem>, rootUrl: String): List<MediaItem> = try {
        applyInternal(items, rootUrl)
    } catch (t: Throwable) {
        items
    }

    private fun applyInternal(items: List<MediaItem>, rootUrl: String): List<MediaItem> {
        for (m in items) {
            var touched = false
            for (f in m.files) {
                val key = folderKeyOf(f.url, rootUrl) ?: continue
                val e = folder(key)?.let { fileEntry(it, f.name) } ?: continue
                if (e.size >= 0 && f.size > 0 && e.size != f.size) continue
                applyFile(f, e)
                touched = true
            }
            if (touched && m.isSeries) sortEpisodes(m.files)
        }
        // Folders marked series / variety: every video in the folder (and its season folders) is one programme.
        val order = ArrayList<Any>()
        val groups = LinkedHashMap<String, MutableList<MediaItem>>()
        for (m in items) {
            val p = programmeOf(m, rootUrl)
            if (p != null && p.isNotEmpty()) {
                val g = groups.getOrPut(p) { order.add(p); mutableListOf() }
                g.add(m)
            } else order.add(m)
        }
        val out = order.map { if (it is String) mergeProgramme(it, groups.getValue(it), rootUrl) else it as MediaItem }
        out.forEach { applyItem(it, rootUrl) }
        return out
    }

    private fun programmeOf(m: MediaItem, rootUrl: String): String? {
        var programme: String? = null
        for (f in m.files) {
            val key = folderKeyOf(f.url, rootUrl) ?: return null
            var folder = folder(key) ?: return null
            var p = key
            folder.parent?.let { parent -> p = parent; folder = folder(parent) ?: return null }
            if (folder.kind != "series" && folder.kind != "variety") return null
            if (programme == null) programme = p else if (programme != p) return null
        }
        return programme
    }

    private fun mergeProgramme(key: String, group: List<MediaItem>, rootUrl: String): MediaItem {
        val folder = folder(key)
        val kind = if (folder?.kind == "variety") Kind.VARIETY else Kind.SERIES
        if (group.size == 1 && group[0].isSeries) return group[0].also { it.kind = kind }
        val dirName = key.substringAfterLast('/')
        val folderUrl = rootUrl + key + "/"
        val m = MediaItem(id = folderUrl, sourceId = group[0].sourceId, kind = kind,
            title = folder?.title ?: TitleParser.cleanTitle(dirName).ifEmpty { dirName }, folderUrl = folderUrl)
        m.year = folder?.year?.takeIf { it > 0 } ?: TitleParser.year(dirName)
        for (g in group) {
            m.files.addAll(g.files)
            if (m.posterUrl == null) m.posterUrl = g.posterUrl
            if (m.backdropUrl == null) m.backdropUrl = g.backdropUrl
            if (g.addedAt > m.addedAt) m.addedAt = g.addedAt
            if (m.plot == null) m.plot = g.plot
            if (m.genres == null) m.genres = g.genres
        }
        sortEpisodes(m.files)
        return m
    }

    private fun applyItem(m: MediaItem, rootUrl: String) {
        val key = relative(m.folderUrl.trimEnd('/'), rootUrl) ?: return
        val folder = folder(key) ?: return
        val own = m.isSeries || folder.kind == "movie"
        if (!m.hasNfo) {
            if (own && folder.title != null) {
                m.title = folder.title!!
                folder.originalTitle?.let { if (it != m.title) m.originalTitle = it }
                if (folder.year > 0) m.year = folder.year
            } else if (!m.isSeries && m.files.isNotEmpty()) {
                val f = m.files[0]
                fileEntry(folder, f.name)?.let { e ->
                    if (e.recognized && (e.size < 0 || f.size <= 0 || e.size == f.size)) {
                        m.title = e.displayTitle
                        if (e.year > 0) m.year = e.year
                    }
                }
            }
        }
        if (folder.tmdbId > 0 && m.tmdbId == 0) m.tmdbId = folder.tmdbId
        if (m.posterUrl == null && own && folder.poster != null) m.posterUrl = m.folderUrl + folder.poster
    }

    companion object {
        fun now(): String = Instant.now().toString()

        /** Parses and validates; null if the whole file must be ignored (PROTOCOL.md §1.6). Never throws. */
        fun parse(data: ByteArray?): LibraryConfig? = try {
            parseInternal(data)
        } catch (t: Throwable) {
            null
        }

        private fun parseInternal(data: ByteArray?): LibraryConfig? {
            if (data == null || data.isEmpty() || data.size > Silvra.CONFIG_MAX_BYTES) return null
            val off = if (data.size >= 3 && data[0] == 0xEF.toByte() && data[1] == 0xBB.toByte() && data[2] == 0xBF.toByte()) 3 else 0
            val decoder = Charsets.UTF_8.newDecoder()
            val text = decoder.decode(java.nio.ByteBuffer.wrap(data, off, data.size - off)).toString()
            val root = org.json.JSONTokener(text).nextValue() as? JSONObject ?: return null
            if (root.opt("format") != Silvra.CONFIG_FORMAT) return null
            val schema = root.opt("schemaVersion")
            val minReader = root.opt("minReaderVersion")
            if (!isInt(schema) || !isInt(minReader)) return null
            if ((minReader as Number).toInt() > Silvra.CONFIG_READER_VERSION) return null

            val api = ApiSettings(raw = root.optJSONObject("api") ?: JSONObject())
            api.raw.optJSONObject("poster")?.let { p ->
                str(p.opt("provider"), 32)?.let { api.posterProvider = it }
                api.posterKey = str(p.opt("apiKey"), 4096).orEmpty()
                api.posterLanguage = str(p.opt("language"), 32).orEmpty()
                str(p.opt("baseUrl"), 1024)?.let { api.posterBaseUrl = it }
                str(p.opt("imageBaseUrl"), 1024)?.let { api.posterImageBaseUrl = it }
            }
            api.raw.optJSONObject("ai")?.let { a ->
                api.aiBaseUrl = str(a.opt("baseUrl"), 1024).orEmpty()
                api.aiKey = str(a.opt("apiKey"), 4096).orEmpty()
                api.aiModel = str(a.opt("model"), 256).orEmpty()
            }
            api.raw.optJSONObject("subtitles")?.let { s ->
                s.optJSONArray("preferredLanguages")?.let { arr ->
                    val l = (0 until arr.length()).mapNotNull { str(arr.opt(it), 16) }
                    if (l.isNotEmpty()) api.subtitleLanguages = l
                }
                api.openSubtitlesKey = str(s.optJSONObject("opensubtitles")?.opt("apiKey"), 4096).orEmpty()
                api.assrtToken = str(s.optJSONObject("assrt")?.opt("token"), 4096).orEmpty()
            }

            val folders = LinkedHashMap<String, FolderEntry>()
            root.optJSONObject("folders")?.let { fo ->
                for (k in fo.keys()) parseFolder(fo.opt(k))?.let { folders[nfc(trimSlashes(k))] = it }
            }
            return LibraryConfig(api, folders, str(root.opt("updatedAt"), 64) ?: now(), root)
        }

        private fun parseFolder(raw: Any?): FolderEntry? {
            val o = raw as? JSONObject ?: return null
            val files = o.opt("files") as? JSONObject ?: return null
            val tmdb = o.optJSONObject("tmdb")
            val f = FolderEntry(
                kind = str(o.opt("kind"), 32) ?: "unknown", title = str(o.opt("title"), 512),
                originalTitle = str(o.opt("originalTitle"), 512), year = intIn(o.opt("year"), 1800, 2999, 0),
                tmdbId = intIn(tmdb?.opt("id"), 1, Int.MAX_VALUE, 0), tmdbType = str(tmdb?.opt("type"), 16),
                poster = safeFileName(str(o.opt("poster"), 255)),
                parent = str(o.opt("parent"), 4096)?.let { nfc(trimSlashes(it)) },
                parsedBy = str(o.opt("parsedBy"), 16), locked = o.opt("locked") == true,
                updatedAt = str(o.opt("updatedAt"), 64), raw = o,
            )
            for (name in files.keys()) {
                if (name.contains('/')) continue
                parseFile(files.opt(name))?.let { f.files[nfc(name)] = it }
            }
            return f
        }

        private fun parseFile(raw: Any?): FileEntry? {
            val o = raw as? JSONObject ?: return null
            val rec = o.opt("recognized") as? Boolean ?: return null
            val title = str(o.opt("displayTitle"), 512) ?: return null
            if (!optInt(o.opt("season"), 0, 999) || !optInt(o.opt("episode"), 0, 9999) || !optInt(o.opt("episodeEnd"), 0, 9999)) return null
            val date = str(o.opt("airDate"), 10)
            val size = o.opt("size")
            val conf = o.opt("confidence")
            return FileEntry(
                recognized = rec, displayTitle = title,
                season = intIn(o.opt("season"), 0, 999, -1), episode = intIn(o.opt("episode"), 0, 9999, -1),
                episodeEnd = intIn(o.opt("episodeEnd"), 0, 9999, -1), special = o.opt("special") == true,
                specialLabel = str(o.opt("specialLabel"), 64), part = intIn(o.opt("part"), 1, 99, 0),
                episodeTitle = str(o.opt("episodeTitle"), 512),
                airDate = date?.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) },
                year = intIn(o.opt("year"), 1800, 2999, 0), parsedBy = str(o.opt("parsedBy"), 16),
                confidence = if (conf is Number) conf.toDouble() else -1.0, locked = o.opt("locked") == true,
                size = if (size is Number && size.toLong() >= 0) size.toLong() else -1, mtime = str(o.opt("mtime"), 64), raw = o,
            )
        }

        fun fileEntry(folder: FolderEntry, name: String): FileEntry? {
            val n = nfc(name)
            return folder.files[n] ?: folder.files.entries.firstOrNull { it.key.equals(n, ignoreCase = true) }?.value
        }

        fun applyFile(f: VideoFile, e: FileEntry) {
            if (!e.recognized) {
                f.episode = -1; f.episodeEnd = -1; f.special = false; f.specialLabel = null; f.airDate = null; f.episodeTitle = null
                return
            }
            if (e.season >= 0) f.season = e.season     // null in the file: keep what the folder scan found
            f.episode = e.episode
            f.episodeEnd = e.episodeEnd
            f.special = e.special
            f.specialLabel = e.specialLabel
            if (e.part > 0) f.part = e.part
            f.airDate = e.airDate
            f.episodeTitle = e.episodeTitle
        }

        /** PROTOCOL.md §1.5 ordering: regular episodes, then specials, then files without details; season, episode, date, part, name. */
        fun sortEpisodes(files: MutableList<VideoFile>) {
            val regular = files.any { it.season > 0 }
            fun rank(f: VideoFile) = when {
                !f.hasEpisodeLabel() -> 2
                f.special || (f.season == 0 && regular) -> 1
                else -> 0
            }
            files.sortWith(compareBy<VideoFile>({ rank(it) }, { it.season }, { if (it.episode < 0) Int.MAX_VALUE else it.episode },
                { it.airDate ?: "" }, { it.part }, { it.name.lowercase(Locale.ROOT) }))
        }

        fun folderKeyOf(fileUrl: String, rootUrl: String): String? {
            val slash = fileUrl.lastIndexOf('/')
            return if (slash < 0) null else relative(fileUrl.substring(0, slash), rootUrl)
        }

        fun relative(folderUrlNoSlash: String, rootUrl: String): String? {
            val root = rootUrl.trimEnd('/')
            if (folderUrlNoSlash == root) return ""
            if (!folderUrlNoSlash.startsWith("$root/")) return null
            return nfc(trimSlashes(folderUrlNoSlash.substring(root.length + 1)))
        }

        fun nfc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC)
        private fun trimSlashes(s: String) = s.replace('\\', '/').trim('/')
        private fun isInt(o: Any?) = (o is Int || o is Long) && (o as Number).toLong() == o.toInt().toLong()
        private fun optInt(o: Any?, min: Int, max: Int): Boolean {
            if (o == null || o == JSONObject.NULL) return true
            if (!isInt(o)) return false
            val v = (o as Number).toInt()
            return v in min..max
        }
        private fun intIn(o: Any?, min: Int, max: Int, d: Int): Int = if (isInt(o) && (o as Number).toInt() in min..max) o.toInt() else d
        private fun str(o: Any?, max: Int): String? = (o as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= max }
        private fun safeFileName(s: String?): String? = s?.takeIf { !it.contains('/') && !it.contains('\\') && it != "." && it != ".." }
        private fun putOpt(o: JSONObject, k: String, v: String?) { if (v != null) o.put(k, v) else o.remove(k) }
    }
}
