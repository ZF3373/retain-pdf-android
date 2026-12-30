package com.retainpdf.android

import com.retainpdf.android.data.BookThumbnails
import com.retainpdf.android.data.thumbnailSize
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BookThumbnailsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun preservesAspectRatioAndBoundsExtremePageSizes() {
        assertEquals(480 to 640, thumbnailSize(600, 800))
        assertEquals(640 to 256, thumbnailSize(1000, 400))
        assertEquals(1 to 640, thumbnailSize(1, Int.MAX_VALUE))
        assertEquals(640 to 1, thumbnailSize(Int.MAX_VALUE, 1))
    }

    @Test fun prefersSyncedFilesWithoutOpeningPdfOrOverwritingThem() = runBlocking {
        val data = temp.newFolder("data")
        val cache = temp.newFolder("cache")
        val thumbs = BookThumbnails(data, cache)
        val dir = File(data, "documents/book").apply { mkdirs() }
        val preview = File(dir, "thumbnail.jpg").apply { writeText("preview") }
        val cover = File(dir, "cover.jpg").apply { writeText("cover") }
        val local = File(cache, "thumbs/book.jpg").apply { parentFile!!.mkdirs(); writeText("local") }
        suspend fun get(vararg failed: File) = thumbs.get("book", failed.toSet()) {
            throw AssertionError("unexpected PDF access")
        }
        assertEquals(preview, get())
        assertEquals(cover, get(preview))
        assertEquals(local, get(preview, cover))
        assertNull(get(preview, cover, local))
        assertFalse(local.exists())
        assertEquals("preview", preview.readText())
        assertEquals("cover", cover.readText())
    }

    @Test fun missingSourceAndInvalidKeysDoNotCreateCacheFiles() = runBlocking {
        val data = temp.newFolder("data")
        val cache = temp.newFolder("cache")
        val thumbs = BookThumbnails(data, cache)
        var reads = 0
        for (id in listOf("book", "..", "../outside", "a/b", "a\\b", "")) {
            assertNull(thumbs.get(id, emptySet()) { reads++; null })
        }
        assertEquals(1, reads)
        assertFalse(File(cache, "thumbs").exists())
        assertFalse(File(data, "documents").exists())
    }
}
