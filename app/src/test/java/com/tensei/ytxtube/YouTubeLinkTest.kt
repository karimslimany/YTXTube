package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeLinkTest {

    @Test fun vndBareId() {
        val target = parseYouTubeLink("vnd.youtube:dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", target?.videoId)
        assertFalse(target!!.isShort)
    }

    @Test fun vndSlashSlashId() {
        assertEquals("dQw4w9WgXcQ", parseYouTubeLink("vnd.youtube://dQw4w9WgXcQ")?.videoId)
    }

    @Test fun vndFullUrl() {
        assertEquals(
            "dQw4w9WgXcQ",
            parseYouTubeLink("vnd.youtube://www.youtube.com/watch?v=dQw4w9WgXcQ")?.videoId,
        )
        assertEquals(
            "dQw4w9WgXcQ",
            parseYouTubeLink("vnd.youtube:www.youtube.com/watch?v=dQw4w9WgXcQ")?.videoId,
        )
    }

    @Test fun vndShort() {
        val target = parseYouTubeLink("vnd.youtube://www.youtube.com/shorts/dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", target?.videoId)
        assertTrue(target!!.isShort)
    }

    @Test fun twelveCharIdIsNotTruncated() {
        // A 12-char id must not match its first 11 chars.
        assertNull(parseYouTubeLink("https://www.youtube.com/watch?v=dQw4w9WgXcQQ"))
        assertNull(parseYouTubeLink("https://youtu.be/dQw4w9WgXcQQ"))
        assertNull(parseYouTubeLink("vnd.youtube:dQw4w9WgXcQQ"))
        assertNull(parseYouTubeLink("vnd.youtube://dQw4w9WgXcQ-"))
    }

    @Test fun normalLinksStillParse() {
        assertEquals(
            "dQw4w9WgXcQ",
            parseYouTubeLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")?.videoId,
        )
        assertEquals("dQw4w9WgXcQ", parseYouTubeLink("https://youtu.be/dQw4w9WgXcQ?si=abc")?.videoId)
        assertEquals("dQw4w9WgXcQ", parseYouTubeLink("dQw4w9WgXcQ")?.videoId)
        assertTrue(parseYouTubeLink("https://www.youtube.com/shorts/dQw4w9WgXcQ")!!.isShort)
    }
}
