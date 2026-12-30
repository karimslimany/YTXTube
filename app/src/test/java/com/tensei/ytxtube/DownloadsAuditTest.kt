package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread

class DownloadsAuditTest {

    @Test fun sidecarRaceKeepsAllEntries() {
        val dir = Files.createTempDirectory("sidecar-test").toFile()
        try {
            val sidecar = File(dir, "video.part.chunks")
            val writer = ChunkProgressSidecar(sidecar, 2_000_000L)
            val done = Collections.synchronizedSet(HashSet<Int>())
            val partials = Collections.synchronizedMap(HashMap<Int, Long>())
            val threads = (0 until 16).map { index ->
                thread {
                    repeat(25) {
                        synchronized(done) { done.add(index) }
                        writer.persist(done, partials)
                    }
                }
            }
            threads.forEach { it.join() }
            val entries = sidecar.readText().split(',')
            assertEquals("2000000", entries.first())
            assertEquals((0 until 16).map { it.toString() }.toSet(), entries.drop(1).toSet())
            assertFalse(File(sidecar.path + ".tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun muxStagingSpaceChoosesSlowPathWhenLow() {
        // Staged bytes need 20% headroom: 100 staged needs 120 usable.
        assertFalse(muxStagingFits(usableSpace = 119L, stagedBytes = 100L))
        assertTrue(muxStagingFits(usableSpace = 120L, stagedBytes = 100L))
        assertTrue(muxStagingFits(usableSpace = 0L, stagedBytes = 0L))
    }

    @Test fun restoreSecurityRejectsTraversal() {
        assertFalse(restoredDownloadEntryValid("abc123_-XYZ", 1080, "../../etc/passwd"))
        assertFalse(restoredDownloadEntryValid("abc123_-XYZ", 1080, "..\\secret.mp4"))
        assertFalse(restoredDownloadEntryValid("abc123_-XYZ", 1080, ".."))
        assertFalse(restoredDownloadEntryValid("../evil", 1080, "video.mp4"))
        assertFalse(restoredDownloadEntryValid("abc123_-XYZ", -1, "video.mp4"))
        assertTrue(restoredDownloadEntryValid("abc123_-XYZ", 1080, "Title [1080p] abc123_-XYZ.mp4"))
    }

    @Test fun keyCollisionSdrAndHdrDiffer() {
        assertNotEquals(
            downloadTaskKey("videoId1234", 1080, hdr = false),
            downloadTaskKey("videoId1234", 1080, hdr = true),
        )
        // SDR keeps the legacy key so restored tasks and timeout keys match.
        assertEquals("videoId1234@1080", downloadTaskKey("videoId1234", 1080, hdr = false))
        assertEquals("videoId1234@0", downloadTaskKey("videoId1234", 0, hdr = false))
    }
}
