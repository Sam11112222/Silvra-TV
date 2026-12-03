package xyz.sam1112220.silvra.core.player

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** A timed subtitle line. */
data class Cue(val start: Long, val end: Long, val text: String)

/**
 * External text subtitles (SRT, WebVTT, ASS/SSA) for the overlay renderer. ASS styling is reduced to plain text
 * (the LibVLC engine renders full ASS itself). Pure Kotlin, unit-tested.
 */
object SubtitleParser {
    private val SRT_TIME = Regex("(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})")
    private val VTT_TIME = Regex("(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})\\.(\\d{1,3})\\s*-->\\s*(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})\\.(\\d{1,3})")
    private val ASS_TIME = Regex("(\\d+):(\\d{2}):(\\d{2})[.:](\\d{1,2})")
    private val TAGS = Regex("<[^>]{1,64}>")
    private val ASS_OVERRIDE = Regex("\\{[^}]*\\}")
    private const val MAX_CUES = 20000

    /** BOM, then strict UTF-8, GB18030 (GBK/GB2312), Big5, then Latin-1. */
    fun decode(b: ByteArray): String {
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) return String(b, 3, b.size - 3, Charsets.UTF_8)
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        for (cs in listOf("UTF-8", "GB18030", "Big5")) {
            try {
                return Charset.forName(cs).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
            } catch (e: CharacterCodingException) {
                // next charset
            } catch (e: RuntimeException) {
                // charset missing on this platform
            }
        }
        return String(b, Charsets.ISO_8859_1)
    }

    fun parse(text: String, format: String?): List<Cue> = try {
        val t = text.replace("\r\n", "\n").replace('\r', '\n')
        val f = format?.lowercase(Locale.ROOT) ?: ""
        val cues = when {
            f == "ass" || f == "ssa" || t.contains("[Events]") -> parseAss(t)
            f == "vtt" || t.startsWith("WEBVTT") -> parseTimed(t, VTT_TIME)
            else -> parseTimed(t, SRT_TIME)
        }
        cues.sortedBy { it.start }
    } catch (e: Throwable) {
        emptyList()
    }

    private fun parseTimed(t: String, time: Regex): List<Cue> {
        val out = ArrayList<Cue>()
        val lines = t.split('\n')
        var i = 0
        while (i < lines.size && out.size < MAX_CUES) {
            val m = time.find(lines[i])
            if (m == null) { i++; continue }
            val g = m.groupValues
            val start = ms(g[1], g[2], g[3], g[4])
            val end = ms(g[5], g[6], g[7], g[8])
            val b = StringBuilder()
            i++
            while (i < lines.size && lines[i].isNotBlank() && time.find(lines[i]) == null) {
                if (b.isNotEmpty()) b.append('\n')
                b.append(lines[i].trim())
                i++
            }
            val text = clean(b.toString())
            if (text.isNotEmpty() && end > start) out += Cue(start, end, text)
        }
        return out
    }

    private fun parseAss(t: String): List<Cue> {
        val out = ArrayList<Cue>()
        var startCol = 1; var endCol = 2; var textCol = 9
        var inEvents = false
        for (line in t.split('\n')) {
            val l = line.trim()
            if (l.startsWith("[")) { inEvents = l.equals("[Events]", true); continue }
            if (!inEvents) continue
            if (l.startsWith("Format:", true)) {
                l.substring(7).split(',').forEachIndexed { c, n ->
                    when (n.trim().lowercase(Locale.ROOT)) { "start" -> startCol = c; "end" -> endCol = c; "text" -> textCol = c }
                }
                continue
            }
            if (!l.startsWith("Dialogue:", true)) continue
            val parts = l.substring(9).split(",", limit = textCol + 1)
            if (parts.size <= textCol) continue
            val s = assTime(parts[startCol].trim())
            val e = assTime(parts[endCol].trim())
            val text = clean(ASS_OVERRIDE.replace(parts[textCol], "").replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " "))
            if (s >= 0 && e > s && text.isNotEmpty()) out += Cue(s, e, text)
            if (out.size >= MAX_CUES) break
        }
        return out
    }

    private fun assTime(s: String): Long {
        val m = ASS_TIME.find(s) ?: return -1
        val cs = m.groupValues[4]
        val frac = cs.toLong() * if (cs.length == 1) 100 else 10
        return ((m.groupValues[1].toLong() * 60 + m.groupValues[2].toLong()) * 60 + m.groupValues[3].toLong()) * 1000 + frac
    }

    private fun ms(h: String, m: String, s: String, f: String): Long {
        val hh = if (h.isEmpty()) 0 else h.toLong()
        var frac = f.toLong()
        if (f.length == 1) frac *= 100 else if (f.length == 2) frac *= 10
        return ((hh * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + frac
    }

    private fun clean(s: String) = TAGS.replace(s, "").trim()

    /** Cue showing at {@code pos} (cues sorted by start), or null. */
    fun find(cues: List<Cue>, pos: Long): Cue? {
        var lo = 0; var hi = cues.size - 1; var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].start <= pos) { best = mid; lo = mid + 1 } else hi = mid - 1
        }
        var i = best
        while (i >= 0 && i > best - 8) {
            if (cues[i].end > pos && cues[i].start <= pos) return cues[i]
            i--
        }
        return null
    }

    /** Writes cues back as SRT (used after charset conversion so every engine reads UTF-8). */
    fun toSrt(cues: List<Cue>): String = buildString {
        cues.forEachIndexed { i, c ->
            append(i + 1).append('\n').append(srtTime(c.start)).append(" --> ").append(srtTime(c.end)).append('\n').append(c.text).append("\n\n")
        }
    }

    private fun srtTime(ms: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
}
