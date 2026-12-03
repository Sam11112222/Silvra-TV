package xyz.sam1112220.silvra.core.library

import java.util.Locale

/** Episode details found in one file name by the built-in local rules. */
data class ParsedFile(
    val season: Int = -1,          // -1 = unknown
    val episode: Int = -1,
    val episodeEnd: Int = -1,
    val special: Boolean = false,
    val specialLabel: String? = null,
    val part: Int = 0,
    val airDate: String? = null,
    val title: String = "",
) {
    val hasEpisode: Boolean get() = episode >= 0 || special || airDate != null
}

/**
 * Turns release-style file and folder names into titles, years and episode numbers (PROJECT_SPEC §6 local rules).
 * Pure Kotlin, unit-tested. Never guesses across folders: callers pass one file name (and its folder's season).
 */
object TitleParser {

    private val VIDEO_EXT = setOf("mkv", "mp4", "m4v", "avi", "ts", "m2ts", "mts", "mov", "wmv", "flv", "webm",
        "rmvb", "rm", "mpg", "mpeg", "vob", "3gp", "iso", "m2v", "ogm", "divx")
    val SUBTITLE_EXT = setOf("srt", "ass", "ssa", "vtt", "sub", "idx", "sup", "smi")

    private val YEAR = Regex("(?<![0-9])(19[0-9][0-9]|20[0-9][0-9])(?![0-9])")
    private val SXXEYY = Regex("(?i)S(\\d{1,2})[ ._-]?E(\\d{1,4})(?:[-_]?E(\\d{1,4})|-(\\d{1,4})(?![\\dpPkK]))?")
    private val NXN = Regex("(?i)(?<![0-9])(\\d{1,2})x(\\d{2,3})(?![0-9])")
    private val CN_EP = Regex("第\\s*(\\d{1,4})\\s*(?:-\\s*(\\d{1,4})\\s*)?[集话話期回]")
    private val CN_EP_ZH = Regex("第\\s*([零〇一二两三四五六七八九十百]+)\\s*[集话話期回]")
    private val CN_SEASON = Regex("第\\s*([0-9零〇一二两三四五六七八九十]+)\\s*季")
    private val EP = Regex("(?i)(?:^|[ ._\\-\\[(])(?:EP?|Episode)[ ._-]?(\\d{1,4})(?:-(\\d{1,4}))?(?![0-9])")
    private val BRACKET_EP = Regex("[\\[【(（]\\s*(\\d{1,4})\\s*(?:v\\d)?\\s*[\\]】)）]")
    private val LEADING_NUM = Regex("^(?:(0\\d{1,3})(?![0-9])|(\\d{1,4})(?=\\s*$|\\s+-\\s))")
    private val SPECIAL = Regex("(?i)(?:^|[ ._\\-\\[(【])((?:SP|OVA|OAD|Special)[ ._-]?(\\d{1,3})?)(?=$|[ ._\\-\\])】])")
    private val SPECIAL_CN = Regex("(特别篇|特別篇|番外篇?|花絮|彩蛋|特辑|特輯|幕后|幕後)\\s*(\\d{1,3})?")
    private val DATE = Regex("(?<![0-9])(20\\d{2}|19\\d{2})[.\\-_ ]?(0[1-9]|1[0-2])[.\\-_ ]?(0[1-9]|[12]\\d|3[01])(?![0-9])")
    private val PART = Regex("(?i)[ ._\\-](?:cd|part|disc|disk|pt)[ ._\\-]?(\\d{1,2})$")
    private val SEASON_DIR = Regex("(?i)^(?:season|series|s)[ ._-]?(\\d{1,2})$|^第\\s*([0-9一二三四五六七八九十]+)\\s*季$|^(specials?|sp|特别篇|特別篇|番外)$")
    private val EXTRAS_DIR = Regex("(?i)^(extras?|featurettes?|trailers?|behind the scenes|deleted scenes|interviews?|samples?|subs?|subtitles?|字幕|预告|預告|@eadir|\\.?recycle|#recycle|\\\$recycle\\.bin)$")
    private val JUNK = Regex("(?i)(?:^|[ ._\\-\\[(])(2160p|1080[pi]|720p|576p|480p|4k|uhd|hdr10?|dv|dolby ?vision|bluray|blu-ray|bdrip|brrip|" +
        "web-?dl|web-?rip|webrip|hdtv|dvdrip|hdrip|remux|x26[45]|h\\.?26[45]|hevc|avc|aac|ac3|e?ac-?3|dts|truehd|atmos|" +
        "10bit|8bit|imax|proper|repack|extended|unrated|complete|中字|国语|粤语|双语|中英)(?=$|[ ._\\-\\])])")

    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0) "" else name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun stripExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name else name.substring(0, dot)
    }

    fun isVideo(name: String) = extension(name) in VIDEO_EXT
    fun isSubtitle(name: String) = extension(name) in SUBTITLE_EXT
    fun isImage(name: String) = extension(name) in setOf("jpg", "jpeg", "png", "webp")

    fun isSample(name: String): Boolean {
        val n = stripExtension(name).lowercase(Locale.ROOT)
        return n == "sample" || n.endsWith("-sample") || n.endsWith(".sample") || n.startsWith("sample-")
    }

    fun isSeasonDir(dir: String) = SEASON_DIR.matches(dir.trim())
    fun isSpecialsDir(dir: String) = SEASON_DIR.matchEntire(dir.trim())?.groups?.get(3) != null
    fun isExtrasDir(dir: String) = EXTRAS_DIR.matches(dir.trim())

    /** Release year (the last one wins; a year that opens the name only when nothing else is found), or 0. */
    fun year(name: String): Int = lastYear(name)?.first ?: 0

    private fun lastYear(name: String): Pair<Int, Int>? {
        var first: Pair<Int, Int>? = null
        var last: Pair<Int, Int>? = null
        for (m in YEAR.findAll(name)) {
            val hit = m.groupValues[1].toInt() to m.range.first
            if (first == null) first = hit
            if (m.range.first > 0) last = hit
        }
        return last ?: first
    }

    fun seasonFromDir(dir: String): Int {
        val m = SEASON_DIR.matchEntire(dir.trim()) ?: return 0
        m.groups[1]?.let { return it.value.toInt() }
        m.groups[2]?.let { return chineseNumber(it.value) }
        return 0
    }

    /** Episode number by the classic rules (S01E02, 1x02, 第2集, EP02, [02], leading 02), or -1. */
    fun episode(name: String): Int = parse(name, -1).episode

    /** Full local parse of one file name. {@code seasonFromDir}: the season folder's number, -1 if none. */
    fun parse(fileName: String, seasonFromDir: Int, specialsDir: Boolean = false): ParsedFile {
        val base = stripExtension(fileName)
        var season = -1
        var episode = -1
        var episodeEnd = -1
        var special = false
        var specialLabel: String? = null

        SXXEYY.find(base)?.let { m ->
            season = m.groupValues[1].toInt()
            episode = m.groupValues[2].toInt()
            val end = m.groups[3]?.value ?: m.groups[4]?.value
            if (end != null && end.toInt() > episode) episodeEnd = end.toInt()
        }
        if (episode < 0) NXN.find(base)?.let { season = it.groupValues[1].toInt(); episode = it.groupValues[2].toInt() }
        CN_SEASON.find(base)?.let { if (season < 0) season = chineseNumber(it.groupValues[1]) }
        if (episode < 0) CN_EP.find(base)?.let { m ->
            episode = m.groupValues[1].toInt()
            m.groups[2]?.value?.toInt()?.let { if (it > episode) episodeEnd = it }
        }
        if (episode < 0) CN_EP_ZH.find(base)?.let { episode = chineseNumber(it.groupValues[1]) }

        val sp = SPECIAL.find(base)
        val spCn = SPECIAL_CN.find(base)
        if (sp != null || spCn != null || specialsDir) {
            special = true
            specialLabel = when {
                sp != null -> sp.groupValues[1].replace('_', ' ').replace('.', ' ').trim()
                spCn != null -> spCn.value.trim()
                else -> null
            }
            if (episode < 0) (sp?.groups?.get(2) ?: spCn?.groups?.get(2))?.value?.toInt()?.let { episode = it }
            season = 0
        }

        if (episode < 0 && !special) EP.find(base)?.let { m ->
            episode = m.groupValues[1].toInt()
            m.groups[2]?.value?.toInt()?.let { if (it > episode) episodeEnd = it }
        }
        val date = DATE.find(base)
        val airDate = date?.let { "${it.groupValues[1]}-${it.groupValues[2]}-${it.groupValues[3]}" }
        if (episode < 0 && !special && airDate == null) {
            for (m in BRACKET_EP.findAll(base)) {
                val n = m.groupValues[1].toInt()
                if (n < 1900 || n > 2100) { episode = n; break }
            }
        }
        if (episode < 0 && !special && airDate == null) {
            LEADING_NUM.find(base.trim())?.let { m ->
                val n = (m.groups[1]?.value ?: m.groups[2]?.value)!!.toInt()
                if (n < 1900) episode = n
            }
        }
        if (season < 0 && seasonFromDir >= 0 && !special) season = seasonFromDir
        val part = PART.find(base)?.groupValues?.get(1)?.toInt() ?: 0
        return ParsedFile(season, episode, episodeEnd, special, specialLabel, part, airDate, cleanTitle(fileName))
    }

    /** Human title from a release name: "The.Matrix.1999.1080p.BluRay.x264" -> "The Matrix". */
    fun cleanTitle(raw: String): String {
        var s = stripExtension(raw)
        s = s.replace(Regex("^\\s*[\\[【][^\\]】]*[\\]】]\\s*"), "")
        s = s.replace('_', ' ')
        if (!s.contains(' ')) s = s.replace('.', ' ')
        s = s.replace(Regex("\\s+"), " ").trim()
        var cut = s.length
        SXXEYY.find(s)?.let { cut = minOf(cut, it.range.first) }
        CN_EP.find(s)?.let { cut = minOf(cut, it.range.first) }
        CN_SEASON.find(s)?.let { cut = minOf(cut, it.range.first) }
        JUNK.find(s)?.let { cut = minOf(cut, it.range.first) }
        lastYear(s)?.let { if (it.second > 0) cut = minOf(cut, it.second) }
        var t = s.substring(0, cut)
        t = t.replace(Regex("[\\[(（【]\\s*$"), "")
        t = t.replace(Regex("[\\s\\-–—._:：,(\\[]+$"), "").trim()
        t = t.replace(Regex("\\s*[\\[【][^\\]】]*[\\]】]\\s*"), " ").trim()
        return t.ifEmpty { stripExtension(raw).trim() }
    }

    fun stripPart(name: String): String = stripExtension(name).replace(Regex("(?i)[ ._\\-]*(cd|part|disc|disk|pt)[ ._\\-]?\\d{1,2}$"), "")

    /** Search queries for an online lookup: the full title, then its CJK part and its Latin part. */
    fun lookupQueries(title: String?): List<String> {
        val q = mutableListOf<String>()
        val t = title?.trim() ?: return q
        fun add(s: String) {
            val v = s.replace(Regex("^[\\s\\-–—:：.]+|[\\s\\-–—:：.]+$"), "")
            if (v.isNotEmpty() && v !in q) q += v
        }
        add(t)
        val cjk = t.replace(Regex("[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}0-9：:·\\s]+"), " ").replace(Regex("\\s+"), " ").trim()
        val latin = t.replace(Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}：·]+"), " ").replace(Regex("\\s+"), " ").trim()
        if (cjk.contains(Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}]"))) add(cjk)
        if (latin.contains(Regex("[A-Za-z]{2,}"))) add(latin)
        return q
    }

    fun chineseNumber(s: String): Int {
        if (s.all { it.isDigit() }) return s.toInt()
        val digits = "零一二三四五六七八九"
        var result = 0
        var current = 0
        for (c in s) {
            when (c) {
                '百' -> { result += (if (current == 0) 1 else current) * 100; current = 0 }
                '十' -> { result += (if (current == 0) 1 else current) * 10; current = 0 }
                '两' -> current = 2
                '〇' -> current = 0
                else -> digits.indexOf(c).takeIf { it >= 0 }?.let { current = it }
            }
        }
        return result + current
    }
}
