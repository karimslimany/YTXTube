package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Main-player media-cache key that survives signed-URL rotation
 * (Shorts itself uses the default URI key since 2.3.6.125).
 */
class ShortsStreamingTest {

    @Test fun cacheKeyIgnoresSignatureRotation() {
        val a = "https://rr1---sn-x.googlevideo.com/videoplayback" +
            "?expire=111&id=o-ABC123&itag=136&ip=1.2.3.4&sig=aaa"
        val b = "https://rr5---sn-y.googlevideo.com/videoplayback" +
            "?expire=222&id=o-ABC123&itag=136&ip=5.6.7.8&sig=bbb"
        assertEquals("gv:o-ABC123:136", mediaCacheKey(a))
        assertEquals(mediaCacheKey(a), mediaCacheKey(b))
    }

    @Test fun cacheKeyDistinguishesRenditions() {
        val base = "https://x.googlevideo.com/videoplayback?id=o-ABC&itag="
        assertEquals("gv:o-ABC:136", mediaCacheKey(base + "136"))
        assertEquals("gv:o-ABC:137", mediaCacheKey(base + "137"))
    }

    @Test fun cacheKeyFallsBackToUri() {
        assertEquals("https://example.com/v.mp4", mediaCacheKey("https://example.com/v.mp4"))
        val noItag = "https://x.googlevideo.com/videoplayback?id=o-ABC&sig=z"
        assertEquals(noItag, mediaCacheKey(noItag))
        val noId = "https://x.googlevideo.com/videoplayback?itag=136&sig=z"
        assertEquals(noId, mediaCacheKey(noId))
    }
}
