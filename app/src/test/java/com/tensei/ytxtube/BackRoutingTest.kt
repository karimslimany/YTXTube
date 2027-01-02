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
    fun mediaUserAgentRevertedInnerTubeKeptCurrent() {
        // 2.3.6.125: media segment requests go back to the pre-2.3.6.117
        // desktop UA; InnerTube ANDROID contexts keep the current
        // official client version.
        assertEquals(Net.USER_AGENT, Net.MEDIA_USER_AGENT)
        assertTrue(Net.YOUTUBE_ANDROID_UA.startsWith("com.google.android.youtube/"))
        assertTrue(Net.YOUTUBE_ANDROID_UA.contains(Net.YOUTUBE_ANDROID_VERSION))
    }
}
