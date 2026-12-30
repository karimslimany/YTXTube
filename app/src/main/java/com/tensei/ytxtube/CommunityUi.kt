package com.tensei.ytxtube

import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage

@Composable
fun CommunityCard(
    post: CommunityPost,
    modifier: Modifier = Modifier,
    onOpenVideo: (VideoItem) -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    var expanded by rememberSaveable(post.id) { mutableStateOf(false) }
    var overflows by rememberSaveable(post.id) { mutableStateOf(false) }

    Column(modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            ChannelAvatar(post.avatar, post.author, size = 36)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(post.author, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                post.published?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
            }
        }
        if (post.text.isNotBlank()) {
            Text(
                post.text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = overflows) { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (post.images.isNotEmpty()) PostImages(post)
        post.video?.let { video ->
            Column(
                Modifier.fillMaxWidth().clickable { onOpenVideo(video) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                video.thumbnail?.let {
                    Thumbnail(it, Modifier.fillMaxWidth().aspectRatio(16f / 9f), radius = 12)
                }
                Text(video.title, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 2)
            }
        }
        // Polls are read-only: voting needs a signed-in write request.
        post.pollChoices.forEach { choice ->
            Text(
                choice,
                fontSize = 14.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.surfaceVariant)
                    .padding(12.dp),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Rounded.ThumbUp, "Likes", tint = c.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Text(post.likes.orEmpty(), color = c.onSurfaceVariant, fontSize = 12.sp)
            Spacer(Modifier.width(18.dp))
            Icon(Icons.Rounded.ChatBubbleOutline, "Comments", tint = c.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Text(post.comments.orEmpty(), color = c.onSurfaceVariant, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "https://www.youtube.com/post/${post.id}")
                context.startActivity(Intent.createChooser(send, null))
            }) {
                Icon(Icons.Rounded.Share, I18n.t("share", "Share"), tint = c.onSurfaceVariant)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = 0.3f)))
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
