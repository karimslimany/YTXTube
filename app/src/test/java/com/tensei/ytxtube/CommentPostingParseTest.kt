package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test


class CommentPostingParseTest {
    private val page = JSONObject(javaClass.classLoader!!.getResource("comments.json")!!.readText())

    @Test fun threadsMapToToolbarEntities() {
        val parsed = CommentPosting.parsePage(page)
        assertEquals(20, parsed.threadsWithToolbar.size)

        assertEquals(0, parsed.replyParams.size)
        assertNull(parsed.createComment)
    }

    @Test fun nextPageToken() {
        assertNotNull(CommentPosting.parsePage(page).next)
    }

    @Test fun loggedInLikeActionFromWrappedSurfaceAndCommentKey() {
        // Signed-in shape: no commentId on the view model, toolbar payload
        // wrapped, action nested under innertubeCommand's endpoint.
        val synthetic = JSONObject(
            """
            {"frameworkUpdates":{"entityBatchUpdate":{"mutations":[
              {"entityKey":"ck","payload":{"commentEntityPayload":{"properties":{"commentId":"abc123"}}}},
              {"entityKey":"tk","payload":{"engagementToolbarSurfaceEntityPayload":{
                "likeCommand":{"innertubeCommand":{"performCommentActionEndpoint":{"action":"LIKE_ACTION"}}},
                "unlikeCommand":{"innertubeCommand":{"performCommentActionEndpoint":{"action":"UNLIKE_ACTION"}}},
                "replyCommand":{"innertubeCommand":{"createCommentReplyEndpoint":{"createReplyParams":"REPLY_PARAMS"}}}
              }}}
            ]}},
             "commentViewModel":{"commentKey":"ck","toolbarSurfaceKey":"tk"}}
            """.trimIndent(),
        )
        val parsed = CommentPosting.parsePage(synthetic)
        assertEquals("LIKE_ACTION" to "UNLIKE_ACTION", parsed.likeActions["abc123"])
        assertEquals("REPLY_PARAMS", parsed.replyParams["abc123"])
    }
}
