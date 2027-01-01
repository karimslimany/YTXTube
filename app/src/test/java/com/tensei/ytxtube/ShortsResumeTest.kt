package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Resume-from-stopping-point for Shorts (user request 2027-01-01). */
class ShortsResumeTest {

    @Test fun resumesMidShort() {
        assertEquals(12_000L, ShortsResume.resumeDecision(12_000, 60_000, isLive = false))
    }

    @Test fun tooEarlyStartsOver() {
        assertNull(ShortsResume.resumeDecision(500, 60_000, isLive = false))
        assertNull(ShortsResume.resumeDecision(0, 60_000, isLive = false))
    }

    @Test fun nearEndIsFinished() {
        // Within 1s of duration.
        assertNull(ShortsResume.resumeDecision(59_500, 60_000, isLive = false))
        // Past 95% even with more than 1s left on a long Short.
        assertNull(ShortsResume.resumeDecision(57_500, 60_000, isLive = false))
        // Just under 95% still resumes.
        assertEquals(56_000L, ShortsResume.resumeDecision(56_000, 60_000, isLive = false))
    }

    @Test fun liveNeverResumes() {
        assertNull(ShortsResume.resumeDecision(12_000, 0, isLive = true))
    }

    @Test fun unknownDurationStillResumes() {
        assertEquals(12_000L, ShortsResume.resumeDecision(12_000, 0, isLive = false))
    }

    @Test fun encodeDecodeRoundTrip() {
        val map = linkedMapOf("abc12345678" to (12_000L to 111L), "xyz98765432" to (3_000L to 222L))
        val decoded = ShortsResume.decode(ShortsResume.encode(map))
        assertEquals(map, decoded)
    }

    @Test fun decodeSkipsCorruptEntries() {
        val decoded = ShortsResume.decode("good1234567:5000:1,broken,,x:notnum:2,:5000:3,neg:-5:4")
        assertEquals(setOf("good1234567"), decoded.keys)
    }

    @Test fun lruEvictsOldestBeyondCap() {
        val map = LinkedHashMap<String, Pair<Long, Long>>()
        for (i in 0 until ShortsResume.MAX_ENTRIES + 50) {
            map["id$i"] = 5_000L to i.toLong()
        }
        ShortsResume.trim(map)
        assertEquals(ShortsResume.MAX_ENTRIES, map.size)
        assertTrue("id0" !in map)
        assertTrue("id${ShortsResume.MAX_ENTRIES + 49}" in map)
    }
}
