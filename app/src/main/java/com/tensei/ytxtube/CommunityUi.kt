package com.tensei.ytxtube

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.Comment
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun CommunityCard(
    post: CommunityPost,
    modifier: Modifier = Modifier,
    onOpenVideo: (VideoItem) -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable(post.id) { mutableStateOf(false) }
    var overflows by rememberSaveable(post.id) { mutableStateOf(false) }
    var showComments by rememberSaveable(post.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val vote = PostActions.votes[post.id] ?: post.vote

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    fun cast(target: Int) {
        if (!Account.signedIn) return toast("Sign in to rate posts")
        val next = if (vote == target) 0 else target
        val action = when {
            next == 1 -> post.likeAction
            next == -1 -> post.dislikeAction
            vote == 1 -> post.unlikeAction
            else -> post.undislikeAction
        } ?: return toast("Rating isn't available for this post")
        PostActions.votes[post.id] = next
        scope.launch {
            try {
                PostActions.send(action)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PostActions.votes[post.id] = vote
                toast("Couldn't send your rating")
            }
        }
    }

    Column(modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (post.images.isNotEmpty()) PostImages(post)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp))
                .background(c.surfaceVariant.copy(alpha = 0.35f))
                .padding(vertical = 12.dp),
        ) {
            if (post.text.isNotBlank()) {
                val maxLines = if (post.images.isEmpty()) 6 else 2
                var cut by remember(post.id) { mutableStateOf(-1) }
                val shown = if (!expanded && overflows && cut in 1 until post.text.length) {
                    buildAnnotatedString {
                        append(post.text.substring(0, cut).trimEnd())
                        append("\u2026 ")
                        withStyle(SpanStyle(color = c.onSurfaceVariant)) {
                            append(I18n.t("show_more", "more"))
                        }
                    }
                } else {
                    buildAnnotatedString { append(post.text) }
                }
                Text(
                    shown,
                    style = TextStyle(textDirection = TextDirection.Content),
                    color = c.onSurface,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else maxLines,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { layout ->
                        if (!expanded && cut < 0) {
                            overflows = layout.hasVisualOverflow
                            if (layout.hasVisualOverflow && layout.lineCount >= maxLines) {
                                // Leave room for the inline "\u2026 more".
                                cut = (layout.getLineEnd(maxLines - 1, visibleEnd = true) - 8)
                                    .coerceAtLeast(1)
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = overflows) { expanded = !expanded }
                        .padding(horizontal = 14.dp),
                )
                if (expanded && overflows) {
                    Text(
                        I18n.t("show_less", "less"),
                        color = c.onSurfaceVariant,
                        fontSize = 14.sp,
                        modifier = Modifier.clickable { expanded = false }.padding(horizontal = 14.dp),
                    )
                }
            }
            post.video?.let { video ->
                Column(Modifier.fillMaxWidth().clickable { onOpenVideo(video) }.padding(14.dp)) {
                    video.thumbnail?.let {
                        Thumbnail(it, Modifier.fillMaxWidth().aspectRatio(16f / 9f), radius = 12)
                    }
                    Text(video.title, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 2)
                }
            }
            // Polls are read-only.
            post.pollChoices.forEach { choice ->
                Text(
                    choice,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.surfaceVariant)
                        .padding(12.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                ChannelAvatar(post.avatar, post.author, size = 40)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        post.author,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(post.likes?.let { "\u2661 ${formatPostCount(it)}" }, post.published).joinToString("  "),
                        color = c.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = { cast(1) }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (vote == 1) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                        "Like",
                        tint = c.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
                IconButton(onClick = { cast(-1) }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (vote == -1) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
                        "Dislike",
                        tint = c.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
                IconButton(
                    onClick = { showComments = true },
                    enabled = post.detailId != null,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Outlined.Comment,
                        "Comments",
                        tint = c.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp)) {
                        Icon(
                            Icons.Rounded.MoreHoriz,
                            "More",
                            tint = c.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(I18n.t("share", "Share")) },
                            onClick = {
                                menu = false
                                val send = Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, "https://www.youtube.com/post/${post.id}")
                                context.startActivity(Intent.createChooser(send, null))
                            },
                        )
                    }
                }
            }
        }
    }
    if (showComments) PostCommentsSheet(post) { showComments = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PostCommentsSheet(post: CommunityPost, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var comments by remember { mutableStateOf<List<Comment>>(emptyList()) }
    var next by remember { mutableStateOf<String?>(null) }
    var params by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var draft by rememberSaveable(post.id) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }

    suspend fun load(token: String?) {
        loading = true
        error = null
        try {
            val page = PostActions.comments(post, token)
            comments = (comments + page.comments).distinctBy { it.id }
            next = page.next
            page.createParams?.let { params = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Couldn't load comments"
        }
        loading = false
    }
    LaunchedEffect(post.id) { load(null) }
    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearEnd, next, loading) {
        val token = next
        if (nearEnd && token != null && !loading) load(token)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f).imePadding()) {
            Text(
                listOfNotNull("Comments", post.comments?.let { formatPostCount(it) }).joinToString("  "),
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyColumn(Modifier.weight(1f), state = listState) {
                items(comments, key = { it.id }) { comment ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        ChannelAvatar(comment.avatar, comment.displayName(), size = 32)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                listOfNotNull(comment.displayName(), comment.ago).joinToString("  "),
                                color = c.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                            Text(comment.text, fontSize = 14.sp, style = TextStyle(textDirection = TextDirection.Content))
                            if (comment.likes > 0) {
                                Text("\u2661 ${formatCount(comment.likes.toLong())}", color = c.onSurfaceVariant, fontSize = 12.sp)
                            }
                        }
                    }
                }
                item {
                    Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) {
                        when {
                            loading -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                            error != null -> TextButton(onClick = { scope.launch { load(next) } }) {
                                Text("$error. Retry")
                            }
                            comments.isEmpty() -> Text("No comments yet", color = c.onSurfaceVariant)
                        }
                    }
                }
            }
            if (Account.signedIn && params != null) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text("Add a comment…") },
                        modifier = Modifier.weight(1f),
                        maxLines = 4,
                    )
                    IconButton(
                        enabled = draft.isNotBlank() && !sending,
                        onClick = {
                            val target = params ?: return@IconButton
                            sending = true
                            scope.launch {
                                try {
                                    PostActions.comment(target, draft)
                                    draft = ""
                                    comments = emptyList()
                                    load(null)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = "Couldn't send the comment"
                                }
                                sending = false
                            }
                        },
                    ) { Icon(Icons.Rounded.Send, "Send", modifier = Modifier.size(22.dp)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PostImages(post: CommunityPost) {
    val pager = rememberPagerState { post.images.size }
    var fullScreen by rememberSaveable(post.id) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().aspectRatio(post.imageRatio.coerceIn(0.8f, 1.91f))) {
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
                AsyncImage(
                    model = post.images[page],
                    contentDescription = post.author,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clickable { fullScreen = true },
                )
            }
        }
        if (post.images.size > 1) {
            val c = MaterialTheme.colorScheme
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(c.surfaceVariant.copy(alpha = 0.35f))
                    .padding(vertical = 8.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(post.images.size) { index ->
                    Box(
                        Modifier
                            .padding(horizontal = 3.dp)
                            .size(if (index == pager.currentPage) 7.dp else 6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (index == pager.currentPage) c.onSurface
                                else c.onSurface.copy(alpha = 0.35f),
                            ),
                    )
                }
            }
        }
    }
    if (fullScreen) {
        Dialog(
            onDismissRequest = { fullScreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            AsyncImage(
                model = post.images[pager.currentPage],
                contentDescription = post.author,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .pointerInput(Unit) { detectTapGestures { fullScreen = false } },
            )
        }
    }
}

/** Server counts may arrive raw ("2400") or ready ("2.4K"); format only raw ones. */
private fun formatPostCount(raw: String): String {
    val digits = raw.trim().replace(",", "").replace(" ", "")
    val value = digits.toLongOrNull() ?: return raw.trim()
    return formatCount(value)
}
