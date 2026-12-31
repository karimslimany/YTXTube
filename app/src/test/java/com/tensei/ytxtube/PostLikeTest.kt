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

    @Test fun parseCommunityClickTrackingFromServiceEndpoint() {
        val root = JSONObject(
            """
            {"contents":[{"backstagePostRenderer":{
              "postId":"UgkxCt","authorText":{"simpleText":"Ch"},
              "contentText":{"simpleText":"hi"},"voteStatus":"INDIFFERENT",
              "actionButtons":{"commentActionButtonsRenderer":{
                "likeButton":{"toggleButtonRenderer":{"isToggled":false,
                  "defaultServiceEndpoint":{"clickTrackingParams":"ct-like","likeEndpoint":{
                    "status":"LIKE","target":{"postId":"UgkxCt"},"likeParams":"like-p"}},
                  "toggledServiceEndpoint":{"clickTrackingParams":"ct-remove","likeEndpoint":{
                    "status":"INDIFFERENT","target":{"postId":"UgkxCt"},"removeLikeParams":"remove-p"}}}},
                "dislikeButton":{"toggleButtonRenderer":{"isToggled":false,
                  "defaultServiceEndpoint":{"clickTrackingParams":"ct-dislike","likeEndpoint":{
                    "status":"DISLIKE","target":{"postId":"UgkxCt"},"dislikeParams":"dislike-p"}}}}
              }}
            }}]}
            """.trimIndent(),
        )
        val post = InnerTube.parseCommunity(root).posts.single()
        assertEquals("ct-like", post.likeClickTracking)
        assertEquals("ct-dislike", post.dislikeClickTracking)
        assertEquals("ct-remove", post.removeClickTracking)
    }

    @Test fun identityDelegationTokenNotChannelId() {
        // Delegation must come from datasyncIdToken/pageIdToken, never the
        // UC… browse id (sending that as onBehalfOfUser breaks writes).
        val menu = JSONObject(
            """
            {"contents":[
              {"accountItem":{"accountName":{"simpleText":"Main"},
                "channelHandle":{"simpleText":"@main"},"isSelected":true,
                "serviceEndpoint":{"browseEndpoint":{"browseId":"UCmainchannel0000000000"}},
                "selectActiveIdentityEndpoint":{"supportedTokens":[
                  {"datasyncIdToken":{"datasyncIdToken":"111||222"}}]}}},
              {"accountItem":{"accountName":{"simpleText":"Brand"},
                "channelHandle":{"simpleText":"@brand"},"isSelected":false,
                "serviceEndpoint":{"browseEndpoint":{"browseId":"UCbrandchannel000000000"}},
                "selectActiveIdentityEndpoint":{"supportedTokens":[
                  {"pageIdToken":{"pageId":"333"}}]}}},
              {"accountItem":{"accountName":{"simpleText":"NoToken"},
                "serviceEndpoint":{"browseEndpoint":{"browseId":"UCnotoken0000000000000"}}}}
            ]}
            """.trimIndent(),
        )
        val identities = Account.parseIdentities(menu)
        assertEquals(2, identities.size)
        assertEquals("111||222", identities[0].pageId)
        assertEquals("333", identities[1].pageId)
    }

    @Test fun innertubeHttpErrorKeepsServerReason() {
        val msg = innertubeHttpError(
            400,
            "{\"error\":{\"code\":400,\"message\":\"Invalid target\",\"status\":\"INVALID_ARGUMENT\"}}",
        )
        assertTrue(msg!!.contains("400"))
        assertTrue(msg.contains("INVALID_ARGUMENT"))
        assertTrue(msg.contains("Invalid target"))
        assertNull(innertubeHttpError(500, "not json"))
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

    @Test fun postLikeAttemptsOrderAndDedupe() {
        val post = CommunityPost(
            id = "Ugkx1", author = "A", avatar = null, text = "t", image = null,
            published = null, likes = "3",
            likeTarget = """{"postId":"Ugkx1"}""",
            likeParams = "like-p", dislikeParams = "dislike-p", removeLikeParams = "remove-p",
        )
        val attempts = postLikeAttempts(post, LikeStatus.Like)
        val labels = attempts.map { it.label }
        // Reference WEB shape first; no delegation/feedback/action on this
        // post, so those variants are absent. Renderer target == postId
        // target, so web-postid/web-postid-nop duplicates collapse.
        assertEquals(
            listOf("web", "android", "android-nop", "web-status", "web-pkey", "web-nop"),
            labels,
        )
        assertEquals("like-p", attempts[0].body.optString("params"))
        assertEquals("like/like", attempts[0].endpoint)
        assertEquals("ANDROID", attempts[1].clientName)
        assertFalse(attempts[2].body.has("params"))
        assertEquals("LIKE", attempts[3].body.optString("status"))
        assertEquals("like-p", attempts[4].body.optString("likeParams"))
        // Other statuses' params are never retried on the like endpoint.
        assertTrue(attempts.none { it.body.toString().contains("dislike-p") })
        assertTrue(attempts.none { it.body.toString().contains("remove-p") })
    }

    @Test fun postLikeAttemptsIdentityAndRendererEndpoints() {
        val post = CommunityPost(
            id = "Ugkx2", author = "A", avatar = null, text = "t", image = null,
            published = null, likes = "3",
            likeParams = "like-p",
            likeAction = "act-like", likeFeedbackToken = "fb-like",
        )
        val labels = postLikeAttempts(
            post, LikeStatus.Like, hasDelegation = true, delegationHasSeparator = true,
        ).map { it.label }
        assertEquals(
            listOf(
                "web", "pca", "fb", "web-noid", "web-half", "web-fullhdr",
                "android", "android-nop", "web-status", "web-pkey", "web-nop",
            ),
            labels,
        )
        val attempts = postLikeAttempts(
            post, LikeStatus.Like, hasDelegation = true, delegationHasSeparator = true,
        )
        assertEquals("comment/perform_comment_action", attempts[1].endpoint)
        assertEquals("act-like", attempts[1].body.getJSONArray("actions").optString(0))
        assertEquals("feedback", attempts[2].endpoint)
        assertEquals(PostIdentityMode.None, attempts[3].identityMode)
        assertEquals(PostIdentityMode.PageHalf, attempts[4].identityMode)
        assertEquals(PostIdentityMode.FullHeader, attempts[5].identityMode)
    }

    @Test fun parseCommunityActionAndFeedbackEndpoints() {
        val root = JSONObject(
            """
            {"contents":[{"backstagePostRenderer":{
              "postId":"UgkxFb","authorText":{"simpleText":"Ch"},
              "contentText":{"simpleText":"hi"},"voteStatus":"INDIFFERENT",
              "actionButtons":{"commentActionButtonsRenderer":{
                "likeButton":{"toggleButtonRenderer":{"isToggled":false,
                  "defaultServiceEndpoint":{"feedbackEndpoint":{"feedbackToken":"fb-like"}},
                  "toggledServiceEndpoint":{"performCommentActionEndpoint":{"action":"act-remove"}}}},
                "dislikeButton":{"toggleButtonRenderer":{"isToggled":false,
                  "defaultServiceEndpoint":{"performCommentActionEndpoint":{"action":"act-dislike"}}}}
              }}
            }}]}
            """.trimIndent(),
        )
        val post = InnerTube.parseCommunity(root).posts.single()
        assertEquals("fb-like", post.likeFeedbackToken)
        assertEquals("act-remove", post.removeAction)
        assertEquals("act-dislike", post.dislikeAction)
    }
}
