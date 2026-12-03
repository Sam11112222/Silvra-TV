package xyz.sam1112220.silvra.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.sam1112220.silvra.core.library.LibraryScanner
import xyz.sam1112220.silvra.core.model.Kind
import xyz.sam1112220.silvra.core.model.MediaItem

class LibraryArtTest {

    @Test fun findsWidescreenArtWithoutTakingPosters() {
        val dir = mapOf("poster.jpg" to "u/poster.jpg", "fanart.jpg" to "u/fanart.jpg", "movie-fanart.jpg" to "u/movie-fanart.jpg")
        assertEquals("u/movie-fanart.jpg", LibraryScanner.findBackdrop(dir, "movie"))
        assertEquals("u/fanart.jpg", LibraryScanner.findBackdrop(dir, null))
        assertEquals("u/backdrop.webp", LibraryScanner.findBackdrop(mapOf("cover.jpg" to "u/cover.jpg", "backdrop.webp" to "u/backdrop.webp"), null))
        assertNull(LibraryScanner.findBackdrop(mapOf("poster.jpg" to "u/poster.jpg", "folder.jpg" to "u/folder.jpg"), null))
        // A shared folder's fanart is nobody's: only "<name>-fanart" counts for one film of a collection.
        assertNull(LibraryScanner.findFileBackdrop(dir, "other"))
        // Fanart never becomes the poster.
        assertEquals("u/poster.jpg", LibraryScanner.findDirPoster(dir, null))
        assertEquals("u/cover.jpg", LibraryScanner.findDirPoster(mapOf("fanart.jpg" to "u/fanart.jpg", "cover.jpg" to "u/cover.jpg"), null))
    }

    @Test fun backdropSurvivesTheCacheAndOldCachesStillLoad() {
        val m = MediaItem(id = "a", sourceId = "s", kind = Kind.MOVIE, title = "F1", folderUrl = "smb://nas/m/F1/", backdropUrl = "smb://nas/m/F1/fanart.jpg")
        assertEquals("smb://nas/m/F1/fanart.jpg", MediaItem.fromJson(m.toJson())!!.backdropUrl)
        val old = JSONObject(m.toJson().toString()).apply { remove("bd") }
        assertNull(MediaItem.fromJson(old)!!.backdropUrl)
    }
}
