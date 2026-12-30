package com.tensei.ytxtube

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class PostComments(val comments: List<Comment>, val next: String?, val createParams: String?)

object PostActions {
    /** Votes made in this session, so they survive scrolling. */
    val votes = mutableStateMapOf<String, Int>()

    suspend fun send(action: String) = withContext(Dispatchers.IO) {
        InnerTube.post("comment/perform_comment_action", JSONObject().put("actions", JSONArray().put(action)))
        Unit
    }

    suspend fun comments(post: CommunityPost, token: String? = null): PostComments = withContext(Dispatchers.IO) {
        val continuation = token ?: run {
            val id = post.detailId ?: throw IOException("Comments are not available for this post.")
            val root = InnerTube.postAny(
                "browse",
                JSONObject().put("browseId", id).put("params", post.detailParams),
            )
            var found: String? = null
            root.walk { key, obj ->
                if (found == null && key == "continuationItemRenderer") {
                    found = obj.collectStrings("token").firstOrNull()
                }
            }
            found ?: return@withContext PostComments(emptyList(), null, null)
        }
        val page = InnerTube.postAny("browse", JSONObject().put("continuation", continuation))
        val parsed = CommentFeed.parsePage(page)
        PostComments(parsed.comments, parsed.next, page.collectStrings("createCommentParams").firstOrNull())
    }

    suspend fun comment(params: String, text: String) = withContext(Dispatchers.IO) {
        val response = InnerTube.post(
            "comment/create_comment",
            JSONObject().put("commentText", text.trim()).put("createCommentParams", params),
        ).toString()
        if ("STATUS_FAILED" in response ||
            !("createCommentAction" in response || "STATUS_SUCCEEDED" in response)
        ) {
            throw IOException("YouTube didn't accept the comment.")
        }
    }
}
