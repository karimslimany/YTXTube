package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.tensei.ytxtube.potoken.shouldAdoptPrewarmedPoToken
import org.junit.Test

/**
 * Pure-logic guards for behaviour Karim already had fixed once:
 * speed presets, the 480p mobile-data cap, updater version ordering,
 * and download filename sanitization.
 */
class PlaybackAndUpdateLogicTest {

    // ---- Playback speed ----

    @Test fun speedPresetsSnapToThemselves() {
        for (preset in listOf(1f, 1.5f, 2f, 2.5f, 2.7f, 3f)) {
            assertEquals(preset, PlaybackSpeed.snap(preset), 0.001f)
        }
    }

    @Test fun speedSnapClampsToRange() {
        assertEquals(PlaybackSpeed.MIN, PlaybackSpeed.snap(0f), 0.001f)
        assertEquals(PlaybackSpeed.MAX, PlaybackSpeed.snap(9f), 0.001f)
    }

    @Test fun speedStepRoundTrips() {
        for (step in 0..PlaybackSpeed.LAST_STEP) {
            assertEquals(step, PlaybackSpeed.step(PlaybackSpeed.atStep(step)))
        }
    }

    @Test fun speedLabelsAreClean() {
        assertEquals("1", PlaybackSpeed.label(1f))
        assertEquals("1.5", PlaybackSpeed.label(1.5f))
        assertEquals("2.7", PlaybackSpeed.label(2.7f))
        assertTrue(PlaybackSpeed.isNormal(1f))
        assertFalse(PlaybackSpeed.isNormal(1.5f))
    }

    // ---- Quality / 480p mobile-data cap ----

    @Test fun wifiIsNeverMobileDataEvenWithDataOn() {
        assertFalse(
            NetworkSpeed.isCellularTransport(
                hasWifi = true, hasEthernet = false, hasCellular = true, hasVpn = false,
                underneathWifiOrEthernet = false, underneathCellular = false,
                meteredFallback = true,
            ),
        )
        assertFalse(
            NetworkSpeed.isCellularTransport(
                hasWifi = false, hasEthernet = true, hasCellular = true, hasVpn = false,
                underneathWifiOrEthernet = false, underneathCellular = false,
                meteredFallback = true,
            ),
        )
    }

    @Test fun cellularOnlyIsMobileData() {
        assertTrue(
            NetworkSpeed.isCellularTransport(
                hasWifi = false, hasEthernet = false, hasCellular = true, hasVpn = false,
                underneathWifiOrEthernet = false, underneathCellular = false,
                meteredFallback = false,
            ),
        )
    }

    @Test fun vpnIsJudgedByNetworkUnderneath() {
        // VPN over Wi-Fi: not mobile data, even if metered marking says otherwise.
        assertFalse(
            NetworkSpeed.isCellularTransport(
                hasWifi = false, hasEthernet = false, hasCellular = false, hasVpn = true,
                underneathWifiOrEthernet = true, underneathCellular = true,
                meteredFallback = true,
            ),
        )
        // VPN over cellular only: mobile data.
        assertTrue(
            NetworkSpeed.isCellularTransport(
                hasWifi = false, hasEthernet = false, hasCellular = false, hasVpn = true,
                underneathWifiOrEthernet = false, underneathCellular = true,
                meteredFallback = false,
            ),
        )
        // VPN with nothing underneath visible: metered flag is the fallback.
        assertTrue(
            NetworkSpeed.isCellularTransport(
                hasWifi = false, hasEthernet = false, hasCellular = false, hasVpn = true,
                underneathWifiOrEthernet = false, underneathCellular = false,
                meteredFallback = true,
            ),
        )
    }

    @Test fun capAppliesOnlyOnMobileDataWithToggleOn() {
        assertEquals(480, NetworkSpeed.cappedHeight(1080, mobileCapEnabled = true, onMobileData = true))
        assertEquals(1080, NetworkSpeed.cappedHeight(1080, mobileCapEnabled = true, onMobileData = false))
        assertEquals(1080, NetworkSpeed.cappedHeight(1080, mobileCapEnabled = false, onMobileData = true))
        // A lower ceiling stays lower; the cap never raises quality.
        assertEquals(360, NetworkSpeed.cappedHeight(360, mobileCapEnabled = true, onMobileData = true))
    }

    @Test fun qualityLabels() {
        assertEquals("4K", NetworkSpeed.labelFor(2160))
        assertEquals("Full HD", NetworkSpeed.labelFor(1080))
        assertEquals("480p", NetworkSpeed.labelFor(480))
    }

    // ---- Updater version ordering ----

    @Test fun fourPartVersionsCompareNumerically() {
        assertTrue(isNewerVersion("2.3.6.37", "2.3.6.36"))
        assertFalse(isNewerVersion("2.3.6.36", "2.3.6.37"))
        assertFalse(isNewerVersion("2.3.6.36", "2.3.6.36"))
        // Numeric, not lexicographic: 10 > 9.
        assertTrue(isNewerVersion("2.3.6.10", "2.3.6.9"))
        assertTrue(isNewerVersion("2.4.0.0", "2.3.9.99"))
    }

    @Test fun versionPrefixesAndSuffixesAreTolerated() {
        assertTrue(isNewerVersion("v2.3.6.37", "2.3.6.36"))
        assertFalse(isNewerVersion("2.3.6", "2.3.6.0"))
        assertTrue(isNewerVersion("2.3.6.1", "2.3.6"))
    }

    @Test fun highestReleaseWinsRegardlessOfListOrder() {
        // GitHub returns releases by creation date, not version: the newest
        // can sit deep in the list, so selection must scan for the maximum.
        val versions = listOf("2.3.6.7", "2.3.6.36", "2.3.6.12", "2.3.6.9", "2.3.5.99")
        val best = versions.reduce { acc, v -> if (isNewerVersion(v, acc)) v else acc }
        assertEquals("2.3.6.36", best)
    }

    // ---- Download filename sanitization ----

    @Test fun safeIdStripsPathAndShellCharacters() {
        assertEquals("abc-DEF_123", Downloads.safeId("abc-DEF_123"))
        assertEquals("______etc_passwd", Downloads.safeId("../../etc/passwd"))
        assertEquals("a_b_c_d", Downloads.safeId("a/b\\c:d"))
        assertEquals("video", Downloads.safeId(""))
        assertEquals(64, Downloads.safeId("x".repeat(200)).length)
    }

    private fun video(title: String, id: String) = VideoItem(
        id = id, title = title, channel = "chan", channelUrl = null,
        thumbnail = null, avatar = null, durationSec = 60, views = 0, uploaded = null,
    )

    @Test fun fileNameSanitizesTitleAndId() {
        val name = Downloads.fileNameFor(video("A/B: C*D? \"E\" <F>", "../evil"), 720)
        assertFalse(name.contains("/"))
        assertFalse(name.contains("\\"))
        assertFalse(name.contains(":"))
        assertTrue(name.contains("[720p]"))
        assertTrue(name.endsWith(".mp4"))
    }

    @Test fun fileNameAudioAndHdrVariants() {
        assertTrue(Downloads.fileNameFor(video("Song", "id1"), 0).endsWith("[Audio] id1.m4a"))
        assertTrue(
            Downloads.fileNameFor(video("Film", "id2"), 1080, container = "webm", hdr = true)
                .contains("[1080p HDR] id2.webm"),
        )
    }

    @Test fun fileNameFallsBackToIdWhenTitleIsAllSymbols() {
        val name = Downloads.fileNameFor(video("///", "abc123"), 480)
        assertTrue(name.startsWith("abc123 [480p] abc123"))
    }

    // ---- Updater SHA-256 extraction (Atom fallback) ----

    @Test fun sha256FromReleaseNotesBacktick() {
        val hex = "a".repeat(64)
        assertEquals(hex, extractUpdateSha256("SHA-256 (Tubo.apk): `$hex`"))
    }

    @Test fun sha256FromExpandedAssetsHtml() {
        val hex = "0123456789abcdef".repeat(4)
        val html = "<a href=\"/releases/download/v1/Tubo.apk\">Tubo.apk</a>" +
            "<span>sha256:$hex</span>"
        assertEquals(hex, extractUpdateSha256(html))
    }

    @Test fun sha256IgnoresOtherAssetDigest() {
        val hex = "b".repeat(64)
        val html = "<span>other.zip sha256:$hex</span>"
        assertEquals("", extractUpdateSha256(html))
    }

    @Test fun sha256MissingStaysEmpty() {
        assertEquals("", extractUpdateSha256("no digest here"))
        assertEquals("", extractUpdateSha256("SHA-256 (Tubo.apk): `xyz`"))
    }

    // ---- Stream recovery backoff ----

    @Test fun recoveryBackoffGrowsAndCaps() {
        assertEquals(500L, streamRecoveryDelayMs(1, decoderError = false))
        assertEquals(1_000L, streamRecoveryDelayMs(2, decoderError = false))
        assertEquals(2_000L, streamRecoveryDelayMs(3, decoderError = false))
        assertEquals(4_000L, streamRecoveryDelayMs(9, decoderError = false))
    }

    @Test fun decoderRecoveryIsImmediate() {
        assertEquals(0L, streamRecoveryDelayMs(1, decoderError = true))
        assertEquals(0L, streamRecoveryDelayMs(0, decoderError = false))
    }

    // ---- Review fixes: update length/checksum, download lanes, PoToken adoption ----

    @Test fun declaredLengthRejectsOversizeAndMismatch() {
        val max = 150L * 1024 * 1024
        assertEquals("Update file is too large", updateDeclaredLengthError(max + 1, 0L, max))
        assertEquals("Download size mismatch", updateDeclaredLengthError(100L, 200L, max))
        assertEquals(null, updateDeclaredLengthError(200L, 200L, max))
        // Chunked (unknown) length and unknown expected size pass the early
        // check; the in-loop caps and final size check still apply.
        assertEquals(null, updateDeclaredLengthError(-1L, 200L, max))
        assertEquals(null, updateDeclaredLengthError(100L, 0L, max))
    }

    @Test fun checksumMatchIsExactAndFailClosed() {
        val hex = "ab".repeat(32)
        assertTrue(updateChecksumMatches(hex, hex.uppercase()))
        assertFalse(updateChecksumMatches(hex, "cd".repeat(32)))
        assertFalse(updateChecksumMatches("", hex))
        assertFalse(updateChecksumMatches(hex, ""))
    }

    @Test fun chunkLaneCursorHandsOutEachPositionOnce() {
        val cursor = ChunkLaneCursor(5)
        val handed = generateSequence { cursor.nextPosition() }.toList()
        assertEquals(listOf(0, 1, 2, 3, 4), handed)
        assertEquals(null, cursor.nextPosition())
        assertEquals(null, ChunkLaneCursor(0).nextPosition())
    }

    @Test fun chunkLaneCursorIsUniqueUnderConcurrency() {
        val cursor = ChunkLaneCursor(1_000)
        val seen = java.util.Collections.synchronizedSet(HashSet<Int>())
        val threads = (1..8).map {
            Thread { while (true) { seen.add(cursor.nextPosition() ?: break) } }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals((0 until 1_000).toSet(), seen)
    }

    @Test fun prewarmedPoTokenAdoptedOnlyWhenLiveInitSession() {
        assertTrue(shouldAdoptPrewarmedPoToken(true, false, "init-123", "real", false))
        // Expired, missing, forced, already-real, or same-session: recreate.
        assertFalse(shouldAdoptPrewarmedPoToken(true, true, "init-123", "real", false))
        assertFalse(shouldAdoptPrewarmedPoToken(false, false, "init-123", "real", false))
        assertFalse(shouldAdoptPrewarmedPoToken(true, false, "init-123", "real", true))
        assertFalse(shouldAdoptPrewarmedPoToken(true, false, "other-real", "real", false))
        assertFalse(shouldAdoptPrewarmedPoToken(true, false, null, "real", false))
        assertFalse(shouldAdoptPrewarmedPoToken(true, false, "init-123", "init-123", false))
    }
}
