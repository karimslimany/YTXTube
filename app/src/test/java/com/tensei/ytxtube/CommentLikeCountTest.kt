package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Test

class CommentLikeCountTest {
    @Test fun ownLikeAlreadyCountedByServerIsNotDoubleCounted() {
        // Server count 10 already includes our like; still liked -> 10.
        assertEquals(10, commentLikeCount(serverLikes = 10, serverLiked = true, likedNow = true))
        // Unliking drops it to 9.
        assertEquals(9, commentLikeCount(serverLikes = 10, serverLiked = true, likedNow = false))
    }

    @Test fun newLikeAddsOneAndUnlikeReturnsToBaseline() {
        assertEquals(11, commentLikeCount(serverLikes = 10, serverLiked = false, likedNow = true))
        assertEquals(10, commentLikeCount(serverLikes = 10, serverLiked = false, likedNow = false))
    }

    @Test fun countNeverGoesNegative() {
        assertEquals(0, commentLikeCount(serverLikes = 0, serverLiked = true, likedNow = false))
    }
}
