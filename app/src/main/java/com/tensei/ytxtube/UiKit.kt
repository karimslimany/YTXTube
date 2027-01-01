package com.tensei.ytxtube

import androidx.compose.foundation.Image
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.outlined.Comment
import androidx.compose.material.icons.outlined.Reply
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import coil.compose.AsyncImage
import kotlin.math.roundToInt
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin







class LobedShape(private val lobes: Int, private val depth: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path()
        val cx = size.width / 2f
        val cy = size.height / 2f
        val steps = 120
        for (i in 0..steps) {
            val t = (i.toFloat() / steps) * 2f * PI.toFloat()
            val r = 1f - depth + depth * cos(lobes * t)
            val x = cx + cx * r * cos(t)
            val y = cy + cy * r * sin(t)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

val CookieShape = LobedShape(lobes = 9, depth = 0.075f)
val SunnyShape = LobedShape(lobes = 8, depth = 0.05f)



private val ScreenHeaderHorizontal = 16.dp


@Composable
fun ScreenHeader(
    title: String,
    brandMark: Boolean = false,
    onBrandClick: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { }
            .statusBarsPadding()
            .padding(horizontal = ScreenHeaderHorizontal, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (brandMark) {
            Box(Modifier.clickable { onBrandClick?.invoke() }) { BrandMark() }
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            fontFamily = androidx.compose.ui.text.font.FontFamily(
                androidx.compose.ui.text.font.Font(
                    androidx.compose.ui.text.font.DeviceFontFamilyName("sans-serif-condensed"),
                    weight = FontWeight.Bold,
                ),
            ),
            fontWeight = FontWeight.Bold,
            fontSize = if (brandMark) 29.sp else 26.sp,
            letterSpacing = (-0.5).sp,
            maxLines = 1,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
    }
}


@Composable
fun BackScreenHeader(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = ScreenHeaderHorizontal, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircleAction(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
        Spacer(Modifier.width(10.dp))
        content()
    }
}

@Composable
fun BrandMark() {
    Image(
        painter = painterResource(R.drawable.ic_brand),
        contentDescription = null,
        modifier = Modifier.size(36.dp),
    )
}

@Composable
fun CircleAction(icon: ImageVector, contentDescription: String, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(38.dp)
            .pressable(onClick = onClick)
            .clip(CircleShape)
            .background(c.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = c.onSurface, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 10.dp),
        fontFamily = RoundedHeavy,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 21.sp,
        letterSpacing = (-0.6).sp,
    )
}








@Composable
fun BottomGestureGuard(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .windowInsetsBottomHeight(WindowInsets.mandatorySystemGestures)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
    )
}





fun Modifier.overlayTouchBlock(): Modifier = composed {
    clickable(
        indication = null,
        interactionSource = remember { MutableInteractionSource() },
        onClick = {},
    )
}








fun Modifier.prefetchOnPress(videoId: String): Modifier = pointerInput(videoId) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val slop = viewConfiguration.touchSlop
        val scrolled = withTimeoutOrNull(60) {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                if (!change.pressed) return@withTimeoutOrNull false
                if ((change.position - down.position).getDistance() > slop) return@withTimeoutOrNull true
            }
            @Suppress("UNREACHABLE_CODE") false
        }
        if (scrolled != true) StreamCache.prefetch(videoId)
    }
}


val LocalVideoMenu = staticCompositionLocalOf<(VideoItem) -> Unit> { {} }
val LocalPlayerOpen = staticCompositionLocalOf { false }
val LocalOpenDownloads = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
fun Thumbnail(url: String?, modifier: Modifier = Modifier, radius: Int = 22, videoId: String? = null) {
    val model = remember(url, videoId) {
        // Local files (e.g. thumbnails saved with downloads) are used as-is —
        // never rewritten to a remote YouTube URL, they must work offline.
        if (url != null && url.startsWith("file://")) {
            url
        } else {
            val id = videoId ?: url?.let(::ytVideoIdFromThumbUrl)
            if (id != null) sharpenFeedThumbnail(url, id) else url
        }
    }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .clip(RoundedCornerShape(radius.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    )
}

@Composable
fun DurationPill(seconds: Long, modifier: Modifier = Modifier, small: Boolean = false, isLive: Boolean = false) {
    if (isLive) {
        val fontSize = if (small) 10.sp else 11.sp
        Row(
            modifier = modifier
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xFFCC0000))
                .padding(horizontal = if (small) 5.dp else 6.dp, vertical = if (small) 1.5.dp else 2.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(Color.White))
            Text(
                "LIVE",
                color = Color.White,
                fontSize = fontSize,
                lineHeight = fontSize,
                fontWeight = FontWeight.Bold,
            )
        }
        return
    }
    if (seconds <= 0) return
    val fontSize = if (small) 10.5.sp else 11.5.sp
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = if (small) 5.dp else 6.dp, vertical = if (small) 1.dp else 2.dp),
    ) {
        Text(
            formatDuration(seconds * 1000),
            color = Color.White,
            fontSize = fontSize,
            lineHeight = fontSize,
            fontWeight = FontWeight.Bold,
        )
    }
}





@Composable
fun ChannelAvatar(
    url: String?,
    name: String,
    size: Int = 40,
    selected: Boolean = false,

    ringSlot: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val minPx = remember(size, density) {
        (size.dp.value * density.density * 2f).roundToInt().coerceIn(88, 240)
    }
    val model = remember(url, minPx) { url?.let { sharpenChannelAvatarUrl(normalizeChannelAvatarUrl(it), minPx) } }
    val outer = if (ringSlot) (size + 4).dp else size.dp
    Box(modifier = Modifier.size(outer), contentAlignment = Alignment.Center) {
        if (selected) {
            Box(Modifier.fillMaxSize().border(2.dp, Color.White, CircleShape))
        }
    Box(
        modifier = Modifier.size(size.dp).clip(if (url != null) CircleShape else CookieShape).background(c.tertiaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().trimStart('@').take(1).uppercase(),
            color = c.onTertiaryContainer,
            fontWeight = FontWeight.Black,
            fontSize = (size * 0.4f).sp,
        )
        if (model != null) {
            AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size.dp))
        }
    }
    }
}


@Composable
fun VideoCard(video: VideoItem, onClick: () -> Unit, modifier: Modifier = Modifier, preview: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val menu = LocalVideoMenu.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .prefetchOnPress(video.id)
            .pressable(pressedScale = 0.98f, onLongClick = { menu(video) }, onClick = onClick)
            .padding(bottom = 16.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            if (preview) {
                InlinePreview(video, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            } else {
                Thumbnail(
                    video.thumbnail,
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                    radius = 0,
                    videoId = video.id,
                )
            }
            DurationPill(video.durationSec, Modifier.align(Alignment.BottomEnd).padding(8.dp), isLive = video.isLive)
            ResumeBar(video.id, Modifier.align(Alignment.BottomStart).padding(horizontal = 2.dp))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            val openChannel = LocalChannelOpener.current
            Box(Modifier.pressable(enabled = video.channelUrl != null) { video.channelUrl?.let(openChannel) }) {
                ChannelAvatar(video.feedAvatar(), video.channel, size = 36)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                ContentText(
                    video.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    lineHeight = 21.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    metaLine(video.channel, video.views, video.uploaded, video.isLive),
                    color = c.onSurfaceVariant,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}


@Composable
fun VideoRow(video: VideoItem, onClick: () -> Unit, trailing: (@Composable () -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    val menu = LocalVideoMenu.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .prefetchOnPress(video.id)
            .pressable(pressedScale = 0.97f, onLongClick = { menu(video) }, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(140.dp)) {
            Thumbnail(video.thumbnail, Modifier.fillMaxWidth().aspectRatio(16f / 9f), radius = 16)
            DurationPill(video.durationSec, Modifier.align(Alignment.BottomEnd).padding(6.dp), small = true, isLive = video.isLive)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            ContentText(video.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            val viewsLabel = if (video.isLive) {
                video.views.takeIf { it >= 0 }?.let { "${formatCount(it)} watching" } ?: "Live"
            } else {
                video.views.takeIf { it >= 0 }?.let { "${formatCount(it)} views" }
            }
            Text(
                listOfNotNull(video.channel.ifBlank { null }, viewsLabel).joinToString(" · "),
                color = c.onSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing?.invoke()
    }
}


@Composable
fun ResumeBar(videoId: String, modifier: Modifier = Modifier) {
    val progress = ResumeStore.progress(videoId) ?: return
    val c = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.45f))) {
        Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(c.primary))
    }
}



@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(72.dp).clip(SunnyShape).background(c.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = c.onPrimaryContainer, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, fontFamily = RoundedHeavy, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(body, color = c.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            action()
        }
    }
}

@Composable
fun PillButton(text: String, onClick: () -> Unit, icon: ImageVector? = null) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .pressable(onClick = onClick)
            .height(44.dp)
            .clip(CircleShape)
            .background(c.primary)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = c.onPrimary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = c.onPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}



fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatCount(n: Long): String {
    val lang = LanguageSettings.effectiveLanguageCode()
    if (lang == "hi") {
        return when {
            n < 1_000 -> n.toString()
            n < 100_000 -> trimmed(n / 1_000.0) + " हज़ार"
            n < 10_000_000 -> trimmed(n / 100_000.0) + " लाख"
            else -> trimmed(n / 10_000_000.0) + " करोड़"
        }
    }
    return when {
        n < 1_000 -> n.toString()
        n < 1_000_000 -> trimmed(n / 1_000.0) + "K"
        n < 1_000_000_000 -> trimmed(n / 1_000_000.0) + "M"
        else -> trimmed(n / 1_000_000_000.0) + "B"
    }
}


fun formatStatCount(n: Long): String = when {
    n < 1_000 -> n.toString()
    n < 1_000_000 -> statCompact(n / 1_000.0, "K")
    n < 1_000_000_000 -> statCompact(n / 1_000_000.0, "M")
    else -> statCompact(n / 1_000_000_000.0, "B")
}

@Composable
fun ChannelNameWithBadge(
    name: String,
    verified: Boolean,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 20.sp,
    maxLines: Int = 2,
    letterSpacing: TextUnit = TextUnit.Unspecified,
) {
    val c = MaterialTheme.colorScheme
    val badge = if (fontSize >= 22.sp) 18.dp else 16.dp
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        ContentText(
            name,
            modifier = Modifier.weight(1f, fill = false),
            alignToContent = false,
            fontFamily = RoundedHeavy,
            fontWeight = FontWeight.ExtraBold,
            fontSize = fontSize,
            letterSpacing = letterSpacing,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (verified) {
            Spacer(Modifier.width(5.dp))
            Icon(Icons.Rounded.Verified, "Verified", Modifier.size(badge), tint = c.onSurfaceVariant)
        }
    }
}

fun channelStatLine(subscribers: Long, videoCount: Long): String = listOfNotNull(
    subscribers.takeIf { it > 0 }?.let { "${formatStatCount(it)} ${I18n.t("subscribers", "subscribers")}" },
    videoCount.takeIf { it > 0 }?.let { "${formatStatCount(it)} ${I18n.t("videos", "videos")}" },
).joinToString(" · ")

private fun trimmed(v: Double): String =
    if (v >= 100 || v == Math.floor(v)) v.toLong().toString() else "%.1f".format(v).removeSuffix(".0")

private fun statCompact(v: Double, suffix: String): String {
    val text = when {
        v >= 100 -> "%.0f".format(v)
        v >= 10 -> "%.1f".format(v)
        else -> "%.2f".format(v)
    }.trimEnd('0').trimEnd('.')
    return text + suffix
}

fun metaLine(channel: String, views: Long, uploaded: String?, isLive: Boolean = false): String =
    if (isLive) {
        listOfNotNull(
            channel.ifBlank { null },
            views.takeIf { it >= 0 }?.let { "${formatCount(it)} ${I18n.t("watching", "watching")}" } ?: I18n.t("live_now", "Live now"),
        ).joinToString(" · ")
    } else {
        listOfNotNull(
            channel.ifBlank { null },
            views.takeIf { it >= 0 }?.let { "${formatCount(it)} ${I18n.t("views", "views")}" },
            uploaded?.ifBlank { null }?.let { I18n.translateTimeAgo(it) },
        ).joinToString(" · ")
    }

@Composable
fun CommunityCard(post: CommunityPost, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    // Vote state lives in the session-level PostVotes store, not in
    // remember: lazy lists dispose off-screen cards, and remember state
    // reverted to the stale renderer voteStatus on scroll-back. The store
    // also owns the request scope so scrolling away cannot cancel it.
    val voteState = PostVotes.stateFor(post)
    val vote = voteState.vote
    val likeCountText = voteState.likeCountText
    val liked = vote == LikeStatus.Like
    val disliked = vote == LikeStatus.Dislike
    fun pressVote(pressed: LikeStatus) {
        if (!Account.signedIn) {
            android.widget.Toast.makeText(context, "Sign in to like posts.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val appContext = context.applicationContext
        PostVotes.press(post, pressed) { e ->
            val message = when (e) {
                is SessionRejectedException -> "YouTube rejected the session. Sign out and sign in again."
                is NotSignedInException -> "Sign in to like posts."
                // Show the server's real reason (HTTP code + InnerTube
                // status/message) so a failure screenshot is diagnostic
                // instead of a generic dead end.
                else -> e.message?.takeIf { it.isNotBlank() }?.take(220)
                    ?: "Couldn't update like. Try again."
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    var expanded by remember(post.id) { mutableStateOf(false) }
    var menuOpen by remember(post.id) { mutableStateOf(false) }
    var showComments by remember(post.id) { mutableStateOf(false) }
    var viewerOpen by remember(post.id) { mutableStateOf(false) }
    val postUrl = "https://www.youtube.com/post/${post.id}"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
    ) {
        // Header: real circular channel avatar, name, time & menu
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val openChannel = LocalChannelOpener.current
            val channelUrl = post.channelId?.let { "https://www.youtube.com/channel/$it" }
            Box(Modifier.pressable(enabled = channelUrl != null) { channelUrl?.let(openChannel) }) {
                ChannelAvatar(post.avatar, post.author, size = 38)
            }
            Spacer(Modifier.width(12.dp))
            Column(
                Modifier.weight(1f)
                    .pressable(enabled = channelUrl != null) { channelUrl?.let(openChannel) },
            ) {
                ContentText(
                    post.author,
                    alignToContent = false,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = c.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                post.published?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = c.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
                }
            }
            Box {
                Icon(
                    Icons.Rounded.MoreVert,
                    contentDescription = "Post options",
                    tint = c.onSurfaceVariant,
                    modifier = Modifier
                        .size(22.dp)
                        .clickable { menuOpen = true },
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (post.text.isNotBlank()) {
                        DropdownMenuItem(
                            text = { Text("Copy text") },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                            onClick = {
                                menuOpen = false
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Post", post.text))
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
                                putExtra(Intent.EXTRA_TEXT, postUrl)
                            }
                            context.startActivity(Intent.createChooser(send, "Share post"))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Open on YouTube") },
                        leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) },
                        onClick = {
                            menuOpen = false
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(postUrl)))
                        },
                    )
                }
            }
        }

        // Post text with clickable links + "Read more..." toggle
        if (post.text.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            val isLong = post.text.length > 180 || post.text.count { it == '\n' } >= 4
            val shown = if (!expanded && isLong) post.text.take(160).trimEnd() + "..." else post.text
            Column(Modifier.padding(horizontal = 16.dp)) {
                LinkifiedText(
                    text = shown,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )
                if (isLong) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (expanded) "Show less" else "Read more...",
                        color = c.onSurfaceVariant,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = if (contentIsRtl(post.text)) TextAlign.Right else TextAlign.Left,
                        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                    )
                }
            }
        }

        // Edge-to-edge image. Real post photos open the fullscreen
        // viewer; video/poll attachments keep opening the post.
        if (!post.image.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Box {
                Thumbnail(
                    post.image,
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(4f / 3f)
                        .clickable {
                            if (post.images.isNotEmpty()) viewerOpen = true
                            else context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(postUrl)))
                        },
                    radius = 0,
                )
                if (post.images.size > 1) {
                    Text(
                        "1 / ${post.images.size}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        if (viewerOpen && post.images.isNotEmpty()) {
            PostImageViewer(post.images, initialIndex = 0) { viewerOpen = false }
        }

        // Action bar matching 15838.jpeg proportions & sizes
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .pressable { pressVote(LikeStatus.Like) }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlourishIcon(
                    if (liked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUp,
                    "Like",
                    active = liked,
                    kind = Flourish.Pop,
                    tint = if (liked) c.primary else c.onSurface,
                    size = 24.dp,
                )
                val baseLikes = likeCountText?.takeIf { it.isNotBlank() }
                if (baseLikes != null || liked) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        baseLikes ?: "1",
                        color = if (liked) c.primary else c.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Spacer(Modifier.width(36.dp))

            Box(
                Modifier.pressable { pressVote(LikeStatus.Dislike) },
            ) {
                FlourishIcon(
                    if (disliked) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDown,
                    "Dislike",
                    active = disliked,
                    kind = Flourish.Pop,
                    tint = if (disliked) c.primary else c.onSurface,
                    size = 24.dp,
                )
            }

            Spacer(Modifier.weight(1f))

            // 29dp, not 24: the reply arrow's glyph bounds are narrower
            // than the thumbs', so equal nominal size looked smaller.
            Icon(
                Icons.Outlined.Reply,
                contentDescription = "Share",
                tint = c.onSurface,
                modifier = Modifier
                    .size(29.dp)
                    .graphicsLayer { scaleX = -1f }
                    .clickable {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, postUrl)
                        }
                        context.startActivity(Intent.createChooser(send, "Share post"))
                    },
            )

            Spacer(Modifier.width(24.dp))

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { showComments = true }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Same speech-bubble glyph as the Shorts comment button,
                // not the rectangular Material comment icon. 29dp, not 24:
                // the glyph spans only ~15.6 of its 24-unit box, so at
                // 24dp it looked smaller than the 24dp thumbs.
                Box(
                    Modifier.size(29.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ShortsGlyphIcon(
                        ShortsGlyph.Comment,
                        tint = c.onSurface,
                        modifier = Modifier.size(29.dp),
                    )
                }
                post.comments?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.width(8.dp))
                    Text(it, color = c.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(c.outlineVariant.copy(alpha = 0.25f)),
        )
    }
    if (showComments) {
        val scope = rememberCoroutineScope()
        val commentsState = remember(post.id) { CommentsState(scope) }
        LaunchedEffect(post.id) { commentsState.loadPost(post) }
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { showComments = false },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(Modifier.fillMaxSize()) {
                CommentsPanel(
                    state = commentsState,
                    partialTop = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.38f,
                    onClose = { showComments = false },
                    creatorAvatar = post.avatar,
                    creatorName = post.author,
                )
            }
        }
    }
}

/** Inline muted autoplay preview (Wi-Fi only) with mute / pin shortcuts. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun InlinePreview(video: VideoItem, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var muted by remember(video.id) { mutableStateOf(true) }
    var pinned by remember(video.id) { mutableStateOf(false) }
    val exo = remember(video.id) {
        androidx.media3.exoplayer.ExoPlayer.Builder(context).build().apply {
            volume = 0f
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
        }
    }
    DisposableEffect(video.id) { onDispose { exo.release() } }
    LaunchedEffect(video.id) {
        kotlinx.coroutines.delay(700)
        val info = withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { StreamCache.getOrLoad(video.id) }.getOrNull()
        } ?: return@LaunchedEffect
        val picked = StreamSelection.pick(info)
        fun source(url: String): androidx.media3.exoplayer.source.MediaSource {
            val item = androidx.media3.common.MediaItem.Builder().setUri(url).setMediaId(video.id).build()
            return androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                MediaCache.dataSourceFactory(context),
            ).createMediaSource(item)
        }
        val mediaSource = when {
            picked.muxed?.content?.isNotBlank() == true -> source(picked.muxed.content)
            picked.video?.content?.isNotBlank() == true && picked.audio?.content?.isNotBlank() == true ->
                androidx.media3.exoplayer.source.MergingMediaSource(
                    source(picked.video.content), source(picked.audio.content),
                )
            else -> null
        } ?: return@LaunchedEffect
        exo.setMediaSource(mediaSource)
        exo.prepare()
        exo.play()
    }
    LaunchedEffect(muted) { exo.volume = if (muted) 0f else 1f }
    Box(modifier.background(Color.Black)) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx -> android.view.SurfaceView(ctx).also { exo.setVideoSurfaceView(it) } },
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            Modifier.align(Alignment.TopEnd).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PreviewShortcutIcon(if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp) { muted = !muted }
            PreviewShortcutIcon(Icons.Rounded.PushPin, active = pinned) { pinned = !pinned }
        }
    }
}

@Composable
private fun PreviewShortcutIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (active) Color.White else Color.Black.copy(alpha = 0.55f))
            .pressable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (active) Color.Black else Color.White, modifier = Modifier.size(22.dp))
    }
}
