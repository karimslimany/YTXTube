package com.tensei.ytxtube

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch


val LocalChannelOpener = staticCompositionLocalOf<(String) -> Unit> { {} }

enum class ChannelTab(val label: String) {
    Videos("Videos"),
    Shorts("Shorts"),
    Live("Live"),
    Community("Community"),
}

@Stable
class ChannelState(val url: String, private val scope: CoroutineScope) {
    var details by mutableStateOf<ChannelDetails?>(null)
        private set
    var videos by mutableStateOf<List<VideoItem>>(emptyList())
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var subscribed by mutableStateOf<Boolean?>(null)
        private set
    var activeTab by mutableStateOf(ChannelTab.Videos)
        private set
    var liveVideos by mutableStateOf<List<VideoItem>>(emptyList())
        private set
    var liveLoading by mutableStateOf(false)
        private set
    var shorts by mutableStateOf<List<VideoItem>>(emptyList())
        private set
    var shortsLoading by mutableStateOf(false)
        private set
    var communityPosts by mutableStateOf<List<CommunityPost>>(emptyList())
        private set
    var communityLoading by mutableStateOf(false)
        private set

    // Observable so the load-more effect can key on the token: a page
    // that adds no new items (or fails) otherwise never retriggers it
    // and the footer spinner stalls forever.
    var next by mutableStateOf<String?>(null)
        private set
    var shortsNext by mutableStateOf<String?>(null)
        private set
    var communityNext by mutableStateOf<String?>(null)
        private set
    var shortsError by mutableStateOf<String?>(null)
        private set
    var liveError by mutableStateOf<String?>(null)
        private set
    var communityError by mutableStateOf<String?>(null)
        private set
    var videosMoreError by mutableStateOf<String?>(null)
        private set
    // A tab that loaded successfully but is empty must not refetch on
    // every revisit; only a failed load is retried.
    private var shortsLoaded = false
    private var liveLoaded = false
    private var communityLoaded = false
    private var subscribeInFlight = false
    val hasMore get() = next != null

    init { load() }

    fun selectTab(tab: ChannelTab) {
        activeTab = tab
        when (tab) {
            ChannelTab.Shorts -> if (!shortsLoaded && !shortsLoading) loadShorts()
            ChannelTab.Live -> if (!liveLoaded && !liveLoading) loadLive()
            ChannelTab.Community -> if (!communityLoaded && !communityLoading) loadCommunity()
            ChannelTab.Videos -> {}
        }
    }

    fun load() {
        loading = true
        error = null
        videosMoreError = null
        scope.launch {
            runCatching { YouTube.channel(url) }
                .onSuccess { base ->
                    var d = base
                    details = d
                    if (Account.signedIn) launch { subscribed = runCatching { InnerTube.channelSubscribed(d.id) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() }
                    runCatching { YouTube.channelVideos(d, null) }
                        .onSuccess { p ->
                            videos = p.videos
                            next = p.next
                            p.channelHeader?.let { d = d.withHeader(it) }
                            details = d
                        }
                        .onFailure {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            details = d
                            error = YouTube.friendlyError(it)
                        }
                }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = YouTube.friendlyError(it) }
            loading = false
        }
    }

    fun loadLive() {
        val d = details ?: return
        if (liveLoading) return
        liveLoading = true
        liveError = null
        scope.launch {
            runCatching { YouTube.channelLive(d, null) }
                .onSuccess { p ->
                    liveLoaded = true
                    liveVideos = p.videos.ifEmpty { videos.filter { it.isLive } }
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    liveVideos = videos.filter { it.isLive }
                    liveError = YouTube.friendlyError(it)
                }
            liveLoading = false
        }
    }

    fun loadShorts() {
        val d = details ?: return
        if (shortsLoading) return
        shortsLoading = true
        shortsError = null
        scope.launch {
            runCatching { YouTube.channelShorts(d, null) }
                .onSuccess { p ->
                    shortsLoaded = true
                    shorts = p.videos
                    shortsNext = p.next
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    shortsError = YouTube.friendlyError(it)
                }
            shortsLoading = false
        }
    }

    fun loadMoreShorts() {
        val d = details ?: return
        val page = shortsNext ?: return
        if (shortsLoading) return
        shortsLoading = true
        shortsError = null
        scope.launch {
            runCatching { YouTube.channelShorts(d, page) }
                .onSuccess { p ->
                    val seen = shorts.mapTo(HashSet()) { it.id }
                    val added = p.videos.filter { seen.add(it.id) }
                    shorts = shorts + added
                    // Same token + nothing new would loop forever.
                    shortsNext = nextPageToken(page, p.next, added.size)
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    shortsError = YouTube.friendlyError(it)
                }
            shortsLoading = false
        }
    }

    fun loadCommunity() {
        val d = details ?: return
        if (communityLoading) return
        communityLoading = true
        communityError = null
        scope.launch {
            runCatching { YouTube.channelCommunity(d, null) }
                .onSuccess { p ->
                    communityLoaded = true
                    communityPosts = p.posts
                    communityNext = p.next
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    communityPosts = emptyList()
                    communityError = YouTube.friendlyError(it)
                }
            communityLoading = false
        }
    }

    fun loadMoreCommunity() {
        val d = details ?: return
        val page = communityNext ?: return
        if (communityLoading) return
        communityLoading = true
        communityError = null
        scope.launch {
            runCatching { YouTube.channelCommunity(d, page) }
                .onSuccess { p ->
                    val seen = communityPosts.mapTo(HashSet()) { it.id }
                    val added = p.posts.filter { seen.add(it.id) }
                    communityPosts = communityPosts + added
                    communityNext = nextPageToken(page, p.next, added.size)
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    communityError = YouTube.friendlyError(it)
                }
            communityLoading = false
        }
    }

    fun loadMore() {
        val d = details ?: return
        val page = next ?: return
        if (loading) return
        loading = true
        videosMoreError = null
        scope.launch {
            runCatching { YouTube.channelVideos(d, page) }
                .onSuccess { p ->
                    val seen = videos.mapTo(HashSet()) { it.id }
                    val added = p.videos.filter { seen.add(it.id) }
                    videos = videos + added
                    next = nextPageToken(page, p.next, added.size)
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    videosMoreError = YouTube.friendlyError(it)
                }
            loading = false
        }
    }

    fun toggleSubscribe(onError: (String) -> Unit) {
        val id = details?.id ?: return
        val before = subscribed ?: return
        // Rapid taps otherwise fire overlapping toggles that can land
        // out of order and leave the server opposite the UI.
        if (subscribeInFlight) return
        subscribeInFlight = true
        subscribed = !before
        scope.launch {
            try {
                runCatching { InnerTube.setSubscribed(id, !before) }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; subscribed = before; onError("Couldn't update your subscription.") }
            } finally {
                subscribeInFlight = false
            }
        }
    }
}

@Composable
fun ChannelTabStrip(selected: ChannelTab, onSelect: (ChannelTab) -> Unit, modifier: Modifier = Modifier) {
    val isDark = isDarkTheme()
    val isAmoled = ThemeSettings.mode == "amoled"
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChannelTab.entries.forEach { tab ->
            val isSelected = tab == selected
            val background by animateColorAsState(
                targetValue = when {
                    isSelected -> if (isDark || isAmoled) Color.White else Color.Black
                    isAmoled -> Color(0xFF161616)
                    isDark -> Color(0xFF272727)
                    else -> Color(0xFFE5E5E5)
                },
                animationSpec = tween(220, easing = Motion.Emphasized),
                label = "channelTabBackground",
            )
            val foreground by animateColorAsState(
                targetValue = when {
                    isSelected -> if (isDark || isAmoled) Color.Black else Color.White
                    isDark || isAmoled -> Color.White
                    else -> Color(0xFF0F0F0F)
                },
                animationSpec = tween(180, easing = Motion.Emphasized),
                label = "channelTabForeground",
            )
            val scale by animateFloatAsState(
                targetValue = if (isSelected) 1f else 0.94f,
                animationSpec = spring(dampingRatio = 0.7f, stiffness = 700f),
                label = "channelTabScale",
            )
            Box(
                modifier = Modifier
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(RoundedCornerShape(8.dp))
                    .background(background)
                    .pressable(pressedScale = 0.94f) { onSelect(tab) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Post icon = Shorts icon (PlayCircle), per user request.
                    if (tab == ChannelTab.Community) {
                        Icon(
                            if (isSelected) Icons.Rounded.PlayCircle else Icons.Outlined.PlayCircle,
                            contentDescription = null,
                            tint = foreground,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        tab.label,
                    color = foreground,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
fun ChannelScreen(
    state: ChannelState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpen: (VideoItem) -> Unit,
    onOpenShort: (VideoItem) -> Unit,
    onMessage: (String) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    // One scroll state per tab: a shared state carried the Videos
    // scroll offset into Shorts/Community (and back). A fresh tab
    // starts at the top; revisiting restores its own position.
    val listStates = remember { ChannelTab.entries.associateWith { LazyListState() } }
    val list = listStates.getValue(state.activeTab)
    val nearEnd by remember(list) {
        derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 4 }
    }
    // Keyed on the continuation tokens too, so a page that adds no new
    // items still advances; a failed page sets an error (shown with a
    // retry in the footer) and must not auto-retry in a loop.
    LaunchedEffect(
        nearEnd, state.activeTab,
        state.videos.size, state.shorts.size, state.communityPosts.size,
        state.next, state.shortsNext, state.communityNext,
        state.videosMoreError, state.shortsError, state.communityError,
    ) {
        if (!nearEnd) return@LaunchedEffect
        when (state.activeTab) {
            ChannelTab.Videos -> if (state.videos.isNotEmpty() && state.videosMoreError == null) state.loadMore()
            ChannelTab.Shorts -> if (state.shorts.isNotEmpty() && state.shortsError == null) state.loadMoreShorts()
            ChannelTab.Community -> if (state.communityPosts.isNotEmpty() && state.communityError == null) state.loadMoreCommunity()
            else -> {}
        }
    }
    Box(Modifier.fillMaxSize().background(c.surface).overlayTouchBlock()) {
    CollapsingHeaderLayout(
        header = {
        BackScreenHeader(onBack = onBack) {
            ChannelNameWithBadge(
                state.details?.name.orEmpty(),
                verified = state.details?.verified == true,
                modifier = Modifier.weight(1f),
                fontSize = 22.sp,
                maxLines = 1,
                letterSpacing = (-0.6).sp,
            )
        }
        },
    ) { top ->
        val d = state.details
        when {
            d == null && state.error != null -> Box(Modifier.padding(top = top)) { EmptyState(
                Icons.Rounded.CloudOff, "Couldn't load this channel", state.error.orEmpty(),
                action = { PillButton("Try again", state::load) },
            ) }
            d == null -> Box(Modifier.fillMaxWidth().padding(top = top + 60.dp), Alignment.Center) {
                CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(36.dp))
            }
            else -> LazyColumn(state = list, contentPadding = contentPadding.withTop(top)) {
                item(key = "header", contentType = "channel-header") {
                    AnimatedVisibility(
                        visible = true,
                        enter = fadeIn(tween(260, easing = Motion.Emphasized)) +
                            slideInVertically(tween(320, easing = Motion.Emphasized)) { it / 8 },
                    ) {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        if (d.banner != null) {
                            Thumbnail(d.banner, Modifier.fillMaxWidth().aspectRatio(5.6f), radius = 12)
                            Spacer(Modifier.height(16.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ChannelAvatar(d.avatar, d.name, size = 76)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                ChannelNameWithBadge(d.name, verified = d.verified, maxLines = 2)
                                d.handle?.let { handle ->
                                    Spacer(Modifier.height(2.dp))
                                    Text("@$handle", color = c.onSurfaceVariant, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                channelStatLine(d.subscribers, d.videoCount).takeIf { it.isNotBlank() }?.let { stats ->
                                    Text(stats, color = c.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                        state.subscribed?.let { subscribed ->
                            Spacer(Modifier.height(14.dp))
                            ChannelSubscribeButton(subscribed) { state.toggleSubscribe(onMessage) }
                        }
                        if (d.description.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            ContentText(d.description, color = c.onSurfaceVariant, fontSize = 13.5.sp, lineHeight = 19.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    }
                }
                item(key = "tabs", contentType = "channel-tabs") {
                    ChannelTabStrip(selected = state.activeTab, onSelect = { state.selectTab(it) })
                }
                when (state.activeTab) {
                    ChannelTab.Videos -> {
                        if (state.videos.isEmpty() && !state.loading && state.error != null) {
                            item {
                                EmptyState(
                                    Icons.Rounded.CloudOff, "Couldn't load videos", state.error.orEmpty(),
                                    action = { PillButton("Try again", state::load) },
                                )
                            }
                        }
                        items(state.videos, key = { it.id }, contentType = { "video" }) { video ->
                            VideoCard(video, onClick = { onOpen(video) }, modifier = Modifier.animateItem())
                        }
                        if (state.loading || state.videosMoreError != null) item {
                            LoadMoreFooter(state.loading, state.videosMoreError) { state.loadMore() }
                        }
                    }
                    ChannelTab.Shorts -> {
                        if (state.shortsLoading && state.shorts.isEmpty()) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
                                    CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(32.dp))
                                }
                            }
                        } else if (state.shorts.isEmpty()) {
                            item {
                                if (state.shortsError != null) EmptyState(
                                    Icons.Rounded.CloudOff, "Couldn't load Shorts", state.shortsError.orEmpty(),
                                    action = { PillButton("Try again", state::loadShorts) },
                                ) else EmptyState(
                                    Icons.Rounded.CloudOff,
                                    "No Shorts yet",
                                    "This channel hasn't posted any Shorts.",
                                )
                            }
                        } else {
                            items(state.shorts.chunked(3), key = { row -> row.first().id }, contentType = { "shorts-row" }) { row ->
                                ShortsRow(row, onOpenShort, Modifier.animateItem())
                            }
                            if (state.shortsLoading || state.shortsError != null) item {
                                LoadMoreFooter(state.shortsLoading, state.shortsError) { state.loadMoreShorts() }
                            }
                        }
                    }
                    ChannelTab.Live -> {
                        if (state.liveLoading) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
                                    CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(32.dp))
                                }
                            }
                        } else if (state.liveVideos.isEmpty()) {
                            item {
                                if (state.liveError != null) EmptyState(
                                    Icons.Rounded.CloudOff, "Couldn't load live streams", state.liveError.orEmpty(),
                                    action = { PillButton("Try again", state::loadLive) },
                                ) else EmptyState(
                                    Icons.Rounded.CloudOff,
                                    "No live streams",
                                    "This channel has no active live streams or past live broadcasts.",
                                )
                            }
                        } else {
                            items(state.liveVideos, key = { it.id }, contentType = { "video" }) { video ->
                                VideoCard(video, onClick = { onOpen(video) }, modifier = Modifier.animateItem())
                            }
                        }
                    }
                    ChannelTab.Community -> {
                        if (state.communityLoading && state.communityPosts.isEmpty()) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
                                    CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(32.dp))
                                }
                            }
                        } else if (state.communityPosts.isEmpty()) {
                            item {
                                if (state.communityError != null) EmptyState(
                                    Icons.Rounded.CloudOff, "Couldn't load posts", state.communityError.orEmpty(),
                                    action = { PillButton("Try again", state::loadCommunity) },
                                ) else EmptyState(
                                    Icons.Rounded.CloudOff,
                                    "No community posts",
                                    "This channel hasn't posted anything to their community tab yet.",
                                )
                            }
                        } else {
                            items(state.communityPosts, key = { it.id }, contentType = { "community-post" }) { post -> CommunityCard(post) }
                            if (state.communityLoading || state.communityError != null) item {
                                LoadMoreFooter(state.communityLoading, state.communityError) { state.loadMoreCommunity() }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

/** Pagination footer: spinner only while loading; a failed page shows
 *  the error with a retry instead of spinning forever. */
@Composable
private fun LoadMoreFooter(loading: Boolean, error: String?, onRetry: () -> Unit) {
    val c = MaterialTheme.colorScheme
    if (error != null && !loading) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(error, color = c.onSurfaceVariant, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            PillButton("Try again", onRetry)
        }
    } else {
        Box(Modifier.fillMaxWidth().padding(28.dp), Alignment.Center) {
            CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(32.dp))
        }
    }
}

@Composable
private fun ChannelSubscribeButton(subscribed: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (subscribed) c.secondaryContainer else c.onSurface,
        animationSpec = tween(240, easing = Motion.Emphasized),
        label = "subscribeContainer",
    )
    val content by animateColorAsState(
        targetValue = if (subscribed) c.onSecondaryContainer else c.surface,
        animationSpec = tween(240, easing = Motion.Emphasized),
        label = "subscribeContent",
    )
    Row(
        Modifier
            .squishOn(subscribed)
            .fillMaxWidth()
            .height(46.dp)
            .pressable(onClick = onClick)
            .clip(CircleShape)
            .background(container),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (subscribed) {
            FlourishIcon(Icons.Rounded.NotificationsActive, null, active = true, kind = Flourish.Ring, tint = content, size = 18.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(if (subscribed) I18n.t("subscribed", "Subscribed") else I18n.t("subscribe", "Subscribe"), color = content, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
    }
}

@Composable
private fun ShortsRow(row: List<VideoItem>, onOpen: (VideoItem) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row.forEach { video -> ShortTile(video, Modifier.weight(1f), onOpen) }
        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun ShortTile(video: VideoItem, modifier: Modifier, onOpen: (VideoItem) -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(9f / 16f)
            .clip(RoundedCornerShape(14.dp))
            .pressable(pressedScale = 0.95f) { onOpen(video) },
    ) {
        Thumbnail(video.thumbnail, Modifier.fillMaxSize(), radius = 0, videoId = video.id)
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.5f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.78f),
                    ),
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(9.dp),
        ) {
            Text(
                video.title,
                color = Color.White,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            video.views.takeIf { it > 0 }?.let {
                Spacer(Modifier.height(3.dp))
                Text(
                    "${formatCount(it)} views",
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
