package xyz.sam1112220.silvra.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import xyz.sam1112220.silvra.core.config.LibraryConfig
import xyz.sam1112220.silvra.core.library.TitleParser
import xyz.sam1112220.silvra.core.meta.Tmdb
import xyz.sam1112220.silvra.core.model.Kind
import xyz.sam1112220.silvra.core.model.MediaItem
import xyz.sam1112220.silvra.core.model.SourceConfig
import xyz.sam1112220.silvra.core.model.VideoFile
import xyz.sam1112220.silvra.core.player.StereoDownmixProcessor
import xyz.sam1112220.silvra.core.player.SubtitleParser
import xyz.sam1112220.silvra.core.remote.RemoteSession
import xyz.sam1112220.silvra.core.remote.Rpc
import xyz.sam1112220.silvra.core.remote.RpcException
import xyz.sam1112220.silvra.core.vfs.AListClient
import xyz.sam1112220.silvra.core.vfs.AListException

class TitleParserTest {
    @Test fun episodes() {
        assertEquals(5, TitleParser.episode("Show.S01E05.1080p.mkv"))
        assertEquals(12, TitleParser.episode("某剧 第十二集.mp4"))
        assertEquals(3, TitleParser.episode("第3集.mp4"))
        assertEquals(2, TitleParser.episode("[Group] Show [02].mkv"))
        assertEquals(-1, TitleParser.episode("12 Monkeys 1995.mkv"))
        assertEquals(-1, TitleParser.episode("Inception.2010.1080p.mkv"))
    }

    @Test fun fullParse() {
        val a = TitleParser.parse("Show.S02E01-E02.1080p.mkv", -1)
        assertEquals(2, a.season); assertEquals(1, a.episode); assertEquals(2, a.episodeEnd)
        val sp = TitleParser.parse("漫长的季节.特别篇.mkv", -1)
        assertTrue(sp.special); assertEquals("特别篇", sp.specialLabel); assertEquals(0, sp.season)
        val ova = TitleParser.parse("[Sub] Show OVA2.mkv", -1)
        assertTrue(ova.special); assertEquals(2, ova.episode)
        val dated = TitleParser.parse("某综艺.20241102.第1期.mp4", -1)
        assertEquals("2024-11-02", dated.airDate); assertEquals(1, dated.episode)
        val cnSeason = TitleParser.parse("某剧 第二季 第05集.mp4", -1)
        assertEquals(2, cnSeason.season); assertEquals(5, cnSeason.episode)
        val dir = TitleParser.parse("01.mkv", 3)
        assertEquals(3, dir.season); assertEquals(1, dir.episode)
        assertEquals(2, TitleParser.parse("Movie CD2.mkv", -1).part)
        assertFalse(TitleParser.parse("random_upload_final.mkv", -1).hasEpisode)
    }

    @Test fun titlesAndYears() {
        assertEquals("The Matrix", TitleParser.cleanTitle("The.Matrix.1999.1080p.BluRay.x264.mkv"))
        assertEquals(2017, TitleParser.year("Blade.Runner.2049.2017.mkv"))
        assertEquals("流浪地球", TitleParser.cleanTitle("[字幕组] 流浪地球 2019 4K.mkv"))
        assertTrue(TitleParser.isSeasonDir("Season 2")); assertTrue(TitleParser.isSeasonDir("第二季")); assertTrue(TitleParser.isSpecialsDir("Specials"))
        assertEquals(2, TitleParser.seasonFromDir("第二季"))
        assertEquals(listOf("奥德赛 The Odyssey", "奥德赛", "The Odyssey"), TitleParser.lookupQueries("奥德赛 The Odyssey"))
    }
}

class LibraryConfigTest {
    private val root = "smb://nas/Media/"
    private val good = """{"format":"silvra-library","schemaVersion":1,"minReaderVersion":1,"updatedAt":"2026-11-24T09:30:00Z",
        "api":{"poster":{"provider":"tmdb","apiKey":"KEY","language":"zh-CN"},"ai":{"apiKey":"secret"},"custom":{"x":1}},
        "folders":{"Shows/漫长的季节":{"kind":"series","title":"漫长的季节","year":2023,"poster":"poster.jpg","myField":"keep","files":{
          "a.S01E01.mkv":{"season":1,"episode":1,"special":false,"displayTitle":"漫长的季节","recognized":true,"size":100},
          "a.S01E02.mkv":{"season":1,"episode":2,"episodeTitle":"第二集","displayTitle":"漫长的季节","recognized":true,"size":200},
          "sp.mkv":{"season":0,"episode":null,"special":true,"specialLabel":"特别篇","displayTitle":"特别篇","recognized":true},
          "x.mkv":{"recognized":false,"displayTitle":"x.mkv"},
          "stale.mkv":{"season":1,"episode":9,"displayTitle":"x","recognized":true,"size":1},
          "bad.mkv":{"season":"one","displayTitle":"x","recognized":true}}},
         "Variety/综艺":{"kind":"variety","title":"某综艺","files":{
          "b.mp4":{"season":2,"episode":2,"displayTitle":"某综艺","recognized":true},
          "a.mp4":{"season":2,"episode":1,"displayTitle":"某综艺","recognized":true}}}},"unknownTop":true}"""

    /** Writes the cross-app fixture read back by tv-legacy's own Java parser (CrossAppConfigTest). */
    @Test fun writesFixtureForOtherApps() {
        val c = LibraryConfig()
        c.api.posterKey = "KEY"; c.api.posterLanguage = "zh-CN"; c.api.aiKey = "AI"
        val f = LibraryConfig.FolderEntry(kind = "series", title = "漫长的季节", year = 2023, poster = "poster.jpg", updatedAt = "2026-11-24T00:00:00Z")
        f.files["漫长的季节.S01E01.mkv"] = LibraryConfig.FileEntry(true, "漫长的季节", season = 1, episode = 1, size = 100)
        f.files["漫长的季节.特别篇.mkv"] = LibraryConfig.FileEntry(true, "漫长的季节", season = 0, special = true, specialLabel = "特别篇", size = 50)
        f.files["random.mkv"] = LibraryConfig.FileEntry(false, "random.mkv", size = 10)
        c.folders["Shows/漫长的季节"] = f
        val m = LibraryConfig.FolderEntry(kind = "movie", title = "盗梦空间", originalTitle = "Inception", year = 2010)
        m.files["Inception.2010.mkv"] = LibraryConfig.FileEntry(true, "盗梦空间", year = 2010, size = 7)
        c.folders["Movies/Inception (2010)"] = m
        val text = c.toJson("Silvra", "1.0.0", "test")
        java.io.File("build/silvra-library.sample.json").writeText(text, Charsets.UTF_8)
        assertNotNull(LibraryConfig.parse(text.toByteArray()))
    }

    @Test fun rejectsBrokenFiles() {
        assertNull(LibraryConfig.parse(null))
        assertNull(LibraryConfig.parse(ByteArray(0)))
        assertNull(LibraryConfig.parse("{\"format\":\"silvra-library\",".toByteArray()))
        assertNull(LibraryConfig.parse("[1]".toByteArray()))
        assertNull(LibraryConfig.parse("{\"format\":\"x\",\"schemaVersion\":1,\"minReaderVersion\":1}".toByteArray()))
        assertNull(LibraryConfig.parse("{\"format\":\"silvra-library\",\"schemaVersion\":2,\"minReaderVersion\":2}".toByteArray()))
        assertNull(LibraryConfig.parse(byteArrayOf(0xC3.toByte(), 0x28, 0x7B)))
        assertNotNull(LibraryConfig.parse("{\"format\":\"silvra-library\",\"schemaVersion\":3,\"minReaderVersion\":1}".toByteArray()))
    }

    private fun f(url: String, size: Long) = VideoFile(url, url.substringAfterLast('/'), size)

    @Test fun appliesAndKeepsRawNames() {
        val c = LibraryConfig.parse(good.toByteArray())!!
        assertEquals("KEY", c.api.posterKey)
        val dir = root + "Shows/漫长的季节/"
        val m = MediaItem(dir, "s", Kind.SERIES, "x", dir)
        listOf("x.mkv" to 5L, "sp.mkv" to 7L, "a.S01E02.mkv" to 200L, "a.S01E01.mkv" to 100L, "stale.mkv" to 999L, "bad.mkv" to 3L).forEach { (n, s) -> m.files += f(dir + n, s) }
        val out = c.apply(listOf(m), root).single()
        assertEquals("漫长的季节", out.title); assertEquals(2023, out.year); assertEquals(dir + "poster.jpg", out.posterUrl)
        assertEquals("S01E01", out.files[0].label()); assertEquals("第二集", out.files[1].listName())
        assertTrue(out.files[2].special)
        for (x in out.files.drop(3)) { assertFalse(x.hasEpisodeLabel()); assertEquals(x.name, x.listName()) }
    }

    @Test fun mergesSeriesFolderOnly() {
        val c = LibraryConfig.parse(good.toByteArray())!!
        val dir = root + "Variety/综艺/"
        val items = listOf("b.mp4", "a.mp4").map { MediaItem(dir + it, "s", Kind.MOVIE, it, dir, mutableListOf(f(dir + it, 10))) } +
            MediaItem(root + "Movies/x.mkv", "s", Kind.MOVIE, "x", root + "Movies/", mutableListOf(f(root + "Movies/x.mkv", 1)))
        val out = c.apply(items, root)
        assertEquals(2, out.size)
        assertEquals(Kind.VARIETY, out[0].kind); assertEquals("某综艺", out[0].title); assertEquals("a.mp4", out[0].files[0].name)
        assertEquals("x", out[1].title)
    }

    @Test fun roundTripKeepsUnknownFieldsAndMerges() {
        val c = LibraryConfig.parse(good.toByteArray())!!
        val text = c.toJson("Silvra", "1.0.0", "Pixel")
        val o = JSONObject(text)
        assertTrue(o.getBoolean("unknownTop"))
        assertEquals(1, o.getJSONObject("api").getJSONObject("custom").getInt("x"))
        assertEquals("keep", o.getJSONObject("folders").getJSONObject("Shows/漫长的季节").getString("myField"))
        val again = LibraryConfig.parse(text.toByteArray())!!
        assertEquals(c.folders.keys, again.folders.keys)
        val mine = LibraryConfig()
        mine.folders["Shows/漫长的季节"] = LibraryConfig.FolderEntry(kind = "series", title = "old", updatedAt = "2020-01-01T00:00:00Z")
        val server = LibraryConfig.parse(good.toByteArray())!!
        server.folders["Shows/漫长的季节"]!!.updatedAt = "2026-01-01T00:00:00Z"
        mine.mergeFrom(server)
        assertEquals("漫长的季节", mine.folders["Shows/漫长的季节"]!!.title)
        assertTrue(mine.folders.containsKey("Variety/综艺"))
    }
}

class ProtocolTest {
    @Test fun seekShapes() {
        assertEquals(300_000, Rpc.seekTarget(JSONObject().put("percentage", 50), 60_000, 600_000))
        assertEquals(300_000, Rpc.seekTarget(50.0, 60_000, 600_000))
        assertEquals(90_000, Rpc.seekTarget(JSONObject().put("seconds", 30), 60_000, 600_000))
        assertEquals(70_000, Rpc.seekTarget(JSONObject().put("step", "smallforward"), 60_000, 600_000))
        assertEquals(3_723_004L, Rpc.seekTarget(JSONObject().put("time", Rpc.time(3_723_004)), 0, 0))
        try { Rpc.seekTarget("sideways", 0, 0); fail() } catch (e: RpcException) { assertEquals(Rpc.INVALID_PARAMS, e.code) }
    }

    @Test fun openParsing() {
        val s = RemoteSession.parse(JSONObject("""{"item":{"queue":[{"stream":{"url":"http://h/d/a.mkv?sign=x","headers":{"User-Agent":"S","X-Bad":"a\r\nb: c"}},
            "title":"T","episodeLabel":"S01E01","subtitles":[{"url":"http://h/a.ass","default":true},{"url":"file:///etc/passwd"}]},
            {"stream":{"url":"smb://nas/%E7%94%B5%E5%BD%B1/E02.mkv"}}],"position":1},"options":{"resume":false,"subtitle":"off"}}"""))
        assertEquals(1, s.position); assertEquals(RemoteSession.RESUME_START, s.firstResume)
        assertEquals(mapOf("User-Agent" to "S"), s.queue[0].headers)
        assertEquals(1, s.queue[0].subtitles.size)
        assertEquals("smb://nas/电影/E02.mkv", s.queue[1].url)
        assertEquals("remote:http://h/d/a.mkv", s.queue[0].positionKey())
        assertEquals("smb://nas/%E7%94%B5%E5%BD%B1/E02.mkv", s.queue[1].toJson().getJSONObject("stream").getString("url"))
    }

    @Test fun indexes() {
        assertEquals(3, Rpc.resolveIndex("next", 2, 5, "x"))
        try { Rpc.resolveIndex("next", 4, 5, "x"); fail() } catch (e: RpcException) { }
    }
}

class PlayerTest {
    @Test fun subtitles() {
        val srt = SubtitleParser.parse("1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hi</i>\r\n\r\n", "srt")
        assertEquals(1500, srt[0].start); assertEquals("Hi", srt[0].text)
        val ass = SubtitleParser.parse("[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:05.00,0:00:07.50,D,,0,0,0,,{\\an8}上,逗号\\N二\n", "ass")
        assertEquals("上,逗号\n二", ass[0].text)
        assertEquals("你好", SubtitleParser.decode("你好".toByteArray(charset("GB18030"))))
        assertNull(SubtitleParser.find(srt, 10_000))
    }

    @Test fun downmixKeepsDialogueAndAvoidsClipping() {
        // One 5.1 frame: centre only at full scale.
        val out = StereoDownmixProcessor.mix(floatArrayOf(0f, 0f, 1f, 1f, 0f, 0f), 1, 6, StereoDownmixProcessor.centreGain(StereoDownmixProcessor.BOOST_LOW))
        assertTrue(out[0] > 0.3f && out[0] <= 1f); assertEquals(out[0], out[1], 1e-6f)
        // Full-scale everywhere never exceeds 1.0 before limiting.
        val loud = StereoDownmixProcessor.mix(FloatArray(8) { 1f }, 1, 8, StereoDownmixProcessor.centreGain(StereoDownmixProcessor.BOOST_HIGH))
        assertTrue(loud.all { it <= 1.0001f })
        assertTrue(StereoDownmixProcessor.limit(2f) <= 1f && StereoDownmixProcessor.limit(-2f) >= -1f)
        assertTrue(StereoDownmixProcessor.level(FloatArray(100) { 0.01f }, 1f) > 1f)       // quiet scene: gain rises slowly
        assertTrue(StereoDownmixProcessor.level(FloatArray(100) { 0.9f }, 1f) < 1f)        // loud scene: gain drops fast
    }
}

class SourcesAndApiTest {
    @Test fun alistEnvelope() {
        assertEquals("t", AListClient.parseEnvelope("{\"code\":200,\"data\":{\"token\":\"t\"}}")!!.getString("token"))
        for ((body, kind) in listOf("{\"code\":500,\"message\":\"object not found\"}" to AListException.Kind.NOT_FOUND,
            "{\"code\":500,\"message\":\"123pan: too many requests\"}" to AListException.Kind.RATE_LIMIT,
            "{\"code\":403,\"message\":\"permission denied\"}" to AListException.Kind.FORBIDDEN,
            "{\"code\":401,\"message\":\"token is expired\"}" to AListException.Kind.AUTH, "<html>" to AListException.Kind.BAD_RESPONSE)) {
            try { AListClient.parseEnvelope(body); fail(body) } catch (e: AListException) { assertEquals(body, kind, e.kind) }
        }
        assertEquals("/Movies/%E7%9B%97%20(x)".replace("(", "%28").replace(")", "%29"), AListClient.encodePath("/Movies/盗 (x)"))
        assertEquals(1730512800000L, AListClient.parseTime("2024-11-02T10:00:00+08:00"))
    }

    @Test fun sourceUrls() {
        val smb = SourceConfig(id = "a", type = SourceConfig.Type.SMB, name = "n", host = "\\\\NAS", share = "/Media/", folder = "Films/")
        assertEquals("smb://NAS/Media/Films/", smb.rootUrl())
        val al = SourceConfig(id = "b", type = SourceConfig.Type.ALIST, name = "n", url = "192.168.1.10:5244/", folder = "/Movies")
        assertEquals("alist://b/Movies/", al.rootUrl()); assertEquals("http://192.168.1.10:5244", al.alistBase())
        assertEquals(1, SourceConfig.listFromJson(SourceConfig.listToJson(listOf(smb))).size)
        assertTrue(SourceConfig.listFromJson("garbage").isEmpty())
    }

    @Test fun tmdbPick() {
        val r = Tmdb.parseSearch("""{"results":[{"id":1,"title":"The Odyssey","release_date":"1997-05-18"},{"id":2,"title":"奥德赛","original_title":"The Odyssey","release_date":"2026-07-17","poster_path":"/p.jpg"}]}""", false)
        assertEquals(2, Tmdb.pick(r, "The Odyssey", 2026)!!.id)
        assertNull(Tmdb.pick(Tmdb.parseSearch("""{"results":[{"id":8,"title":"Holiday","release_date":"2006-12-08"}]}""", false), "My Holiday Video", 0))
    }
}

class SmbRobustnessTest {
    @Test fun normalisesTypedAddresses() {
        fun smb(host: String, share: String = "", folder: String = "") =
            SourceConfig(id = "x", type = SourceConfig.Type.SMB, name = "n", host = host, share = share, folder = folder).normalized()
        val a = smb("smb://NAS/Movies/Films")
        assertEquals("NAS", a.host); assertEquals("Movies", a.share); assertEquals("Films", a.folder)
        assertEquals("smb://NAS/Movies/Films/", a.rootUrl())
        val b = smb("\\\\192.168.1.20\\video", "", "/2026/")
        assertEquals("192.168.1.20", b.host); assertEquals("video", b.share); assertEquals("2026", b.folder)
        val c = smb("nas", "smb://nas/Media/Shows")
        assertEquals("Media", c.share); assertEquals("Shows", c.folder)
        val d = smb(" nas ", "/Media/")
        assertEquals("smb://nas/Media/", d.rootUrl())
        assertTrue(smb("", "x").let { !it.isComplete() })
        val e = smb("192.168.1.50/Volume1", "Video")
        assertEquals("Volume1", e.share); assertEquals("Video", e.folder)
        val f = smb("nas/Media", "Media")
        assertEquals("Media", f.share); assertEquals("", f.folder)
    }

    @Test fun classifiesSmbAndNetworkErrors() {
        fun status(code: Long) = jcifs.smb.SmbException(code.toInt(), false)
        assertEquals(xyz.sam1112220.silvra.core.vfs.ErrorKind.AUTH, xyz.sam1112220.silvra.core.vfs.Errors.kindOf(status(0xC000006DL)))
        assertEquals(xyz.sam1112220.silvra.core.vfs.ErrorKind.BAD_SHARE, xyz.sam1112220.silvra.core.vfs.Errors.kindOf(status(0xC00000CCL)))
        assertEquals(xyz.sam1112220.silvra.core.vfs.ErrorKind.GUEST_DENIED, xyz.sam1112220.silvra.core.vfs.Errors.kindOf(status(0xC000006EL)))
        assertEquals(xyz.sam1112220.silvra.core.vfs.ErrorKind.FORBIDDEN, xyz.sam1112220.silvra.core.vfs.Errors.kindOf(status(0xC0000022L)))
        assertEquals(xyz.sam1112220.silvra.core.vfs.ErrorKind.HOST_NOT_FOUND,
            xyz.sam1112220.silvra.core.vfs.Errors.kindOf(java.io.IOException("connect", java.net.UnknownHostException("nas"))))
        assertEquals(xyz.sam1112220.silvra.core.vfs.ErrorKind.TIMEOUT, xyz.sam1112220.silvra.core.vfs.Errors.kindOf(java.net.SocketTimeoutException("t")))
        assertTrue(xyz.sam1112220.silvra.core.vfs.Errors.smbRetryable(status(0xC000006DL), guest = true))
        assertFalse(xyz.sam1112220.silvra.core.vfs.Errors.smbRetryable(status(0xC000006DL), guest = false))
        assertFalse(xyz.sam1112220.silvra.core.vfs.Errors.smbRetryable(java.net.SocketTimeoutException("t"), guest = true))
    }
}
