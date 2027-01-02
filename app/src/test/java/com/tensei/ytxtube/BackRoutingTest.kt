package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackRoutingTest {

    @Test
    fun restoredTabNeverResurrectsShorts() {
        assertEquals(Tab.Home, restoredTab("Shorts"))
        assertEquals(Tab.Home, restoredTab(null))
        assertEquals(Tab.Home, restoredTab("Bogus"))
        assertEquals(Tab.Home, restoredTab("Home"))
        // Removed tabs migrate: Music -> Home, Library/Downloads -> You.
        assertEquals(Tab.Home, restoredTab("Music"))
        assertEquals(Tab.You, restoredTab("Library"))
        assertEquals(Tab.You, restoredTab("Downloads"))
        assertEquals(Tab.Subscriptions, restoredTab("Subscriptions"))
        assertEquals(Tab.You, restoredTab("You"))
    }

    @Test
    fun shortsBackGoesHomeOrClosesEntry() {
        assertEquals(ShortsBackAction.GoHome, shortsBackAction(Tab.Shorts, shortsEntryOpen = false))
        assertEquals(ShortsBackAction.CloseEntry, shortsBackAction(Tab.Shorts, shortsEntryOpen = true))
        assertEquals(ShortsBackAction.CloseEntry, shortsBackAction(Tab.Home, shortsEntryOpen = true))
        assertEquals(ShortsBackAction.None, shortsBackAction(Tab.Home, shortsEntryOpen = false))
        assertEquals(ShortsBackAction.None, shortsBackAction(Tab.You, shortsEntryOpen = false))
    }

    @Test
    fun mediaUserAgentIsOfficialAndroidClient() {
        // Media segments must be fetched as the same client identity the
        // stream URLs are minted for, not desktop Firefox.
        assertTrue(Net.MEDIA_USER_AGENT.startsWith("com.google.android.youtube/"))
        assertTrue(Net.MEDIA_USER_AGENT.contains(Net.YOUTUBE_ANDROID_VERSION))
        assertEquals(Net.YOUTUBE_ANDROID_UA, Net.MEDIA_USER_AGENT)
    }
}
