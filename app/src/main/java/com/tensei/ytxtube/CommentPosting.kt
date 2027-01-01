package com.tensei.ytxtube

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException











object CommentPosting {
    private class VideoParams(
        var createComment: String? = null,
        val reply: MutableMap<String, String> = HashMap(),

        val like: MutableMap<String, Pair<String?, String?>> = HashMap(),
        var next: String? = null,
        var started: Boolean = false,
    )

    private const val MAX_CACHE = 40
    private const val MAX_COMMENT_CHARS = 10_000
    private const val MAX_PAGES = 8

    private val cache = object : LinkedHashMap<String, VideoParams>(MAX_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VideoParams>?): Boolean =
            size > MAX_CACHE
    }
    private val lock = Mutex()

    /** Seeds posting/like/reply params from an already-fetched comments page (posts). */
    fun seed(id: String, page: JSONObject) {
        val parsed = parsePage(page)
        val vp = synchronized(cache) { cache.getOrPut(id) { VideoParams() } }
        // Same monitor loadPage uses: seed runs outside the global mutex
        // and must not mutate the HashMaps concurrently with it.
        synchronized(vp) {
            vp.started = true
            if (vp.createComment == null) vp.createComment = parsed.createComment
            vp.reply.putAll(parsed.replyParams)
            vp.like.putAll(parsed.likeActions)
            if (vp.next == null) vp.next = parsed.next
        }
    }

    fun forget(videoId: String) {
        synchronized(cache) { cache.remove(videoId) }
    }

    /** Params are bound to the account/identity that fetched them. */
    fun forgetAll() {
        synchronized(cache) { cache.clear() }
    }

    // Every VideoParams field/map access goes through the vp monitor:
    // seed() mutates from comment-feed threads while comment/reply/like
    // read under the global mutex, and unsynchronized HashMap access
    // across those threads is a data race.
    private fun <T> VideoParams.sync(block: (VideoParams) -> T): T =
        synchronized(this) { block(this) }

    private fun getOrCreate(videoId: String): VideoParams =
        synchronized(cache) { cache.getOrPut(videoId) { VideoParams() } }

    suspend fun comment(videoId: String, text: String) = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.isEmpty() || clean.length > MAX_COMMENT_CHARS) {
            throw IOException("Comment text is empty or too long.")
        }
        Account.refreshConfigIfStale()
        val params = lock.withLock {
            val vp = getOrCreate(videoId)
            if (vp.sync { !it.started }) loadFirstPage(videoId, vp)
            vp.sync { it.createComment }
        } ?: throw IOException("Comments are turned off or can't be posted on this video.")
        checkPosted(
            InnerTube.post("comment/create_comment", JSONObject().put("commentText", clean).put("createCommentParams", params), allowAuthRetry = false),
        )
    }

    suspend fun reply(videoId: String, threadId: String, text: String) = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.isEmpty() || clean.length > MAX_COMMENT_CHARS) {
            throw IOException("Reply text is empty or too long.")
        }
        val params = lock.withLock {
            val vp = getOrCreate(videoId)
            if (vp.sync { !it.started }) loadFirstPage(videoId, vp)
            var pages = 1
            while (pages < MAX_PAGES) {
                val token = vp.sync { if (it.reply[threadId] == null) it.next else null } ?: break
                loadPage(vp, token)
                pages++
            }
            vp.sync { it.reply[threadId] }
        } ?: throw IOException("Couldn't find that comment to reply to. Try again.")
        checkPosted(
            InnerTube.post("comment/create_comment_reply", JSONObject().put("commentText", clean).put("createReplyParams", params), allowAuthRetry = false),
        )
    }

    suspend fun setLiked(videoId: String, commentId: String, liked: Boolean) = withContext(Dispatchers.IO) {
        Account.refreshConfigIfStale()
        val action = lock.withLock {
            val vp = getOrCreate(videoId)
            if (vp.sync { !it.started }) loadFirstPage(videoId, vp)
            fun pageUntilFound() {
                var pages = 1
                while (pages < MAX_PAGES) {
                    val token = vp.sync { if (it.like[commentId] == null) it.next else null } ?: break
                    loadPage(vp, token)
                    pages++
                }
            }
            pageUntilFound()
            if (vp.sync { it.like[commentId] == null }) {
                vp.sync { it.like.clear(); it.next = null; it.started = false }
                loadFirstPage(videoId, vp)
                pageUntilFound()
            }
            val (likeAction, unlikeAction) = vp.sync { it.like[commentId] } ?: (null to null)
            if (liked) likeAction else unlikeAction
        } ?: throw IOException("Couldn't find like action for this comment. Scroll comments and try again.")
        checkAction(InnerTube.post("comment/perform_comment_action", JSONObject().put("actions", JSONArray().put(action)), allowAuthRetry = false))
        Unit
    }

    suspend fun deleteComment(commentId: String) = withContext(Dispatchers.IO) {
        val params = JSONObject().put("commentId", commentId)
        checkAction(InnerTube.post(
            "comment/perform_comment_action",
            JSONObject().put(
                "actions",
                JSONArray().put(
                    android.util.Base64.encodeToString(
                        params.toString().toByteArray(Charsets.UTF_8),
                        android.util.Base64.NO_WRAP,
                    ),
                ),
            ),
            allowAuthRetry = false,
        ))
        Unit
    }

    suspend fun editComment(videoId: String, commentId: String, newText: String) = withContext(Dispatchers.IO) {
        val clean = newText.trim()
        if (clean.isEmpty()) throw IOException("Comment text cannot be empty.")
        checkAction(InnerTube.post(
            "comment/update_comment",
            JSONObject()
                .put("commentText", clean)
                .put("updateCommentParams", commentId),
            allowAuthRetry = false,
        ))
        Unit
    }

    private fun loadFirstPage(videoId: String, vp: VideoParams) {
        vp.sync { it.started = true }
        try {
            val next = InnerTube.post("next", JSONObject().put("videoId", videoId))
            var token: String? = null
            next.forEachObject { obj ->
                if (token == null && obj.optString("sectionIdentifier") == "comment-item-section") {
                    token = obj.collectStrings("token").firstOrNull()
                }
            }
            token?.let { loadPage(vp, it) }
        } catch (t: Throwable) {
            vp.sync { it.started = false }
            throw t
        }
    }

    private fun loadPage(vp: VideoParams, token: String) {
        val parsed = parsePage(InnerTube.post("next", JSONObject().put("continuation", token)))
        synchronized(vp) {
            if (vp.createComment == null) vp.createComment = parsed.createComment
            vp.reply.putAll(parsed.replyParams)
            vp.like.putAll(parsed.likeActions)
            vp.next = parsed.next
        }
    }

    internal class ParsedPage(
        val createComment: String?,
        val replyParams: Map<String, String>,

        val threadsWithToolbar: Set<String>,
        val likeActions: Map<String, Pair<String?, String?>> = emptyMap(),
        val next: String?,
    )

    internal fun parsePage(page: JSONObject): ParsedPage {

        val entities = HashMap<String, JSONObject>()

        page.forEachObject { obj ->
            val key = obj.optString("entityKey")
            val payload = obj.optJSONObject("payload")
            if (key.isNotEmpty() && payload != null) entities[key] = payload
        }
        val replies = HashMap<String, String>()
        val toolbars = HashSet<String>()
        val likes = HashMap<String, Pair<String?, String?>>()
        page.walk { key, obj ->
            if (key != "commentViewModel") return@walk
            // Match CommentFeed: newer view models may carry only commentKey,
            // with the real id inside the comment entity's properties.
            val id = obj.optString("commentId").ifBlank {
                entities[obj.optString("commentKey")]
                    ?.optJSONObject("commentEntityPayload")
                    ?.optJSONObject("properties")
                    ?.optString("commentId")
                    .orEmpty()
            }.ifBlank { return@walk }
            // Exact surface only: a page-wide search could bind another
            // comment's toolbar, which is worse than failing. The payload is
            // wrapped in engagementToolbarSurfaceEntityPayload, so likeCommand
            // is not at its top level.
            val surface = entities[obj.optString("toolbarSurfaceKey")] ?: return@walk
            val toolbar = surface.optJSONObject("engagementToolbarSurfaceEntityPayload") ?: surface
            toolbars += id
            toolbar.collectStrings("createReplyParams").firstOrNull()?.let { replies[id] = it }
            val likeAction = findAction(toolbar, "likeCommand")
            val unlikeAction = findAction(toolbar, "unlikeCommand")
            if (likeAction != null || unlikeAction != null) likes[id] = likeAction to unlikeAction
        }


        var next: String? = null
        page.walk { key, obj ->
            if (key == "reloadContinuationItemsCommand" || key == "appendContinuationItemsAction") {
                val items = obj.optJSONArray("continuationItems") ?: return@walk
                if (!items.hasThreads()) return@walk
                items.optJSONObject(items.length() - 1)?.optJSONObject("continuationItemRenderer")
                    ?.collectStrings("token")?.firstOrNull()?.let { next = it }
            }
        }
        return ParsedPage(
            createComment = page.collectStrings("createCommentParams").firstOrNull(),
            replyParams = replies, threadsWithToolbar = toolbars, likeActions = likes, next = next,
        )
    }

    /** Action inside a toolbar command, direct or nested under innertubeCommand/endpoint. */
    private fun findAction(toolbar: JSONObject, name: String): String? {
        toolbar.optJSONObject(name)?.collectStrings("action")?.firstOrNull()?.let { return it }
        var found: String? = null
        toolbar.walk { key, obj ->
            if (found == null && key == name) found = obj.collectStrings("action").firstOrNull()
        }
        return found
    }

    private fun JSONArray.hasThreads() = (0 until length()).any { optJSONObject(it)?.has("commentThreadRenderer") == true }

    /** A 200 carrying an error payload is a refusal, not a success. */
    private fun checkAction(response: JSONObject) {
        val error = response.optJSONObject("error")
        if (error != null) {
            throw IOException(
                error.optString("message").ifBlank { "YouTube didn't accept that." },
            )
        }
        if ("STATUS_FAILED" in response.toString()) {
            throw IOException("YouTube didn't accept that.")
        }
    }

    private fun checkPosted(response: JSONObject) {
        val text = response.toString()
        if ("STATUS_FAILED" in text || !(text.contains("createCommentAction") || text.contains("createCommentReplyAction") || text.contains("STATUS_SUCCEEDED"))) {
            Log.w("YTXTube", "comment post was not accepted")
            throw IOException("YouTube didn't accept the comment.")
        }
    }
}
