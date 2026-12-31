package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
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

    @Test fun postVotesStoreSurvivesStalePost() {
        PostVotes.clearForTest()
        val post = CommunityPost("UgkxStore", "Ch", null, "hi", null, null, "3")
        // Seeds from server state on the post.
        assertEquals(PostVoteState(LikeStatus.None, "3"), PostVotes.stateFor(post))
        // A press updates the store; the stale post object (voteStatus
        // None, as in the feed list after card disposal) must not win.
        PostVotes.update(post.id, PostVoteState(LikeStatus.Like, "4"))
        assertEquals(PostVoteState(LikeStatus.Like, "4"), PostVotes.stateFor(post))
        // Rollback restores only when the optimistic state is still current.
        val optimistic = PostVoteState(LikeStatus.Like, "4")
        val before = PostVoteState(LikeStatus.None, "3")
        assertTrue(PostVotes.rollbackIfCurrent(post.id, optimistic, before))
        assertEquals(before, PostVotes.stateFor(post))
        PostVotes.update(post.id, PostVoteState(LikeStatus.Dislike, "3"))
        assertFalse(PostVotes.rollbackIfCurrent(post.id, optimistic, before))
        assertEquals(LikeStatus.Dislike, PostVotes.stateFor(post).vote)
        PostVotes.clearForTest()
    }

    @Test fun postLikeRequestBodyShape() {
        val post = CommunityPost(
            "UgkxBody", "Ch", null, "hi", null, null, "3",
            likeTarget = "{\"postId\":\"UgkxBody\"}",
            likeParams = "like-p", dislikeParams = "dislike-p", removeLikeParams = "remove-p",
        )
        val like = postLikeRequestBody(post, LikeStatus.Like)
        assertEquals("UgkxBody", like.getJSONObject("target").optString("postId"))
        assertEquals("like-p", like.optString("params"))
        assertEquals("dislike-p", postLikeRequestBody(post, LikeStatus.Dislike).optString("params"))
        assertEquals("remove-p", postLikeRequestBody(post, LikeStatus.None).optString("params"))
        // No renderer target: fall back to postId target, no params field.
        val bare = CommunityPost("UgkxBare", "Ch", null, "hi", null, null, null)
        val body = postLikeRequestBody(bare, LikeStatus.Like)
        assertEquals("UgkxBare", body.getJSONObject("target").optString("postId"))
        assertFalse(body.has("params"))
    }

    @Test fun innertubeErrorPayloadDetected() {
        assertNull(innertubeErrorMessage(JSONObject("{}")))
        assertNull(innertubeErrorMessage(JSONObject("{\"actions\":[]}")))
        val msg = innertubeErrorMessage(
            JSONObject("{\"error\":{\"code\":400,\"message\":\"bad target\",\"status\":\"INVALID_ARGUMENT\"}}"),
        )
        assertTrue(msg!!.contains("bad target"))
    }

    @Test fun parseCommunityAllParamsOnOneEndpointAndIdFromTarget() {
        // Real likeEndpoint objects can carry like/dislike/remove params
        // together; renderer without postId takes the id from the target.
        val root = JSONObject(
            """
            {"contents":[{"backstagePostRenderer":{
              "authorText":{"simpleText":"Channel"},
              "contentText":{"simpleText":"hello"},
              "voteCount":{"simpleText":"3"},
              "voteStatus":"INDIFFERENT",
              "actionButtons":{"commentActionButtonsRenderer":{
                "likeButton":{"toggleButtonRenderer":{
                  "isToggled":false,
                  "defaultServiceEndpoint":{"likeEndpoint":{
                    "status":"LIKE","target":{"postId":"UgkxFromTarget"},
                    "likeParams":"like-p","dislikeParams":"dislike-p","removeLikeParams":"remove-p"}}
                }},
                "dislikeButton":{"toggleButtonRenderer":{"isToggled":false}}
              }}
            }}]}
            """.trimIndent(),
        )
        val post = InnerTube.parseCommunity(root).posts.single()
        assertEquals("UgkxFromTarget", post.id)
        assertEquals("like-p", post.likeParams)
        assertEquals("dislike-p", post.dislikeParams)
        assertEquals("remove-p", post.removeLikeParams)
    }

    @Test fun mergeLikeEndpointParamsToggleStyle() {
        // Toggle endpoints reuse likeParams for their own status; those
        // must land in their own slots and never overwrite like params.
        var slots = Triple<String?, String?, String?>(null, null, null)
        for (json in listOf(
            "{\"status\":\"LIKE\",\"likeParams\":\"like-p\"}",
            "{\"status\":\"INDIFFERENT\",\"likeParams\":\"remove-p\"}",
            "{\"status\":\"DISLIKE\",\"likeParams\":\"dislike-p\"}",
            "{\"status\":\"INDIFFERENT\",\"likeParams\":\"remove-p\"}",
        )) {
            slots = mergeLikeEndpointParams(slots.first, slots.second, slots.third, JSONObject(json))
        }
        assertEquals(Triple("like-p", "dislike-p", "remove-p"), slots)
    }

    @Test fun parseCommunityAuthorChannelAndDirectActionButtons() {
        // Home-style surface: buttons directly under actionButtons (no
        // commentActionButtonsRenderer wrapper), authorEndpoint carries UC id.
        val root = JSONObject(
            """
            {"contents":[{"backstagePostRenderer":{
              "postId":"UgkxHomePost",
              "authorText":{"simpleText":"Zain"},
              "authorEndpoint":{"browseEndpoint":{"browseId":"UCQ35elKf2ndnqK_ge4BywFw"}},
              "contentText":{"simpleText":"hello"},
              "voteCount":{"simpleText":"3"},
              "voteStatus":"INDIFFERENT",
              "actionButtons":{
                "likeButton":{"toggleButtonRenderer":{
                  "isToggled":false,
                  "defaultServiceEndpoint":{"likeEndpoint":{
                    "status":"LIKE","target":{"postId":"UgkxHomePost"},"likeParams":"like-p","removeLikeParams":"remove-p"}},
                  "toggledServiceEndpoint":{"likeEndpoint":{
                    "status":"INDIFFERENT","target":{"postId":"UgkxHomePost"},"removeLikeParams":"remove-p"}}
                }},
                "replyButton":{"buttonRenderer":{"text":{"simpleText":"1"},
                  "navigationEndpoint":{"browseEndpoint":{"browseId":"FEpost_detail","params":"detail-p"}}}}
              }
            }}]}
            """.trimIndent(),
        )
        val post = InnerTube.parseCommunity(root).posts.single()
        assertEquals("UCQ35elKf2ndnqK_ge4BywFw", post.channelId)
        assertEquals("like-p", post.likeParams)
        assertEquals("remove-p", post.removeLikeParams)
        assertEquals("FEpost_detail", post.detailId)
        assertEquals(LikeStatus.None, post.voteStatus)
    }

    @Test fun postLikeAttemptBodiesOrderAndDedupe() {
        val post = CommunityPost(
            id = "Ugkx1", author = "A", avatar = null, text = "t", image = null,
            published = null, likes = "3",
            likeTarget = """{"postId":"Ugkx1"}""",
            likeParams = "like-p", dislikeParams = "dislike-p", removeLikeParams = "remove-p",
        )
        val bodies = postLikeAttemptBodies(post, LikeStatus.Like)
        // renderer target == postId target, so duplicates collapse:
        // {postId}+like-p, {postId}, {postId}+dislike-p, {postId}+remove-p
        assertEquals(4, bodies.size)
        assertEquals("like-p", bodies[0].optString("params"))
        assertEquals("Ugkx1", bodies[0].getJSONObject("target").optString("postId"))
        assertFalse(bodies[1].has("params"))
        assertEquals("dislike-p", bodies[2].optString("params"))
        assertEquals("remove-p", bodies[3].optString("params"))
    }
}
