package xyz.sam1112220.silvra.core.library

import xyz.sam1112220.silvra.core.config.LibraryConfig
import xyz.sam1112220.silvra.core.model.Kind
import xyz.sam1112220.silvra.core.model.MediaItem
import xyz.sam1112220.silvra.core.model.VideoFile
import xyz.sam1112220.silvra.core.vfs.Entry
import xyz.sam1112220.silvra.core.vfs.Vfs
import java.io.IOException
import java.util.Locale

/** What the scanner saw in one folder that holds videos (input for the phone app's config generation). */
data class FolderScan(
    val key: String,                 // relative to the library root (PROTOCOL.md §1.5 folder key)
    val url: String,                 // ends with '/'
    val kind: String,                // movie | series | variety | collection
    val title: String,
    val year: Int,
    val parentKey: String?,          // season folders: the programme folder
    val videos: List<Entry>,
    val seasonFromDir: Int,          // -1 if not a season folder
    val specialsDir: Boolean,
    val images: Map<String, String>, // lower-case name -> url
    val subtitles: List<Entry>,
)

class ScanResult(val items: List<MediaItem>, val folders: List<FolderScan>)

/**
 * Walks one library source (read only) and turns it into posters, folder by folder (PROJECT_SPEC §6):
 * a folder with season sub-folders, a tvshow.nfo or mostly numbered files is one series; mostly dated files make a
 * variety show; one video in its own folder is a movie; several unrelated videos are separate movies (CD1/CD2 merged).
 * Nothing is ever grouped across folders.
 */
class LibraryScanner(private val vfs: Vfs, private val sourceId: String, private val progress: ((Int, String) -> Unit)? = null,
                     private val cancelled: () -> Boolean = { false }) {

    private val items = ArrayList<MediaItem>()
    private val folders = ArrayList<FolderScan>()
    private var count = 0
    private lateinit var root: String

    fun scan(rootUrl: String): ScanResult {
        root = rootUrl
        if (!vfs.exists(rootUrl)) throw IOException("Folder not found")
        scanDir(Entry(rootUrl.trimEnd('/').substringAfterLast('/'), rootUrl, true, 0, 0), 0, true)
        return ScanResult(items, folders)
    }

    private class Listing {
        val videos = ArrayList<Entry>()
        val dirs = ArrayList<Entry>()
        val images = HashMap<String, String>()
        val nfos = HashMap<String, String>()
        val subtitles = ArrayList<Entry>()
    }

    private fun list(dir: Entry): Listing {
        val l = Listing()
        val children = try {
            vfs.list(dir.url)
        } catch (e: Exception) {
            if (count <= 1) throw if (e is IOException) e else IOException(e.message, e)
            return l       // unreadable sub-folder: skip it
        }
        for (c in children) {
            val n = c.name
            if (c.dir) {
                if (!(n.startsWith(".") || n.startsWith("@") || n.startsWith("#") || n.startsWith("$") || TitleParser.isExtrasDir(n))) l.dirs += c
                continue
            }
            if (n.startsWith(".")) continue
            val lower = n.lowercase(Locale.ROOT)
            when {
                TitleParser.isVideo(n) && !TitleParser.isSample(n) -> l.videos += c
                TitleParser.isImage(n) -> l.images[lower] = c.url
                TitleParser.extension(n) == "nfo" -> l.nfos[lower] = c.url
                TitleParser.isSubtitle(n) -> l.subtitles += c
            }
        }
        l.videos.sortBy { it.name.lowercase(Locale.ROOT) }
        l.dirs.sortBy { it.name.lowercase(Locale.ROOT) }
        return l
    }

    private fun key(url: String) = LibraryConfig.relative(url.trimEnd('/'), root) ?: ""

    private fun scanDir(dir: Entry, depth: Int, isRoot: Boolean) {
        if (cancelled()) return
        count++
        progress?.invoke(count, dir.name)
        val l = list(dir)
        val seasonDirs = l.dirs.filter { TitleParser.isSeasonDir(it.name) }
        val otherDirs = l.dirs.filterNot { TitleParser.isSeasonDir(it.name) }
        val parsed = l.videos.map { TitleParser.parse(it.name, -1) }
        val episodeLike = parsed.count { it.episode >= 0 || it.special }
        val dated = parsed.count { it.airDate != null }
        val threshold = maxOf(2, Math.ceil(l.videos.size * 0.6).toInt())
        val variety = l.videos.size >= 2 && dated >= threshold
        val series = seasonDirs.isNotEmpty() || l.nfos.containsKey("tvshow.nfo") || variety ||
            (l.videos.size >= 2 && episodeLike >= threshold)

        when {
            series -> buildSeries(dir, l, seasonDirs, if (variety) Kind.VARIETY else Kind.SERIES)
            l.videos.size == 1 && !isRoot -> buildMovieFolder(dir, l)
            l.videos.isNotEmpty() -> buildCollection(dir, l)
        }
        if (depth < 8) for (d in if (series) otherDirs else l.dirs) scanDir(d, depth + 1, false)
    }

    private fun buildSeries(dir: Entry, l: Listing, seasonDirs: List<Entry>, kind: Kind) {
        val m = MediaItem(id = dir.url, sourceId = sourceId, kind = kind, title = TitleParser.cleanTitle(dir.name).ifEmpty { dir.name }, folderUrl = dir.url)
        applyNfo(m, l.nfos["tvshow.nfo"])
        if (m.year == 0) m.year = TitleParser.year(dir.name)
        m.posterUrl = findDirPoster(l.images, null)
        m.backdropUrl = findBackdrop(l.images, null)
        l.videos.forEach { m.files += videoFile(it, -1, false) }
        folders += FolderScan(key(dir.url), dir.url, if (kind == Kind.VARIETY) "variety" else "series", m.title, m.year, null,
            l.videos, -1, false, l.images, l.subtitles)
        for (sd in seasonDirs) {
            val no = TitleParser.seasonFromDir(sd.name)
            val specials = TitleParser.isSpecialsDir(sd.name)
            val sl = list(sd)
            sl.videos.forEach { m.files += videoFile(it, if (specials) 0 else no, specials) }
            if (m.posterUrl == null) m.posterUrl = findDirPoster(sl.images, null)
            if (m.backdropUrl == null) m.backdropUrl = findBackdrop(sl.images, null)
            folders += FolderScan(key(sd.url), sd.url, if (kind == Kind.VARIETY) "variety" else "series", m.title, m.year,
                key(dir.url), sl.videos, if (specials) 0 else no, specials, sl.images, sl.subtitles)
        }
        LibraryConfig.sortEpisodes(m.files)
        m.addedAt = m.files.maxOfOrNull { it.modified } ?: 0
        items += m
    }

    private fun buildMovieFolder(dir: Entry, l: Listing) {
        val v = l.videos[0]
        val base = TitleParser.stripExtension(v.name).lowercase(Locale.ROOT)
        val fromDir = TitleParser.cleanTitle(dir.name)
        val m = MediaItem(id = v.url, sourceId = sourceId, kind = Kind.MOVIE,
            title = fromDir.ifEmpty { TitleParser.cleanTitle(v.name) }, folderUrl = dir.url)
        applyNfo(m, l.nfos["$base.nfo"] ?: l.nfos["movie.nfo"] ?: l.nfos.values.singleOrNull())
        if (m.year == 0) m.year = TitleParser.year(dir.name).takeIf { it > 0 } ?: TitleParser.year(v.name)
        m.posterUrl = findDirPoster(l.images, base)
        m.backdropUrl = findBackdrop(l.images, base)
        m.files += videoFile(v, -1, false)
        m.addedAt = v.modified
        folders += FolderScan(key(dir.url), dir.url, "movie", m.title, m.year, null, l.videos, -1, false, l.images, l.subtitles)
        items += m
    }

    private fun buildCollection(dir: Entry, l: Listing) {
        val groups = LinkedHashMap<String, MutableList<Entry>>()
        for (v in l.videos) groups.getOrPut(TitleParser.cleanTitle(TitleParser.stripPart(v.name)).lowercase(Locale.ROOT)) { mutableListOf() } += v
        for (g in groups.values) {
            val first = g[0]
            val base = TitleParser.stripExtension(first.name).lowercase(Locale.ROOT)
            val movieBase = TitleParser.stripPart(first.name).lowercase(Locale.ROOT)
            val m = MediaItem(id = first.url, sourceId = sourceId, kind = Kind.MOVIE,
                title = TitleParser.cleanTitle(TitleParser.stripPart(first.name)), folderUrl = dir.url)
            applyNfo(m, l.nfos["$base.nfo"] ?: l.nfos["$movieBase.nfo"])
            if (m.year == 0) m.year = TitleParser.year(first.name)
            m.posterUrl = findFilePoster(l.images, base) ?: findFilePoster(l.images, movieBase)
            // A shared folder's fanart.jpg belongs to no single film: only <name>-fanart.jpg counts here.
            m.backdropUrl = findFileBackdrop(l.images, base) ?: findFileBackdrop(l.images, movieBase)
            g.forEach { m.files += videoFile(it, -1, false) }
            m.addedAt = g.maxOf { it.modified }
            items += m
        }
        folders += FolderScan(key(dir.url), dir.url, "collection", TitleParser.cleanTitle(dir.name), 0, null, l.videos, -1, false, l.images, l.subtitles)
    }

    private fun videoFile(e: Entry, seasonFromDir: Int, specials: Boolean): VideoFile {
        val p = TitleParser.parse(e.name, seasonFromDir, specials)
        return VideoFile(e.url, e.name, e.size, e.modified, season = maxOf(p.season, 0), episode = p.episode,
            episodeEnd = p.episodeEnd, special = p.special, specialLabel = p.specialLabel, part = p.part, airDate = p.airDate)
    }

    private fun applyNfo(m: MediaItem, url: String?) {
        if (url == null) return
        try {
            val n = Nfo.parse(String(vfs.readAll(url, 512 * 1024), Charsets.UTF_8))
            m.hasNfo = n.title != null || n.plot != null
            n.title?.let { m.title = it }
            n.originalTitle?.let { if (it != n.title) m.originalTitle = it }
            if (n.year > 0) m.year = n.year
            m.plot = n.plot
            m.rating = n.rating
            if (n.genres.isNotEmpty()) m.genres = n.genres.joinToString(" / ")
        } catch (t: Throwable) {
            // A broken NFO only costs metadata.
        }
    }

    companion object {
        private val DIR_POSTERS = listOf("poster.jpg", "poster.jpeg", "poster.png", "poster.webp", "folder.jpg", "folder.png",
            "cover.jpg", "cover.png", "movie.jpg", "show.jpg", "default.jpg")
        private val NOT_POSTER = listOf("fanart", "backdrop", "banner", "logo", "clearart", "landscape", "thumb", "disc", "background")

        fun findDirPoster(images: Map<String, String>, base: String?): String? {
            base?.let { findFilePoster(images, it)?.let { p -> return p } }
            DIR_POSTERS.forEach { n -> images[n]?.let { return it } }
            var fallback: String? = null
            for ((n, u) in images) {
                if (n.contains("poster")) return u
                if (fallback == null && NOT_POSTER.none { n.contains(it) }) fallback = u
            }
            return fallback
        }

        private val DIR_BACKDROPS = listOf("fanart", "backdrop", "background", "landscape", "fanart1", "backdrop1")
        private val IMAGE_EXT = listOf("jpg", "jpeg", "png", "webp")

        /** Widescreen art for a folder (Kodi / Jellyfin / Emby names); [base] = the video's lower-case base name. */
        fun findBackdrop(images: Map<String, String>, base: String?): String? {
            base?.let { findFileBackdrop(images, it)?.let { u -> return u } }
            for (n in DIR_BACKDROPS) for (e in IMAGE_EXT) images["$n.$e"]?.let { return it }
            return images.entries.firstOrNull { (n, _) -> n.contains("fanart") || n.contains("backdrop") }?.value
        }

        fun findFileBackdrop(images: Map<String, String>, base: String): String? {
            for (suffix in listOf("-fanart", ".fanart", "-backdrop", "-landscape", "-background")) for (e in IMAGE_EXT) images["$base$suffix.$e"]?.let { return it }
            return null
        }

        fun findFilePoster(images: Map<String, String>, base: String): String? =
            listOf("$base-poster.jpg", "$base-poster.png", "$base.poster.jpg", "$base.jpg", "$base.png", "$base.jpeg").firstNotNullOfOrNull { images[it] }
    }
}

/** Minimal Kodi / Jellyfin / tinyMediaManager .nfo reader (title, original title, year, plot, rating, genres). */
data class Nfo(val title: String?, val originalTitle: String?, val year: Int, val plot: String?, val rating: Double, val genres: List<String>) {
    companion object {
        private fun tag(xml: String, t: String): String? =
            Regex("<$t(?:\\s[^>]*)?>([\\s\\S]*?)</$t>", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1)?.let(::unescape)?.trim()?.takeIf { it.isNotEmpty() }

        private fun unescape(s: String) = s.replace("<![CDATA[", "").replace("]]>", "").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

        fun parse(xml: String): Nfo {
            val year = tag(xml, "year")?.toIntOrNull() ?: tag(xml, "premiered")?.take(4)?.toIntOrNull() ?: 0
            val rating = tag(xml, "rating")?.toDoubleOrNull() ?: Regex("<value>([0-9.]+)</value>").find(xml)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val genres = Regex("<genre>([\\s\\S]*?)</genre>", RegexOption.IGNORE_CASE).findAll(xml).map { unescape(it.groupValues[1]).trim() }.filter { it.isNotEmpty() }.toList()
            return Nfo(tag(xml, "title"), tag(xml, "originaltitle"), year, tag(xml, "plot"), rating, genres)
        }
    }
}
