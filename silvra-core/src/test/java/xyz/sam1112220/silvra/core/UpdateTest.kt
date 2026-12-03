package xyz.sam1112220.silvra.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import xyz.sam1112220.silvra.core.update.GitHubReleases
import xyz.sam1112220.silvra.core.update.SemVer
import xyz.sam1112220.silvra.core.update.UpdateException
import xyz.sam1112220.silvra.core.update.UpdateSource

class UpdateTest {

    @Test fun comparesSemanticVersions() {
        assertTrue(SemVer.isNewer("v1.1.0", "1.0.0"))
        assertTrue(SemVer.isNewer("v1.0.10", "1.0.9"))
        assertTrue(SemVer.isNewer("2.0", "1.9.9"))
        assertFalse(SemVer.isNewer("v1.0.0", "1.0.0"))
        assertFalse(SemVer.isNewer("1.0", "1.0.0"))
        assertFalse(SemVer.isNewer("v0.9.0", "1.0.0"))
        assertTrue(SemVer.isNewer("1.2.0", "1.2.0-beta.2"))
        assertTrue(SemVer.isNewer("1.2.0-beta.10", "1.2.0-beta.2"))
        assertFalse(SemVer.isNewer("1.2.0-beta", "1.2.0"))
        assertEquals(0, SemVer.compare("v1.0.0+build.7", "1.0.0"))
        assertNull(SemVer.compare("latest", "1.0.0"))
        assertFalse(SemVer.isNewer("nightly", "1.0.0"))
    }

    @Test fun parsesReleaseAndPicksTheApk() {
        val json = """
            {"tag_name":"v1.1.0","name":"Silvra 1.1.0","body":"- Faster\r\n- Fixes","html_url":"https://github.com/o/r/releases/tag/v1.1.0",
             "assets":[{"name":"checksums.txt","browser_download_url":"https://github.com/o/r/releases/download/v1.1.0/checksums.txt","size":90},
                       {"name":"Silvra-Mobile.apk","browser_download_url":"https://github.com/o/r/releases/download/v1.1.0/Silvra-Mobile.apk","size":55446489}]}
        """.trimIndent()
        val r = GitHubReleases.parse(json)
        assertEquals("1.1.0", r.version)
        assertEquals("Silvra-Mobile.apk", r.apkName)
        assertEquals(55446489L, r.apkSize)
        assertEquals("- Faster\n- Fixes", r.notes)
        try {
            GitHubReleases.parse("""{"tag_name":"v1.1.0","assets":[]}""")
            fail("a release without an APK must be rejected")
        } catch (e: UpdateException) {
            assertEquals(UpdateException.Kind.NO_APK, e.kind)
        }
    }

    @Test fun buildsApiAndMirrorUrls() {
        val s = UpdateSource("Sam11112222", "Silvra")
        assertEquals("https://api.github.com/repos/Sam11112222/Silvra/releases/latest", s.latestUrl())
        assertEquals("https://x/y.apk", s.downloadUrl("https://x/y.apk"))
        val m = UpdateSource("o", "r", apiMirror = "https://api.mirror.example/", downloadMirror = "https://dl.mirror.example/")
        assertEquals("https://api.mirror.example/repos/o/r/releases/latest", m.latestUrl())
        assertEquals("https://dl.mirror.example/https://github.com/o/r/a.apk", m.downloadUrl("https://github.com/o/r/a.apk"))
    }
}
