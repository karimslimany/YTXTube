package com.tensei.ytxtube

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AuditFixesTest {

    @Test fun clearDownloadsOnlyDeletesOwnedFiles() {
        val known = setOf("Title [1080p] abc123_-XYZ.mp4")
        assertTrue(isOwnedDownloadFile("Title [1080p] abc123_-XYZ.mp4", known))
        // App work files match the exact <id>_<height>[hdr]_(video|audio)
        // shape; foreign .part/.chunks files must survive a clear.
        assertTrue(isOwnedDownloadFile("abc123_-XYZ_1080_video.part", known))
        assertTrue(isOwnedDownloadFile("abc123_-XYZ_2160hdr_audio.part.chunks", known))
        assertFalse(isOwnedDownloadFile("something.part", known))
        assertFalse(isOwnedDownloadFile("backup.part.chunks", known))
        // Unrelated files in a shared folder (Download/DCIM) must survive.
        assertFalse(isOwnedDownloadFile("IMG_0001.jpg", known))
        assertFalse(isOwnedDownloadFile("document.pdf", known))
        assertFalse(isOwnedDownloadFile("other-video.mp4", known))
    }

    @Test fun chaptersParseStillWorks() {
        val chapters = Chapters.parse(
            """
            0:00 Intro
            1:30 Middle
            12:45 End
            """.trimIndent(),
        )
        assertEquals(3, chapters.size)
        assertEquals(0L, chapters[0].startMs)
        assertEquals(90_000L, chapters[1].startMs)
        assertEquals("End", chapters[2].title)
        assertTrue(Chapters.parse("no timestamps here").isEmpty())
        assertTrue(Chapters.parse(null).isEmpty())
    }

    @Test fun parseViewsStillWorks() {
        assertEquals(1_200_000L, InnerTube.parseViews("1.2M views"))
        assertEquals(3_400L, InnerTube.parseViews("3.4K"))
        assertEquals(0L, InnerTube.parseViews("No views"))
        assertEquals(-1L, InnerTube.parseViews(null))
    }

    @Test fun readBodyCappedEnforcesLimit() {
        val small = "hello".toResponseBody("text/plain".toMediaType())
        assertEquals("hello", Account.readBodyCapped(small, 100))
        val big = "x".repeat(1000).toResponseBody("text/plain".toMediaType())
        assertThrows(IOException::class.java) { Account.readBodyCapped(big, 100) }
        assertEquals("", Account.readBodyCapped(null, 100))
    }
}
