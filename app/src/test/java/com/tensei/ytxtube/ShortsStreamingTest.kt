package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun preloadGateWaitsForRealRunway() {
        // The old 3s-ahead gate opened during the initial burst.
        assertFalse(shortsPreloadGate(3_000, 1_000, 30_000, 4_000))
        assertFalse(shortsPreloadGate(9_999, 2_000, 30_000, 12_000))
        assertTrue(shortsPreloadGate(10_000, 2_000, 30_000, 12_000))
        // Well into the Short, 5s ahead is enough.
        assertFalse(shortsPreloadGate(5_000, 9_999, 30_000, 15_000))
        assertTrue(shortsPreloadGate(5_000, 10_000, 30_000, 15_000))
        // Fully buffered short Shorts preload immediately.
        assertTrue(shortsPreloadGate(2_000, 8_000, 10_000, 9_600))
        assertFalse(shortsPreloadGate(2_000, 8_000, 0, 10_000))
    }

    @Test fun stallDiagNamesRenditionAndRunway() {
        assertEquals(
            "diag 1080x1920 vp09 4200kbps buf 300ms est 2800kbps pos 4s preload 1",
            formatStallDiag(1080, 1920, "vp09.00.51.08", 4200, 320, 2800, 4_100, 1),
        )
        assertEquals(
            "diag ?x? ? 0kbps buf 0ms est 0kbps pos 0s preload 0",
            formatStallDiag(0, 0, null, 0, -50, 0, -1, 0),
        )
    }
}
