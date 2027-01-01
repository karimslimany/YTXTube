package com.tensei.ytxtube

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.TimeUnit

class PlayerAndShortsFixesTest {

    @Test fun mediaClientDropsCallTimeoutAndCacheKeepsConnectRead() {
        val base = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
        val media = deriveMediaClient(base)
        // 0 = no whole-call bound: a long media stream must not be
        // killed at 45 s the way the shared API client kills it.
        assertEquals(0, media.callTimeoutMillis)
        assertEquals(15_000, media.connectTimeoutMillis)
        assertEquals(30_000, media.readTimeoutMillis)
        assertNull(media.cache)
        // Base client is untouched.
        assertEquals(45_000, base.callTimeoutMillis)
    }

    @Test fun shortsRecoverySeekResumesPreErrorPosition() {
        assertEquals(12_000L, shortsRecoverySeekMs(12_000L, 60_000L))
        // Unknown duration (live / not yet known): still resume.
        assertEquals(12_000L, shortsRecoverySeekMs(12_000L, 0L))
        assertEquals(12_000L, shortsRecoverySeekMs(12_000L, -1L))
    }

    @Test fun shortsRecoverySeekRestartsWhenAtStartOrNearEnd() {
        assertEquals(0L, shortsRecoverySeekMs(0L, 60_000L))
        assertEquals(0L, shortsRecoverySeekMs(-500L, 60_000L))
        // Dying in the last second: resuming there would instantly end.
        assertEquals(0L, shortsRecoverySeekMs(59_500L, 60_000L))
        assertEquals(0L, shortsRecoverySeekMs(60_000L, 60_000L))
        assertEquals(58_999L, shortsRecoverySeekMs(58_999L, 60_000L))
    }

    @Test fun previousStackPushCappedDropsOldest() {
        val stack = ArrayDeque<Int>()
        repeat(120) { stack.pushCapped(it, MAX_PREVIOUS_STACK) }
        assertEquals(MAX_PREVIOUS_STACK, stack.size)
        assertEquals(70, stack.first())
        assertEquals(119, stack.last())
        // Under the cap nothing is dropped.
        val small = ArrayDeque<Int>()
        repeat(3) { small.pushCapped(it, MAX_PREVIOUS_STACK) }
        assertEquals(listOf(0, 1, 2), small.toList())
    }

    private fun cues(vararg ranges: Pair<Long, Long>): List<ParsedCue> =
        ranges.mapIndexed { i, (start, end) -> ParsedCue(start, end, "cue$i") }

    @Test fun captionCueAtFindsActiveCueAndGaps() {
        val list = cues(0L to 1_000L, 1_000L to 2_000L, 3_000L to 4_000L)
        assertEquals("cue0", captionCueAt(list, 0L)?.text)
        assertEquals("cue0", captionCueAt(list, 999L)?.text)
        // Boundary belongs to both ranges; earliest match wins, as the
        // old firstOrNull scan behaved.
        assertEquals("cue0", captionCueAt(list, 1_000L)?.text)
        assertEquals("cue1", captionCueAt(list, 1_500L)?.text)
        assertNull(captionCueAt(list, 2_500L))
        assertEquals("cue2", captionCueAt(list, 4_000L)?.text)
        assertNull(captionCueAt(list, 4_001L))
        assertNull(captionCueAt(emptyList(), 0L))
        assertNull(captionCueAt(cues(5_000L to 6_000L), 100L))
    }

    @Test fun captionCueAtHandlesLongOverlappingCue() {
        // A long cue spanning a shorter one: inside the short cue the
        // earliest (long) match wins; after it, the long cue is found
        // by walking back from the last-started cue.
        val list = cues(0L to 10_000L, 1_000L to 2_000L, 3_000L to 4_000L)
        assertEquals("cue0", captionCueAt(list, 1_500L)?.text)
        assertEquals("cue0", captionCueAt(list, 5_000L)?.text)
        assertNull(captionCueAt(list, 10_001L))
    }

    @Test fun captionCueAtMatchesLinearScanOnSequentialCues() {
        val list = (0 until 2_000).map { i ->
            ParsedCue(i * 2_000L, i * 2_000L + 1_500L, "cue$i")
        }
        for (pos in listOf(0L, 1_499L, 1_500L, 1_999L, 123_456L, 3_999_500L, 4_000_000L)) {
            val expected = list.firstOrNull { pos in it.startMs..it.endMs }
            assertEquals("pos=$pos", expected, captionCueAt(list, pos))
        }
        assertEquals("cue1999", captionCueAt(list, 3_999_500L)?.text)
    }
}
