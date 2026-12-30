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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.TextStyle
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
                .clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp))
                .background(c.surfaceVariant.copy(alpha = 0.35f))
                .padding(vertical = 12.dp),
        ) {
            if (post.text.isNotBlank()) {
                Text(
                    post.text,
                    style = TextStyle(textDirection = TextDirection.Content),
                    color = c.onSurface,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else if (post.images.isEmpty()) 6 else 2,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = overflows) { expanded = !expanded }
                        .padding(horizontal = 14.dp),
                )
                if (overflows) {
                    Text(
                        if (expanded) I18n.t("show_less", "less") else I18n.t("show_more", "more"),
                        color = c.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable { expanded = !expanded }.padding(horizontal = 14.dp),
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
                        listOfNotNull(post.likes?.let { "♡ $it" }, post.published).joinToString("  "),
                        color = c.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = { cast(1) }) {
                    Icon(if (vote == 1) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp, "Like")
                }
                IconButton(onClick = { cast(-1) }) {
                    Icon(if (vote == -1) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown, "Dislike")
                }
                IconButton(onClick = { showComments = true }, enabled = post.detailId != null) {
                    Icon(Icons.Outlined.Comment, "Comments")
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreHoriz, "More") }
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

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f)) {
            Text(
                listOfNotNull("Comments", post.comments).joinToString("  "),
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyColumn(Modifier.weight(1f)) {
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
                                Text("♡ ${comment.likes}", color = c.onSurfaceVariant, fontSize = 12.sp)
                            }
                        }
                    }
                }
                item {
                    Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) {
                        when {
                            loading -> CircularProgressIndicator()
                            error != null -> TextButton(onClick = { scope.launch { load(next) } }) {
                                Text("$error. Retry")
                            }
                            next != null -> TextButton(onClick = { scope.launch { load(next) } }) {
                                Text("Load more")
                            }
                            comments.isEmpty() -> Text("No comments yet", color = c.onSurfaceVariant)
                        }
                    }
                }
            }
            if (Account.signedIn && params != null) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    ) { Icon(Icons.Rounded.Send, "Send") }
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

    Box(Modifier.fillMaxWidth().aspectRatio(post.imageRatio.coerceIn(0.75f, 1.91f))) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            AsyncImage(
                model = post.images[page],
                contentDescription = post.author,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().clickable { fullScreen = true },
            )
        }
        if (post.images.size > 1) {
            Text(
                "${pager.currentPage + 1}/${post.images.size}",
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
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
