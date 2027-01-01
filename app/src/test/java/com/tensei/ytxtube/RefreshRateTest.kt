package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Refresh-rate cap decisions (user report 2027-01-01: panel stayed
 * at 90Hz through full-video playback; official app drops to 60Hz).
 */
class RefreshRateTest {

    @Test fun capMatchesContentUpTo60Fps() {
        assertEquals(60f, playbackCapHz(0f, powerSaver = false), 0f)
        assertEquals(60f, playbackCapHz(Float.NaN, powerSaver = false), 0f)
        assertEquals(60f, playbackCapHz(24f, powerSaver = false), 0f)
        assertEquals(60f, playbackCapHz(30f, powerSaver = false), 0f)
        assertEquals(60f, playbackCapHz(50f, powerSaver = false), 0f)
        assertEquals(60f, playbackCapHz(59.94f, powerSaver = false), 0f)
        assertEquals(60f, playbackCapHz(60f, powerSaver = false), 0f)
    }

    @Test fun highFrameRateContentKeepsPanelFreeUnlessSaver() {
        assertEquals(0f, playbackCapHz(120f, powerSaver = false), 0f)
        assertEquals(60f, playbackCapHz(120f, powerSaver = true), 0f)
        assertEquals(60f, playbackCapHz(0f, powerSaver = true), 0f)
    }

    private fun mode(id: Int, w: Int, h: Int, hz: Float) = DisplayModeInfo(id, w, h, hz)

    @Test fun pickModeSameResolutionUnderCap() {
        val modes = listOf(
            mode(1, 1080, 2400, 60f),
            mode(2, 1080, 2400, 90f),
            mode(3, 720, 1600, 60f),
        )
        assertEquals(1, pickDisplayModeId(modes, 1080, 2400, 60f))
        assertEquals(0, pickDisplayModeId(modes, 1080, 2400, 0f))
    }

    @Test fun pickModeNeverTradesResolutionOrCaps60HzPanel() {
        // Only a lower-resolution 60Hz mode exists: no preference.
        val modes = listOf(mode(1, 1080, 2400, 90f), mode(2, 720, 1600, 60f))
        assertEquals(0, pickDisplayModeId(modes, 1080, 2400, 60f))
        // Panel already tops out at the cap: nothing to ask for.
        val sixty = listOf(mode(1, 1080, 2400, 60f))
        assertEquals(0, pickDisplayModeId(sixty, 1080, 2400, 60f))
    }

    @Test fun pickModeToleratesFractionalRates() {
        val modes = listOf(mode(1, 1080, 2400, 59.94f), mode(2, 1080, 2400, 90.01f))
        assertEquals(1, pickDisplayModeId(modes, 1080, 2400, 60f))
    }

    @Test fun positionPollSlowsOnlyWhenNothingNeedsIt() {
        assertEquals(500L, positionPollMs(false, controlsVisible = true, captionsOn = false, scrubbing = false))
        assertEquals(500L, positionPollMs(false, controlsVisible = false, captionsOn = true, scrubbing = false))
        assertEquals(500L, positionPollMs(false, controlsVisible = false, captionsOn = false, scrubbing = true))
        assertEquals(1_000L, positionPollMs(false, controlsVisible = false, captionsOn = false, scrubbing = false))
        assertEquals(1_000L, positionPollMs(true, controlsVisible = true, captionsOn = false, scrubbing = false))
        assertEquals(2_000L, positionPollMs(true, controlsVisible = false, captionsOn = false, scrubbing = false))
    }

    @Test fun shortsPrefetchShrinksUnderSaver() {
        assertEquals(8, shortsPrefetchCount(powerSaver = false))
        assertEquals(3, shortsPrefetchCount(powerSaver = true))
    }
}
