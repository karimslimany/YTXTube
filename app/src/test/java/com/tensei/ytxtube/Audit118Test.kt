package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Audit118Test {

    @Test fun signInHostAllowlist() {
        assertTrue(isTrustedSignInHost("accounts.google.com"))
        assertTrue(isTrustedSignInHost("myaccount.google.com"))
        assertTrue(isTrustedSignInHost("www.youtube.com"))
        assertTrue(isTrustedSignInHost("accounts.google.co.uk"))
        assertTrue(isTrustedSignInHost("accounts.google.dz"))
        assertFalse(isTrustedSignInHost("evil.google.com"))
        assertFalse(isTrustedSignInHost("accounts.google.evil.com"))
        assertFalse(isTrustedSignInHost("accounts.google.xyz"))
        assertFalse(isTrustedSignInHost("youtube.com.evil.com"))
        assertFalse(isTrustedSignInHost("notyoutube.com"))
    }

    @Test fun muxBufferGrowsForLargeKeyframes() {
        assertEquals(1024 * 1024, muxBufferCapacity(1024 * 1024, 500_000))
        assertTrue(muxBufferCapacity(1024 * 1024, 6L * 1024 * 1024) >= 6 * 1024 * 1024)
        assertEquals(64 * 1024 * 1024, muxBufferCapacity(1024, 500L * 1024 * 1024))
    }

    @Test fun reorderWindowByteBounded() {
        assertFalse(reorderWindowFull(0, 0))
        assertTrue(reorderWindowFull(1, 64L * 1024 * 1024)) // one huge sample fills it: no more added
        assertTrue(reorderWindowFull(2, 32L * 1024 * 1024))
        assertTrue(reorderWindowFull(25, 1024))
        assertFalse(reorderWindowFull(24, 1024))
    }

    @Test fun thermalSevereStopsShortsPrefetch() {
        assertEquals(8, shortsPrefetchCount(powerSaver = false))
        assertEquals(3, shortsPrefetchCount(powerSaver = true))
        assertEquals(0, shortsPrefetchCount(powerSaver = true, thermalSevere = true))
        assertEquals(0, shortsPrefetchCount(powerSaver = false, thermalSevere = true))
    }
}
