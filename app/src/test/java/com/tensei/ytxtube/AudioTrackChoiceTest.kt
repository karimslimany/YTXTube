package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #57: Original must win unless a dub was explicitly picked. */
class AudioTrackChoiceTest {
    private data class Track(val key: String, val original: Boolean)

    private val tracks = listOf(
        Track("id:en-dub", original = false),
        Track("id:original", original = true),
        Track("id:ar-dub", original = false),
    )

    private fun choose(wanted: String?) =
        chooseAudioTrack(tracks, wanted, keyOf = { it.key }, isOriginal = { it.original })

    @Test fun noPickPlaysOriginalNotEnglishDub() {
        assertEquals("id:original", choose(null)?.key)
    }

    @Test fun explicitDubPlaysThatDub() {
        assertEquals("id:ar-dub", choose("id:ar-dub")?.key)
    }

    @Test fun stalePickFallsBackToOriginal() {
        assertEquals("id:original", choose("id:fr-dub")?.key)
    }

    @Test fun oldKeyFormatWithItagSuffixStillMatches() {
        assertEquals("id:en-dub", choose("id:en-dub|251")?.key)
    }

    @Test fun noTracksNoAudio() {
        assertNull(chooseAudioTrack(emptyList<Track>(), null, keyOf = { it.key }, isOriginal = { it.original }))
    }
}
