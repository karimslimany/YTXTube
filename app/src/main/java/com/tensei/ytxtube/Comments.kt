package com.tensei.ytxtube

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch


/**
 * Displayed like count. [serverLikes] already includes the viewer's own
 * like when [serverLiked] is true, so only the delta from that baseline
 * is applied (adding 1 whenever liked double-counted an existing like).
 */
internal fun commentLikeCount(serverLikes: Int, serverLiked: Boolean, likedNow: Boolean): Int =
    (serverLikes + (if (likedNow) 1 else 0) - (if (serverLiked) 1 else 0)).coerceAtLeast(0)

@Stable
class CommentsState(private val scope: CoroutineScope) {
    var videoId: String? = null
        private set
    var comments by mutableStateOf<List<Comment>>(emptyList())
        private set
    var total by mutableStateOf(-1)
        private set
    var disabled by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    // Observable so the panel's load-more effect can key on it: a page
    // adding no new comments otherwise never retriggers the effect.
    var nextToken by mutableStateOf<String?>(null)
        private set
    val hasMore get() = nextToken != null
    /** Set only by a failed load-more, for the footer retry. */
    var loadMoreError by mutableStateOf<String?>(null)
        private set
    private var post: CommunityPost? = null
    // Bumped whenever the target video/post changes: blocking fetches can
    // return after a switch (even back to the same id), and stale pages,
    // rollbacks and loading flags must not land on the new target.
    private var generation = 0


    val replies = mutableStateMapOf<String, List<Comment>>()

    val liked = mutableStateMapOf<String, Boolean>()

    /** Whether the server count already included our like on arrival. */
    val serverLiked = mutableStateMapOf<String, Boolean>()


    fun toggleLike(comment: Comment, onError: (String) -> Unit) {
        val id = videoId ?: return
        if (!Account.signedIn) {
            onError("Sign in to like comments.")
            return
        }
        if (comment.id.startsWith("local-")) {
            onError("Refresh comments before liking a new comment.")
            return
        }
        val now = liked[comment.id] != true
        val wasDisliked = disliked[comment.id] == true
        liked[comment.id] = now
        if (now) disliked[comment.id] = false
        val gen = generation
        scope.launch {
            runCatching { CommentPosting.setLiked(id, comment.id, now) }
                .onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (gen == generation && videoId == id) {
                        liked[comment.id] = !now
                        if (now) disliked[comment.id] = wasDisliked
                        onError(likeErrorMessage(e))
                    }
                }
        }
    }

    private fun likeErrorMessage(e: Throwable): String = when (e) {
        is SessionRejectedException ->
            "YouTube rejected the session. Sign out and sign in again."
        is NotSignedInException ->
            "Sign in to like comments."
        else -> e.message?.takeIf { it.isNotBlank() }
            ?: "Couldn't like that comment. Try again."
    }
    val disliked = mutableStateMapOf<String, Boolean>()

    fun toggleDislike(comment: Comment) {
        // No comment-dislike API in this client: visual state only, and it
        // must not clear a real like on the server.
        val now = disliked[comment.id] != true
        disliked[comment.id] = now
    }

    fun deleteComment(comment: Comment, onError: (String) -> Unit) {
        val previous = comments
        val gen = generation
        val id = videoId
        comments = comments.filterNot { it.id == comment.id }
        if (comment.id.startsWith("local-")) return
        scope.launch {
            runCatching { CommentPosting.deleteComment(comment.id) }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    // Never roll back over a different video's comments.
                    if (gen == generation && videoId == id) {
                        comments = previous
                        onError(it.message ?: "Couldn't delete comment on YouTube.")
                    }
                }
        }
    }

    fun editComment(comment: Comment, newText: String, onError: (String) -> Unit) {
        val clean = newText.trim()
        if (clean.isEmpty()) return
        val id = videoId ?: return
        val previous = comments
        val gen = generation
        comments = comments.map { if (it.id == comment.id) it.copy(text = clean) else it }
        if (comment.id.startsWith("local-")) return
        scope.launch {
            runCatching { CommentPosting.editComment(id, comment.id, clean) }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    if (gen == generation && videoId == id) {
                        comments = previous
                        onError(it.message ?: "Couldn't edit comment on YouTube.")
                    }
                }
        }
    }

    val repliesLoading = mutableStateMapOf<String, Boolean>()

    private var job: Job? = null


    fun clearFor(id: String) {
        generation++
        job?.cancel()
        videoId = id
        comments = emptyList(); total = -1; disabled = false; error = null; nextToken = null; loadMoreError = null
        liked.clear(); disliked.clear(); serverLiked.clear()
        replies.clear(); repliesLoading.clear(); replyingTo = null; draft = ""; postError = null; posting = false
        loading = true
    }

    fun load(id: String) {
        val gen = ++generation
        post = null
        videoId = id
        replyingTo = null
        draft = ""
        postError = null
        posting = false
        comments = emptyList()
        total = -1
        disabled = false
        error = null
        nextToken = null
        loadMoreError = null
        replies.clear()
        repliesLoading.clear()
        liked.clear()
        disliked.clear()
        serverLiked.clear()
        loading = true
        job?.cancel()
        job = scope.launch {
            try {
                val page = CommentFeed.first(id)
                if (gen != generation || videoId != id) return@launch
                comments = page.comments
                total = page.total
                disabled = page.disabled
                nextToken = page.next
                arrived(page.comments)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (gen == generation && videoId == id) error = YouTube.friendlyError(t)
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    fun loadPost(post: CommunityPost) {
        val gen = ++generation
        this.post = post
        videoId = post.id
        replyingTo = null
        draft = ""
        postError = null
        posting = false
        comments = emptyList()
        total = post.comments?.let { InnerTube.parseViews(it) }?.takeIf { it >= 0 }?.toInt() ?: -1
        disabled = false
        error = null
        nextToken = null
        loadMoreError = null
        replies.clear()
        repliesLoading.clear()
        liked.clear()
        disliked.clear()
        serverLiked.clear()
        loading = true
        job?.cancel()
        job = scope.launch {
            try {
                val page = CommentFeed.postFirst(post)
                if (gen != generation || videoId != post.id) return@launch
                comments = page.comments
                if (page.total > 0) total = page.total
                disabled = false
                nextToken = page.next
                arrived(page.comments)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (gen == generation && videoId == post.id) error = YouTube.friendlyError(t)
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    fun retry() {
        val p = post
        if (p != null) loadPost(p) else videoId?.let { load(it) }
    }

    fun loadMore() {
        val id = videoId ?: return
        val page = nextToken ?: return
        if (loading) return
        loading = true
        loadMoreError = null
        val gen = generation
        val forPost = post
        job = scope.launch {
            try {
                val more = if (forPost != null) CommentFeed.postMore(page, forPost.id) else CommentFeed.more(page, id)
                if (gen != generation || videoId != id) return@launch
                val seen = comments.mapTo(HashSet()) { it.id }
                val added = more.comments.filter { seen.add(it.id) }
                comments = comments + added
                nextToken = nextPageToken(page, more.next, added.size)
                arrived(more.comments)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (gen == generation && videoId == id) {
                    error = YouTube.friendlyError(t)
                    loadMoreError = error
                }
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    fun loadReplies(comment: Comment) {
        val id = videoId ?: return
        val page = comment.repliesToken ?: return
        if (repliesLoading[comment.id] == true || replies.containsKey(comment.id)) return
        repliesLoading[comment.id] = true
        val gen = generation
        val forPost = post
        scope.launch {
            try {
                // Post comment threads answer on /browse, video threads on
                // /next — using the video path for a post returned nothing.
                val result = if (forPost != null) CommentFeed.postMore(page, forPost.id) else CommentFeed.more(page, id)
                if (gen == generation && videoId == id) {
                    replies[comment.id] = result.comments
                    arrived(result.comments)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Replies stay unloaded; tapping again retries.
            } finally {
                if (gen == generation) repliesLoading.remove(comment.id)
            }
        }
    }


    private fun arrived(page: List<Comment>) {
        page.forEach {
            // First sighting fixes the baseline; a duplicate in a later
            // page must not overwrite it or resurrect an undone like.
            if (it.id !in serverLiked) serverLiked[it.id] = it.liked
            if (it.liked && it.id !in liked) liked[it.id] = true
        }
        ChannelNames.resolve(scope, page.mapNotNullTo(LinkedHashSet()) { it.channelId })
    }

    fun hideReplies(comment: Comment) {
        replies.remove(comment.id)
    }



    var replyingTo by mutableStateOf<Comment?>(null)
    var draft by mutableStateOf("")
    var posting by mutableStateOf(false)
        private set
    var postError by mutableStateOf<String?>(null)

    fun startReply(comment: Comment) {
        replyingTo = comment

        if (comment.id.contains('.') && draft.isBlank()) draft = "${comment.author.trim()} "
    }

    fun post() {
        val id = videoId ?: return
        val text = draft.trim()
        if (text.isEmpty() || posting) return
        val target = replyingTo
        val threadId = target?.id?.substringBefore('.')
        val gen = generation
        posting = true
        postError = null
        scope.launch {
            runCatching {
                if (threadId == null) CommentPosting.comment(id, text) else CommentPosting.reply(id, threadId, text)
            }.onSuccess {
                // Posted to the previous video: don't insert it (or clear
                // the draft) in the video now on screen.
                if (gen != generation || videoId != id) return@onSuccess
                val profile = Account.profile
                val mine = Comment(
                    id = "local-${System.nanoTime()}",
                    author = profile?.handle ?: profile?.name ?: "You",
                    channelId = null,
                    name = profile?.name,
                    avatar = profile?.avatar,
                    text = text, likes = 0, ago = "just now",
                    pinned = false, hearted = false, replyCount = 0, repliesToken = null,
                )
                if (threadId == null) {
                    comments = listOf(mine) + comments
                    if (total >= 0) total += 1
                } else {
                    replies[threadId] = replies[threadId].orEmpty() + mine
                }
                draft = ""
                replyingTo = null
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                if (gen == generation && videoId == id) {
                    postError = it.message ?: "Couldn't post your comment."
                }
            }
            if (gen == generation) posting = false
        }
    }
}


@Composable
fun CommentsCard(state: CommentsState, onOpen: () -> Unit, live: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val first = state.comments.firstOrNull()
    Column(
        modifier = Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .pressable(
                enabled = live || state.comments.isNotEmpty() || (Account.signedIn && !state.disabled && !state.loading),
                pressedScale = 0.98f,
                onClick = onOpen,
            )
            .clip(shape)
            .background(c.surfaceContainerLow)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (live) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(c.error))
                Spacer(Modifier.width(6.dp))
            }
            Text(if (live) "Live chat" else "Comments", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            if (!live && state.total > 0) {
                Spacer(Modifier.width(6.dp))
                Text(formatCount(state.total.toLong()), color = c.onSurfaceVariant, fontWeight = FontWeight.Medium, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(4.dp))
        if (live) {
            Text(
                "Chat is live — tap to join the conversation.",
                color = c.onSurfaceVariant,
                fontSize = 12.sp,
            )
        } else {
            when {
                state.disabled -> Text("Comments are turned off for this video.", color = c.onSurfaceVariant, fontSize = 12.sp)
                first != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    ChannelAvatar(first.avatar, first.author, size = 22)
                    Spacer(Modifier.width(8.dp))
                    ContentText(
                        text = first.text,
                        color = c.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                state.loading -> CircularProgressIndicator(color = c.primary, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                state.error != null -> Text(state.error.orEmpty(), color = c.onSurfaceVariant, fontSize = 12.sp)
                else -> Text(if (Account.signedIn) "No comments yet. Add the first one." else "No comments yet.", color = c.onSurfaceVariant, fontSize = 12.sp)
            }
        }
    }
}








@Composable
fun CommentsPanel(
    state: CommentsState,
    partialTop: Dp,
    onClose: () -> Unit,
    creatorAvatar: String? = null,
    creatorName: String = "",
) {
    val c = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val fullPx = with(density) { (maxHeight - statusTop - 8.dp).toPx() }
        val partialPx = with(density) { (maxHeight - partialTop).toPx() }.coerceIn(fullPx * 0.35f, fullPx)
        val height = remember { Animatable(partialPx) }

        val slide = remember { Animatable(1f) }
        LaunchedEffect(Unit) { if (reduced) slide.snapTo(0f) else slide.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 550f)) }
        fun close() = scope.launch {
            if (!reduced) slide.animateTo(1f, tween(240, easing = Motion.Emphasized))
            onClose()
        }
        BackHandler { close() }
        fun dragBy(dy: Float): Float {
            val before = height.value
            val after = (before - dy).coerceIn(partialPx * 0.25f, fullPx)
            scope.launch { height.snapTo(after) }
            return before - after
        }
        fun settle(velocity: Float) {
            val h = height.value
            when {


                h < partialPx * 0.7f || velocity > 1200f && h < partialPx - 1f || velocity > 1800f && h <= partialPx + 1f -> close()
                velocity < -1200f -> scope.launch { height.animateTo(fullPx, spring(dampingRatio = 0.86f, stiffness = 550f)) }
                velocity > 1200f -> scope.launch { height.animateTo(partialPx, spring(dampingRatio = 0.86f, stiffness = 550f)) }
                else -> {
                    val target = if (h > (partialPx + fullPx) / 2f) fullPx else partialPx
                    scope.launch { height.animateTo(target, spring(dampingRatio = 0.86f, stiffness = 550f)) }
                }
            }
        }



        val listPull = remember(partialPx, fullPx) {
            object : NestedScrollConnection {
                var pulling = false
                var pullFrom = 0f

                fun pullBy(dy: Float): Float {
                    val before = height.value
                    val after = (before - dy).coerceIn(partialPx * 0.25f, pullFrom)
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { height.snapTo(after) }
                    return before - after
                }

                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (pulling && source == NestedScrollSource.UserInput && available.y < 0f) return Offset(0f, pullBy(available.y))
                    return Offset.Zero
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                    if (!pulling) { pulling = true; pullFrom = height.value }
                    return Offset(0f, pullBy(available.y))
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!pulling) return Velocity.Zero
                    pulling = false
                    settle(available.y)
                    return available
                }
            }
        }
        val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(with(density) { height.value.toDp() })
                .graphicsLayer { translationY = slide.value * size.height }
                .shadow(16.dp, shape, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.22f))
                .clip(shape)
                .background(c.surfaceContainerLow)

                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                .imePadding(),
        ) {

            Column(
                Modifier
                    .fillMaxWidth()
                    .draggable(
                        state = rememberDraggableState { dragBy(it) },
                        orientation = Orientation.Vertical,
                        onDragStopped = { v -> settle(v) },
                    ),
            ) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), Alignment.Center) {
                    Box(Modifier.size(width = 36.dp, height = 4.dp).clip(CircleShape).background(c.onSurfaceVariant.copy(alpha = 0.45f)))
                }
                Row(Modifier.padding(start = 20.dp, end = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(I18n.t("comments", "Comments"), fontFamily = RoundedHeavy, fontWeight = FontWeight.ExtraBold, fontSize = 21.sp)
                    if (state.total > 0) {
                        Spacer(Modifier.width(8.dp))
                        Text(formatCount(state.total.toLong()), color = c.onSurfaceVariant, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(44.dp).pressable { close() }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, "Close comments", tint = c.onSurfaceVariant)
                    }
                }
            }
            val list = rememberLazyListState()
            val nearEnd by remember {
                derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 4 }
            }
            // Keyed on size + token so an all-duplicate page still
            // advances; never auto-retries after a failed page.
            LaunchedEffect(nearEnd, state.comments.size, state.nextToken, state.loadMoreError) {
                if (nearEnd && state.loadMoreError == null) state.loadMore()
            }
            LazyColumn(state = list, modifier = Modifier.weight(1f).nestedScroll(listPull)) {
                items(state.comments, key = { it.id }) {
                    CommentRow(it, state, creatorAvatar, creatorName)
                }
                if (state.loadMoreError != null && state.comments.isNotEmpty() && !state.loading) item {
                    Column(
                        Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(state.loadMoreError.orEmpty(), color = c.onSurfaceVariant, fontSize = 14.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            I18n.t("retry", "Retry"),
                            color = c.primary, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { state.loadMore() }.padding(vertical = 6.dp),
                        )
                    }
                } else if (state.loading) item {
                    Box(Modifier.fillMaxWidth().padding(20.dp), Alignment.Center) {
                        CircularProgressIndicator(color = c.primary, strokeWidth = 3.dp, modifier = Modifier.size(26.dp))
                    }
                }
                if (!state.loading && state.comments.isEmpty()) item {
                    if (state.error != null) {
                        Column(Modifier.padding(20.dp)) {
                            Text(state.error.orEmpty(), color = c.onSurfaceVariant, fontSize = 14.sp)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                I18n.t("retry", "Retry"),
                                color = c.primary, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable { state.retry() }.padding(vertical = 6.dp),
                            )
                        }
                    } else {
                        Text(
                            if (state.disabled) I18n.t("comments_disabled", "Comments are turned off for this video.") else I18n.t("no_comments", "No comments yet."),
                            color = c.onSurfaceVariant, fontSize = 14.sp, modifier = Modifier.padding(20.dp),
                        )
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
            if (Account.signedIn) Composer(state) else Text(
                I18n.t("sign_in_to_comment", "Sign in to comment."),
                color = c.onSurfaceVariant, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().background(c.surfaceContainer).padding(horizontal = 20.dp, vertical = 14.dp),
            )

            Spacer(Modifier.fillMaxWidth().background(if (Account.signedIn) c.surfaceContainer else c.surfaceContainer).windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}


@Composable
private fun Composer(state: CommentsState) {
    val c = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val view = LocalView.current
    val requester = remember { FocusRequester() }
    fun send() {
        focus.clearFocus(force = true)
        keyboard?.hide()
        view.postDelayed({
            view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        }, 120)
        state.post()
    }

    LaunchedEffect(state.replyingTo) { if (state.replyingTo != null) runCatching { requester.requestFocus() } }
    Column(Modifier.fillMaxWidth().background(c.surfaceContainer).padding(horizontal = 12.dp, vertical = 10.dp)) {
        state.replyingTo?.let { target ->
            Row(Modifier.padding(start = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${I18n.t("replying_to", "Replying to")} ${target.displayName()}", color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(Modifier.size(28.dp).pressable { state.replyingTo = null }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, "Cancel reply", tint = c.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }
        }
        state.postError?.let { Text(it, color = c.error, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(c.surfaceContainerHighest)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                if (state.draft.isEmpty()) {
                    Text(if (state.replyingTo != null) I18n.t("add_reply", "Add a reply…") else I18n.t("add_comment", "Add a comment…"), color = c.onSurfaceVariant, fontSize = 15.sp)
                }
                BasicTextField(
                    value = state.draft,
                    onValueChange = { state.draft = it },
                    textStyle = TextStyle(color = c.onSurface, fontSize = 15.sp),
                    cursorBrush = SolidColor(c.primary),
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, capitalization = KeyboardCapitalization.Sentences),
                    keyboardActions = KeyboardActions(onSend = { send() }, onDone = { send() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(requester).onPreviewKeyEvent { e ->
                        if (e.key == Key.Enter || e.key == Key.NumPadEnter) {
                            if (e.type == KeyEventType.KeyDown) send()
                            true
                        } else false
                    },
                )
            }
            Spacer(Modifier.width(8.dp))
            val canSend = state.draft.isNotBlank() && !state.posting
            Box(
                Modifier.size(46.dp).pressable(enabled = canSend) { send() }.clip(CircleShape)
                    .background(if (canSend) c.primary else c.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (state.posting) CircularProgressIndicator(color = c.onPrimary, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                else Icon(Icons.AutoMirrored.Rounded.Send, "Post", tint = if (canSend) c.onPrimary else c.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun CreatorHeartBadge(avatarUrl: String?, name: String) {
    val c = MaterialTheme.colorScheme
    val avatarPx = 22
    Box(Modifier.size(26.dp), contentAlignment = Alignment.TopStart) {
        ChannelAvatar(avatarUrl, name, size = avatarPx)
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 2.dp, y = 2.dp)
                .size(13.dp)
                .clip(CircleShape)
                .background(c.surface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Favorite, "Hearted by creator", tint = c.primary, modifier = Modifier.size(9.dp))
        }
    }
}

@Composable
private fun CommentRow(
    comment: Comment,
    state: CommentsState,
    creatorAvatar: String?,
    creatorName: String,
    isReply: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var editText by remember(comment.id, comment.text) { mutableStateOf(comment.text) }
    val profile = Account.profile
    val isMine = Account.signedIn && (
        comment.id.startsWith("local-") ||
            (profile != null && (
                comment.author.equals(profile.name, ignoreCase = true) ||
                    (profile.handle != null && comment.author.equals(profile.handle, ignoreCase = true))
                ))
        )
    val commentUrl = state.videoId?.let { vid ->
        if (comment.id.startsWith("local-")) "https://www.youtube.com/watch?v=$vid"
        else "https://www.youtube.com/watch?v=$vid&lc=${comment.id}"
    } ?: "https://www.youtube.com/"
    val displayName = comment.displayName().ifBlank { "YouTube user" }
    Row(Modifier.fillMaxWidth().padding(start = if (isReply) 62.dp else 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp)) {
        ChannelAvatar(comment.avatar, displayName, size = if (isReply) 28 else 36)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (comment.pinned) Icon(Icons.Rounded.PushPin, "Pinned", tint = c.onSurfaceVariant, modifier = Modifier.size(14.dp))
                // Name takes the remaining width; time and menu stay fixed, so
                // every row lines up the same and names truncate only when long.
                ContentText(displayName, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), alignToContent = false)
                comment.ago?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp, maxLines = 1) }
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = "More options",
                        tint = c.onSurfaceVariant,
                        modifier = Modifier
                            .size(20.dp)
                            .clickable { menuOpen = true },
                    )
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (isMine) {
                            DropdownMenuItem(
                                text = { Text("Edit") },
                                leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                                onClick = {
                                    menuOpen = false
                                    editText = comment.text
                                    editing = true
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Share") },
                            leadingIcon = { Icon(Icons.Rounded.Share, null) },
                            onClick = {
                                menuOpen = false
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, commentUrl)
                                }
                                context.startActivity(Intent.createChooser(send, "Share comment"))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Copy text") },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                            onClick = {
                                menuOpen = false
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Comment", comment.text))
                            },
                        )
                        if (isMine) {
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) },
                                onClick = {
                                    menuOpen = false
                                    state.deleteComment(comment) { state.postError = it }
                                },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Report") },
                                leadingIcon = { Icon(Icons.Rounded.Flag, null) },
                                onClick = {
                                    menuOpen = false
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(commentUrl)))
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(3.dp))
            LinkifiedText(text = comment.text, fontSize = 14.sp, lineHeight = 20.sp)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {

                val isLiked = state.liked[comment.id] == true
                val canLike = Account.signedIn && !comment.id.startsWith("local-")
                val likeTint = if (isLiked) c.primary else c.onSurfaceVariant
                Row(
                    Modifier
                        .pressable(enabled = canLike) { state.toggleLike(comment) { state.postError = it } }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlourishIcon(
                        if (isLiked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUp,
                        if (isLiked) "Unlike" else "Like",
                        active = isLiked, kind = Flourish.Pop, tint = likeTint, size = 16.dp,
                    )
                    val count = commentLikeCount(comment.likes, state.serverLiked[comment.id] == true, isLiked)
                    if (count > 0) {
                        Spacer(Modifier.width(5.dp))
                        Text(formatCount(count.toLong()), color = likeTint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.width(12.dp))
                val isDisliked = state.disliked[comment.id] == true
                Box(
                    Modifier
                        .pressable(enabled = canLike) { state.toggleDislike(comment) }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                ) {
                    FlourishIcon(
                        if (isDisliked) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDown,
                        if (isDisliked) "Remove dislike" else "Dislike",
                        active = isDisliked,
                        kind = Flourish.Pop,
                        tint = if (isDisliked) c.primary else c.onSurfaceVariant,
                        size = 16.dp,
                    )
                }
                if (comment.hearted) {
                    Spacer(Modifier.width(10.dp))
                    if (creatorName.isNotBlank()) {
                        CreatorHeartBadge(creatorAvatar, creatorName)
                    } else {
                        Icon(Icons.Rounded.Favorite, "Hearted by creator", tint = c.primary, modifier = Modifier.size(14.dp))
                    }
                }
                if (Account.signedIn && !comment.id.startsWith("local-")) {
                    Spacer(Modifier.width(16.dp))
                    Text(
                        I18n.t("reply", "Reply"),
                        color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.pressable { state.startReply(comment) }.padding(vertical = 2.dp),
                    )
                }
            }
            if (!isReply && comment.replyCount > 0 && comment.repliesToken != null) {
                val open = state.replies.containsKey(comment.id)
                val busy = state.repliesLoading[comment.id] == true
                Row(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .pressable { if (open) state.hideReplies(comment) else state.loadReplies(comment) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (open) I18n.t("hide_replies", "Hide replies") else "${comment.replyCount} ${if (comment.replyCount == 1) I18n.t("reply", "reply") else I18n.t("replies", "replies")}",
                        color = c.primary,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 13.sp,
                    )
                    if (busy) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(color = c.primary, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
    if (editing) {
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Edit comment") },
            text = {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        editing = false
                        state.editComment(comment, editText) { state.postError = it }
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text("Cancel") }
            },
        )
    }
    if (!isReply) {
        state.replies[comment.id]?.forEach { reply ->
            CommentRow(reply, state, creatorAvatar, creatorName, isReply = true)
        }
    }
}
