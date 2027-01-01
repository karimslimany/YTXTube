package com.tensei.ytxtube

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap











object CommentFeed {
    suspend fun first(videoId: String): CommentsPage = withContext(Dispatchers.IO) {
        var token: String? = null
        InnerTube.postAny("next", JSONObject().put("videoId", videoId)).forEachObject { obj ->
            if (token == null && obj.optString("sectionIdentifier") == "comment-item-section") {
                token = obj.collectStrings("token").firstOrNull()
            }
        }

        val start = token ?: return@withContext CommentsPage(emptyList(), total = -1, disabled = true, next = null)
        val page = InnerTube.postAny("next", JSONObject().put("continuation", start))
        // Same JSON the list is built from, so like/reply actions are already known.
        CommentPosting.seed(videoId, page)
        parsePage(page)
    }


    suspend fun more(token: String, videoId: String? = null): CommentsPage = withContext(Dispatchers.IO) {
        val page = InnerTube.postAny("next", JSONObject().put("continuation", token))
        if (videoId != null) CommentPosting.seed(videoId, page)
        parsePage(page)
    }

    /** Post comments live on the post detail page, not the video comments path. */
    suspend fun postFirst(post: CommunityPost): CommentsPage = withContext(Dispatchers.IO) {
        // Some surfaces omit the reply button's detail endpoint; recover it
        // from the channel's community tab copy of the same post.
        var effective = post
        if (effective.detailId == null && effective.channelId != null) {
            runCatchingCancellable { InnerTube.channelCommunity(effective.channelId!!).posts }
                .getOrNull()?.firstOrNull { it.id == post.id && it.detailId != null }
                ?.let { effective = it }
        }
        val detailId = effective.detailId
            ?: throw IOException("Couldn't load post comments (no post detail endpoint).")
        val body = JSONObject().put("browseId", detailId)
        effective.detailParams?.let { body.put("params", it) }
        val root = InnerTube.postAny("browse", body)
        innertubeErrorMessage(root)?.let { throw IOException(it) }
        // The detail page may already carry the first comment threads.
        val inline = parsePage(root)
        if (inline.comments.isNotEmpty()) {
            CommentPosting.seed(post.id, root)
            return@withContext inline
        }
        var token: String? = null
        root.forEachObject { obj ->
            if (token == null && obj.optString("sectionIdentifier") == "comment-item-section") {
                token = obj.collectStrings("token").firstOrNull()
            }
        }
        if (token == null) {
            root.walk { key, obj ->
                if (token == null && key == "continuationItemRenderer") {
                    token = obj.collectStrings("token").firstOrNull()
                }
            }
        }
        val start = token ?: throw IOException("Couldn't load post comments (no comment section).")
        val page = InnerTube.postAny("browse", JSONObject().put("continuation", start))
        innertubeErrorMessage(page)?.let { throw IOException(it) }
        // Seed posting params from both responses: createCommentParams can
        // live in the detail header or the continuation header.
        CommentPosting.seed(post.id, root)
        CommentPosting.seed(post.id, page)
        parsePage(page)
    }

    suspend fun postMore(token: String, postId: String? = null): CommentsPage = withContext(Dispatchers.IO) {
        val page = InnerTube.postAny("browse", JSONObject().put("continuation", token))
        if (postId != null) CommentPosting.seed(postId, page)
        parsePage(page)
    }

    internal fun parsePage(page: JSONObject): CommentsPage {

        val entities = HashMap<String, JSONObject>()
        page.forEachObject { obj ->
            val key = obj.optString("entityKey")
            val payload = obj.optJSONObject("payload")
            if (key.isNotEmpty() && payload != null) entities[key] = payload
        }
        val comments = ArrayList<Comment>()
        var total = -1
        var next: String? = null
        page.walk { key, obj ->
            if (key != "reloadContinuationItemsCommand" && key != "appendContinuationItemsAction") return@walk
            val items = obj.optJSONArray("continuationItems") ?: return@walk
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                when {
                    // optJSONObject, never getJSONObject: server JSON is
                    // untrusted-shaped and a non-object value here must
                    // skip the item, not crash the whole page parse.
                    item.has("commentsHeaderRenderer") -> item.optJSONObject("commentsHeaderRenderer")?.text("countText")
                        ?.let { InnerTube.parseViews(it) }?.takeIf { it >= 0 }?.let { total = it.toInt() }
                    item.has("commentThreadRenderer") -> {
                        val thread = item.optJSONObject("commentThreadRenderer")
                        if (thread != null) {
                            val repliesToken = thread.optJSONObject("replies")?.collectStrings("token")?.firstOrNull()
                            thread.viewModel()?.let { vm -> parseComment(vm, entities, repliesToken)?.let(comments::add) }
                        }
                    }

                    item.has("commentViewModel") -> item.viewModel()?.let { vm -> parseComment(vm, entities, null)?.let(comments::add) }

                    item.has("continuationItemRenderer") -> item.collectStrings("token").firstOrNull()?.let { next = it }
                }
            }
        }

        val unique = comments.distinctBy { it.id }
        return CommentsPage(unique, total, disabled = false, next = next)
    }


    private fun JSONObject.viewModel(): JSONObject? {
        var found: JSONObject? = null
        walk { key, obj -> if (found == null && key == "commentViewModel" && obj.has("commentKey")) found = obj }
        return found
    }

    private fun parseComment(vm: JSONObject, entities: Map<String, JSONObject>, repliesToken: String?): Comment? {
        val entity = entities[vm.optString("commentKey")]?.optJSONObject("commentEntityPayload") ?: return null
        val props = entity.optJSONObject("properties") ?: return null
        val author = entity.optJSONObject("author")
        val toolbar = entity.optJSONObject("toolbar")
        val state = entities[vm.optString("toolbarStateKey")]?.optJSONObject("engagementToolbarStateEntityPayload")
        val replyCount = toolbar?.optString("replyCount")?.let { InnerTube.parseViews(it) }?.takeIf { it > 0 }?.toInt() ?: 0
        // likes is always the not-liked base; the row adds 1 when liked, so a
        // pre-liked comment must not carry its own +1 inside the base.
        val serverLiked = state?.optString("likeState") == "TOOLBAR_LIKE_STATE_LIKED"
        val notLiked = toolbar?.optString("likeCountNotliked")
            ?.let { InnerTube.parseViews(it) }?.takeIf { it >= 0 }?.toInt()
        val likedCount = toolbar?.optString("likeCountLiked")
            ?.let { InnerTube.parseViews(it) }?.takeIf { it >= 0 }?.toInt()
        val likesBase = when {
            notLiked != null -> notLiked
            likedCount != null && serverLiked -> (likedCount - 1).coerceAtLeast(0)
            likedCount != null -> likedCount
            else -> 0
        }
        val authorName = author?.optString("displayName")?.ifBlank { null }
            ?: author?.optString("name")?.ifBlank { null }
            ?: author?.optString("channelName")?.ifBlank { null }
            ?: author?.text("displayName")
            ?: ""
        val avatarUrl = author?.optString("avatarThumbnailUrl")?.ifBlank { null }
            ?: author?.optJSONObject("avatar")?.collectStrings("url")?.firstOrNull()
            ?: author?.collectStrings("avatarThumbnailUrl")?.firstOrNull()
        return Comment(
            id = props.optString("commentId").ifBlank { vm.optString("commentId") }.ifBlank { return null },
            author = authorName,
            channelId = author?.optString("channelId")?.takeIf { it.startsWith("UC") },
            avatar = avatarUrl?.let { if (it.startsWith("//")) "https:$it" else it },
            text = props.optJSONObject("content")?.optString("content").orEmpty().trim(),
            likes = likesBase,
            ago = props.optString("publishedTime").ifBlank { null }?.let { I18n.translateTimeAgo(it) },
            pinned = vm.has("pinnedText") || props.has("pinnedText"),
            hearted = state?.optString("heartState") == "TOOLBAR_HEART_STATE_HEARTED",
            replyCount = replyCount,
            repliesToken = repliesToken?.takeIf { replyCount > 0 },
            liked = serverLiked,
        )
    }
}







object ChannelNames {

    val known = mutableStateMapOf<String, String>()

    private val asked = ConcurrentHashMap.newKeySet<String>()
    private val gate = Semaphore(4)
    private val TITLE = Regex("<title>([^<]*)</title>")
    private const val HEAD_BYTES = 4096L
    private const val MAX_CACHE = 500

    fun resolve(scope: CoroutineScope, channelIds: Collection<String>) {
        if (asked.size > MAX_CACHE) asked.clear()
        channelIds.filter { it !in known && asked.add(it) }.forEach { id ->
            scope.launch {
                val result = gate.withPermit {
                    withContext(Dispatchers.IO) { runCatching { fetch(id) } }
                }
                result.onSuccess {
                    if (it != null) {
                        if (known.size >= MAX_CACHE) known.remove(known.keys.first())
                        known[id] = it
                    }
                }.onFailure { err ->
                    asked.remove(id)
                    if (err is CancellationException) throw err
                }
            }
        }
    }

    private fun fetch(channelId: String): String? {
        val url = "https://www.youtube.com/feeds/videos.xml".toHttpUrl()
            .newBuilder()
            .addQueryParameter("channel_id", channelId)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", Net.USER_AGENT)
            .build()
        Net.client.newCall(request).execute().use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw IOException("feed ${r.code}")
            val source = r.body?.source() ?: return null
            source.request(HEAD_BYTES)
            return parseTitle(source.buffer.readByteString(minOf(source.buffer.size, HEAD_BYTES)).utf8())
        }
    }

    internal fun parseTitle(xml: String): String? = TITLE.find(xml)?.groupValues?.get(1)?.let(::unescape)?.trim()?.ifBlank { null }

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")
}


fun Comment.displayName(): String = name ?: channelId?.let { ChannelNames.known[it] } ?: author


object ChannelAvatars {
    val known = mutableStateMapOf<String, String>()
    private val asked = ConcurrentHashMap.newKeySet<String>()
    private val gate = Semaphore(4)
    private const val MAX_CACHE = 500

    fun resolve(scope: CoroutineScope, videos: List<VideoItem>, seed: Map<String, String?> = emptyMap()) {
        if (asked.size > MAX_CACHE) asked.clear()
        seed.forEach { (id, url) ->
            url?.let {
                if (known.size >= MAX_CACHE) known.remove(known.keys.first())
                known[id] = normalizeChannelAvatarUrl(it)
            }
        }
        val need = videos.filter { it.avatar == null }.mapNotNull { it.channelId() }.toSet()
        need.filter { it !in known && asked.add(it) }.forEach { id ->
            scope.launch {
                val result = gate.withPermit {
                    withContext(Dispatchers.IO) { runCatching { InnerTube.channelAvatarUrl(id) } }
                }
                result.onSuccess { url ->
                    if (url != null) {
                        if (known.size >= MAX_CACHE) known.remove(known.keys.first())
                        known[id] = url
                    }
                }.onFailure { err ->
                    asked.remove(id)
                    if (err is CancellationException) throw err
                }
            }
        }
    }
}
