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

    @Test fun ownedDownloadFileOnlyMatchesKnownNames() {
        val known = setOf(
            "Title [720p] abc123_-XYZ.mp4",
            "abc123_-XYZ_720_video.part",
            "abc123_-XYZ_720_video.part.chunks",
            "abc123_-XYZ_720_video.part.chunks.tmp",
        )
        assertTrue(isOwnedDownloadFile("Title [720p] abc123_-XYZ.mp4", known))
        assertTrue(isOwnedDownloadFile("abc123_-XYZ_720_video.part", known))
        assertTrue(isOwnedDownloadFile("abc123_-XYZ_720_video.part.chunks.tmp", known))
        // No pattern sweep: work-file-shaped names that are not a known
        // task/key are foreign and must survive.
        assertFalse(isOwnedDownloadFile("abc123_-XYZ_720hdr_video.part.chunks", known))
        assertFalse(isOwnedDownloadFile("abc123_-XYZ_0_audio.part.chunks.tmp", known))
        assertFalse(isOwnedDownloadFile("movie.part", known))
        assertFalse(isOwnedDownloadFile("backup.chunks", known))
        assertFalse(isOwnedDownloadFile("abc123_-XYZ_720_subtitle.part", known))
        assertFalse(isOwnedDownloadFile("abc123_-XYZ_720_video.part.bak", known))
        assertFalse(isOwnedDownloadFile("some song.m4a", known))
        assertFalse(isOwnedDownloadFile("Title [720p] abc123_-XYZ.mp4", emptySet()))
    }

    @Test fun ownedThumbFileOnlyMatchesKnownNames() {
        val known = setOf("abc123_-XYZ.jpg", "abc123_-XYZ.jpg.tmp")
        assertTrue(isOwnedThumbFile("abc123_-XYZ.jpg", known))
        assertTrue(isOwnedThumbFile("abc123_-XYZ.jpg.tmp", known))
        // Id-shaped but not a known thumbnail: foreign, survives.
        assertFalse(isOwnedThumbFile("xyz987_-ABC.jpg", known))
        assertFalse(isOwnedThumbFile("family photo.jpg", known))
        assertFalse(isOwnedThumbFile("abc123_-XYZ.png", known))
        assertFalse(isOwnedThumbFile(".jpg", known))
    }

    @Test fun downloadFileNameParsesExactAppNames() {
        val sdr = parseDownloadFileName("My Video [720p] abc123_-XYZ.mp4")
        assertEquals("My Video", sdr?.title)
        assertEquals(720, sdr?.height)
        assertEquals(false, sdr?.hdr)
        assertEquals("abc123_-XYZ", sdr?.videoId)
        assertEquals("mp4", sdr?.container)

        val hdr = parseDownloadFileName("My Video [720p HDR] abc123_-XYZ.webm")
        assertEquals(720, hdr?.height)
        assertEquals(true, hdr?.hdr)
        assertEquals("webm", hdr?.container)

        val audio = parseDownloadFileName("My Song [Audio] abc123_-XYZ.m4a")
        assertEquals(0, audio?.height)
        assertEquals(false, audio?.hdr)

        // A title containing its own bracket label still parses the
        // appended one.
        val nested = parseDownloadFileName("Live [1080p] cut [480p] abc123_-XYZ.mp4")
        assertEquals(480, nested?.height)
        assertEquals("Live [1080p] cut", nested?.title)
    }

    @Test fun downloadFileNameRejectsForeignFiles() {
        // Unrelated media in a shared folder is never adopted.
        assertEquals(null, parseDownloadFileName("my song recording.m4a"))
        assertEquals(null, parseDownloadFileName("holiday.mp4"))
        assertEquals(null, parseDownloadFileName("Movie [1080p].mp4"))
        assertEquals(null, parseDownloadFileName("Movie [1080p] short.mp4"))
        assertEquals(null, parseDownloadFileName("Movie [1080p] abc123_-XYZ!.mp4"))
        assertEquals(null, parseDownloadFileName("Movie [1080p] abc123_-XYZ.mkv"))
        // Crossed shapes fileNameFor never writes.
        assertEquals(null, parseDownloadFileName("Song [Audio] abc123_-XYZ.mp4"))
        assertEquals(null, parseDownloadFileName("Movie [720p] abc123_-XYZ.m4a"))
        assertEquals(null, parseDownloadFileName("Movie [720p HDR] abc123_-XYZ.m4a"))
        assertEquals(null, parseDownloadFileName("[720p] abc123_-XYZ.mp4"))
    }

    @Test fun sidecarStrictGrammar() {
        val chunkSize = 2_000_000L
        fun parse(content: String) = parseChunkSidecar(content, chunkSize, chunkCount = 4) { idx ->
            if (idx == 3) 500_000L else chunkSize
        }
        // Writer output round-trips, including the empty trailing comma.
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,"))
        assertEquals(
            ChunkSidecarState(setOf(0, 2), mapOf(1 to 123L)),
            parse("2000000,0,1:123,2"),
        )
        // Wrong chunking is ignored entirely.
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("1000000,0,1"))
        // Malformed entries leave the chunk pending, never done.
        assertEquals(setOf(0), parse("2000000,0,1:abc,2:,x,3:1:2, 1").done)
        // Zero / full / oversize partials are pending, not done.
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,1:0"))
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,1:2000000"))
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,1:999999999"))
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,3:500000"))
        // Out-of-range and leading-zero indices are not trusted.
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,4,01"))
        // Identical duplicates dedupe; conflicting ones go pending.
        assertEquals(setOf(1), parse("2000000,1,1").done)
        assertEquals(mapOf(1 to 5L), parse("2000000,1:5,1:5").partials)
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,1,1:5"))
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,1:5,1:6"))
        assertEquals(ChunkSidecarState(emptySet(), emptyMap()), parse("2000000,1:5,1"))
    }

    @Test fun contentRangeStrictParse() {
        assertEquals(ContentRange(0, 0, 12345), parseContentRange("bytes 0-0/12345"))
        assertEquals(
            ContentRange(2_000_000, 3_999_999, 10_000_000),
            parseContentRange("bytes 2000000-3999999/10000000"),
        )
        assertEquals(null, parseContentRange(null))
        assertEquals(null, parseContentRange(""))
        assertEquals(null, parseContentRange("bytes 0-0/*"))
        assertEquals(null, parseContentRange("bytes */12345"))
        assertEquals(null, parseContentRange("bytes 5-4/100"))
        assertEquals(null, parseContentRange("bytes 0-100/100"))
        assertEquals(null, parseContentRange("items 0-0/100"))
        assertEquals(null, parseContentRange("bytes 0-0/100 extra"))
    }

    @Test fun nextReleasesPageUrlFollowsOnlyOwnEndpoint() {
        val next = "https://api.github.com/repos/karimslimany/YTXTube/releases?per_page=100&page=2"
        val header = "<$next>; rel=\"next\", " +
            "<https://api.github.com/repos/karimslimany/YTXTube/releases?per_page=100&page=9>; rel=\"last\""
        assertEquals(next, nextReleasesPageUrl(header))
        assertEquals(null, nextReleasesPageUrl(null))
        assertEquals(null, nextReleasesPageUrl(""))
        assertEquals(
            null,
            nextReleasesPageUrl(
                "<https://api.github.com/repos/karimslimany/YTXTube/releases?per_page=100&page=9>; rel=\"last\"",
            ),
        )
        // A foreign next URL is never followed.
        assertEquals(null, nextReleasesPageUrl("<https://evil.example/releases?page=2>; rel=\"next\""))
        assertEquals(
            null,
            nextReleasesPageUrl("<https://api.github.com/repos/other/YTXTube/releases?page=2>; rel=\"next\""),
        )
    }
}
