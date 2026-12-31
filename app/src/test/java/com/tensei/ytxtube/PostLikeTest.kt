package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PostLikeTest {
    @Test fun voteStatusParsing() {
        assertEquals(LikeStatus.Like, parsePostVoteStatus("LIKE", false, false))
        assertEquals(LikeStatus.Dislike, parsePostVoteStatus("DISLIKE", false, false))
        assertEquals(LikeStatus.None, parsePostVoteStatus("INDIFFERENT", true, true))
        // Missing voteStatus falls back to the toggle buttons' isToggled.
        assertEquals(LikeStatus.Like, parsePostVoteStatus(null, true, false))
        assertEquals(LikeStatus.Dislike, parsePostVoteStatus("", false, true))
        assertEquals(LikeStatus.None, parsePostVoteStatus(null, false, false))
    }

    @Test fun voteTransitions() {
        assertEquals(LikeStatus.Like, postVoteTransition(LikeStatus.None, LikeStatus.Like))
        assertEquals(LikeStatus.None, postVoteTransition(LikeStatus.Like, LikeStatus.Like))
        assertEquals(LikeStatus.Dislike, postVoteTransition(LikeStatus.Like, LikeStatus.Dislike))
        assertEquals(LikeStatus.Like, postVoteTransition(LikeStatus.Dislike, LikeStatus.Like))
        assertEquals(LikeStatus.None, postVoteTransition(LikeStatus.Dislike, LikeStatus.Dislike))
    }

    @Test fun voteEndpoints() {
        assertEquals("like/like", postLikeEndpoint(LikeStatus.Like))
        assertEquals("like/dislike", postLikeEndpoint(LikeStatus.Dislike))
        assertEquals("like/removelike", postLikeEndpoint(LikeStatus.None))
    }

    @Test fun likeCountAdjustment() {
        assertEquals("4", adjustedPostLikeCount("3", 1))
        assertEquals("2", adjustedPostLikeCount("3", -1))
        assertEquals("", adjustedPostLikeCount("1", -1))
        assertEquals("1", adjustedPostLikeCount(null, 1))
        assertNull(adjustedPostLikeCount(null, -1))
        assertEquals("1000", adjustedPostLikeCount("999", 1))
        // Formatted counts are left exactly as the server sent them.
        assertEquals("1.2K", adjustedPostLikeCount("1.2K", 1))
        assertEquals("135K", adjustedPostLikeCount("135K", -1))
    }

    @Test fun parseCommunityVoteStateAndEndpoints() {
        val root = JSONObject(
            """
            {"contents":[{"backstagePostRenderer":{
              "postId":"UgkxTestPost",
              "authorText":{"simpleText":"Channel"},
              "contentText":{"simpleText":"hello"},
              "voteCount":{"simpleText":"3"},
              "voteStatus":"LIKE",
              "actionButtons":{"commentActionButtonsRenderer":{
                "likeButton":{"toggleButtonRenderer":{
                  "isToggled":true,
                  "defaultServiceEndpoint":{"likeEndpoint":{
                    "status":"LIKE","target":{"postId":"UgkxTestPost"},"likeParams":"like-p"}},
                  "toggledServiceEndpoint":{"likeEndpoint":{
                    "status":"INDIFFERENT","target":{"postId":"UgkxTestPost"},"likeParams":"remove-p"}}
                }},
                "dislikeButton":{"toggleButtonRenderer":{
                  "isToggled":false,
                  "defaultServiceEndpoint":{"likeEndpoint":{
                    "status":"DISLIKE","target":{"postId":"UgkxTestPost"},"likeParams":"dislike-p"}},
                  "toggledServiceEndpoint":{"likeEndpoint":{
                    "status":"INDIFFERENT","target":{"postId":"UgkxTestPost"},"likeParams":"remove-p"}}
                }}
              }}
            }}]}
            """.trimIndent(),
        )
        val post = InnerTube.parseCommunity(root).posts.single()
        assertEquals(LikeStatus.Like, post.voteStatus)
        assertEquals("like-p", post.likeParams)
        assertEquals("dislike-p", post.dislikeParams)
        assertEquals("remove-p", post.removeLikeParams)
        assertEquals("UgkxTestPost", JSONObject(post.likeTarget!!).optString("postId"))
    }

    @Test fun parseCommunityAnonymousHasNoEndpoints() {
        val root = JSONObject(
            """
            {"contents":[{"backstagePostRenderer":{
              "postId":"UgkxAnonPost",
              "authorText":{"simpleText":"Channel"},
              "contentText":{"simpleText":"hello"},
              "voteCount":{"simpleText":"135K"},
              "voteStatus":"INDIFFERENT",
              "actionButtons":{"commentActionButtonsRenderer":{
                "likeButton":{"toggleButtonRenderer":{
                  "isToggled":false,
                  "defaultNavigationEndpoint":{"signInEndpoint":{}}
                }},
                "dislikeButton":{"toggleButtonRenderer":{"isToggled":false}}
              }}
            }}]}
            """.trimIndent(),
        )
        val post = InnerTube.parseCommunity(root).posts.single()
        assertEquals(LikeStatus.None, post.voteStatus)
        assertNull(post.likeTarget)
        assertNull(post.likeParams)
    }
}
