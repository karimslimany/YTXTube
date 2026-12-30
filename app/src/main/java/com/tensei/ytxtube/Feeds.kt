package com.tensei.ytxtube

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch


@Stable
class FeedState(
    private val scope: CoroutineScope,
    




    private val freshOnRefresh: Boolean = false,
    private val loader: suspend (next: String?) -> FeedPage,
) {
    var videos by mutableStateOf<List<VideoItem>>(emptyList())
        private set
    /** Shorts shelf items carried by the first page (Home). */
    var shorts by mutableStateOf<List<VideoItem>>(emptyList())
        private set
    /** Channel community posts woven into the feed, YouTube-style. */
    var posts by mutableStateOf<List<CommunityPost>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    var generation by mutableStateOf(0)
        private set

    var refreshing by mutableStateOf(false)
        private set
    private var next: String? = null
    private var loaded = false
    private var lastLoadedAtMs = 0L

    private val shown = HashSet<String>()
    private val maxShown = 500
    private var job: Job? = null
    val hasMore get() = next != null

    fun ensureLoaded() { if (!loaded && !loading) refresh() }

    /** Reload when the last successful load is older than [maxAgeMs]. */
    fun refreshIfStale(maxAgeMs: Long) {
        if (loading) return
        if (!loaded || System.currentTimeMillis() - lastLoadedAtMs > maxAgeMs) refresh()
    }

    fun refresh() {
        loaded = true
        loading = true
        refreshing = videos.isNotEmpty()
        error = null
        job?.cancel()
        val myJob = scope.launch {
            try {
                val page = if (freshOnRefresh && shown.isNotEmpty()) loadFresh() else loader(null)
                lastLoadedAtMs = System.currentTimeMillis()
                videos = page.videos
                posts = page.posts
                if (page.shorts.isNotEmpty()) shorts = page.shorts
                next = page.next
                generation++
                if (freshOnRefresh) {
                    if (shown.size > maxShown) shown.clear()
                    page.videos.forEach { v -> shown += v.id }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                error = friendly(t)
            } finally {
                if (job === coroutineContext[Job]) {
                    loading = false
                    refreshing = false
                }
            }
        }
        job = myJob
    }

    fun loadMore() {
        val token = next ?: return
        if (loading) return
        loading = true
        val myJob = scope.launch {
            try {
                val page = loader(token)
                val seen = videos.mapTo(HashSet()) { it.id }
                val added = page.videos.filter { seen.add(it.id) }
                videos = videos + added
                val seenPosts = posts.mapTo(HashSet()) { it.id }
                posts = posts + page.posts.filter { seenPosts.add(it.id) }
                if (freshOnRefresh) {
                    if (shown.size > maxShown) shown.clear()
                    added.forEach { v -> shown += v.id }
                }
                next = page.next
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                error = friendly(t)
            } finally {
                if (job === coroutineContext[Job]) loading = false
            }
        }
        job = myJob
    }

    private suspend fun loadFresh(): FeedPage {
        val first = loader(null)
        val fresh = LinkedHashMap<String, VideoItem>()
        var token = first.next
        first.videos.filter { it.id !in shown }.forEach { fresh[it.id] = it }
        var pages = 1
        while (fresh.size < FRESH_TARGET && token != null && pages < FRESH_PAGES) {
            val page = loader(token)
            page.videos.filter { it.id !in shown }.forEach { fresh.putIfAbsent(it.id, it) }
            token = page.next
            pages++
        }
        if (fresh.isEmpty()) return first
        return FeedPage(fresh.values.toList(), token, shorts = first.shorts, posts = first.posts)
    }

    fun reset() {
        job?.cancel()
        shown.clear()
        videos = emptyList(); shorts = emptyList(); posts = emptyList(); next = null; loaded = false; loading = false; error = null
    }

    private companion object {
        const val FRESH_TARGET = 16
        const val FRESH_PAGES = 5
    }

    private fun friendly(t: Throwable) = when (t) {
        is NotSignedInException -> "You're signed out."
        else -> t.message?.takeIf { it.startsWith("YouTube") } ?: YouTube.friendlyError(t)
    }
}


@Stable
class LibraryData(scope: CoroutineScope) {

    val home = FeedState(scope, freshOnRefresh = true) { InnerTube.homeFeed(it) }
    val subscriptions = FeedState(scope) {
        // Signed out: serve the on-device subscriptions imported from a
        // Takeout CSV (#45) instead of failing with "signed out".
        if (Account.signedIn) InnerTube.subscriptionsFeed(it)
        else if (it == null) LocalSubscriptions.feed()
        else FeedPage(emptyList(), null)
    }
    val history = FeedState(scope) { InnerTube.history(it) }
    var channels by mutableStateOf<List<ChannelRef>>(emptyList())
        private set
    var playlists by mutableStateOf<List<PlaylistRef>>(emptyList())
        private set
    private val scope = scope

    fun loadChannels() = scope.launch {
        runCatching { InnerTube.channels() }
            .onSuccess { channels = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }
    fun loadPlaylists() = scope.launch {
        runCatching { InnerTube.playlists() }
            .onSuccess { playlists = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    fun playlistFeed(id: String) = FeedState(scope) {
        if (id.startsWith(LocalPlaylists.ID_PREFIX)) {
            FeedPage(LocalPlaylists.videosFor(id), null)
        } else if (id == "MDL") {
            val items = Downloads.musicDownloads.map { it.toVideoItem() }
            FeedPage(items, null)
        } else if (id == "DL") {
            FeedPage(emptyList(), null)
        } else {
            InnerTube.playlist(id, it)
        }
    }

    fun reset() {
        home.reset(); subscriptions.reset(); history.reset()
        channels = emptyList(); playlists = emptyList()
    }
}






@Composable
fun rememberScrollToTop(signal: Int): LazyListState {
    val state = rememberLazyListState()
    val initial = remember { signal }
    LaunchedEffect(signal) { if (signal != initial) state.animateScrollToItem(0) }
    return state
}


@Composable
fun FeedList(
    feed: FeedState,
    contentPadding: PaddingValues,
    onOpen: (VideoItem) -> Unit,
    header: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit = {},
    scrollToTop: Int = 0,
    pullToRefresh: Boolean = true,

    indicatorTop: Dp = 0.dp,

    videos: List<VideoItem>? = null,

    filterScrollKey: Any? = null,

    channelAvatarSeed: Map<String, String?> = emptyMap(),

    /** When non-empty, a YouTube-style Shorts shelf is woven into the list. */
    shortsShelf: List<VideoItem> = emptyList(),
    onOpenShort: (VideoItem) -> Unit = {},
    /** Home only: also fetch community posts from channels. */
    channelPosts: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val hiddenVersion = HiddenStore.version
    var category by remember { mutableStateOf("Home") }
    val allFeedVideos = (videos ?: feed.videos).filter { !HiddenStore.isHidden(it) }
    val listVideos = when (category) {
        "Live" -> allFeedVideos.filter { it.isLive }
        "Podcasts" -> allFeedVideos.filter { it.durationSec >= 1200 }
        "Music" -> allFeedVideos.filter {
            val text = (it.title + " " + it.channel).lowercase()
            "music" in text || "song" in text || "أغنية" in text || "موسيقى" in text
        }
        else -> allFeedVideos
    }
    val showPosts = channelPosts && category == "Home"
    val fetched = rememberHomePosts(feed.generation, if (showPosts) listVideos else emptyList())
    val feedPosts = if (showPosts) (feed.posts + fetched).distinctBy { it.id } else feed.posts
    val scope = rememberCoroutineScope()
    LaunchedEffect(listVideos, channelAvatarSeed) {
        ChannelAvatars.resolve(scope, listVideos, channelAvatarSeed)
    }
    val list = rememberScrollToTop(scrollToTop)

    LaunchedEffect(feed.generation, filterScrollKey) { list.scrollToItem(0) }
    val playerOpen = LocalPlayerOpen.current
    val previewId by remember(playerOpen) {
        derivedStateOf {
            if (playerOpen || NetworkSpeed.isOnMobileData() || PowerSaver.active) null
            else list.layoutInfo.visibleItemsInfo
                .firstOrNull { it.offset >= -50 && it.key is String && listVideos.any { v -> v.id == it.key } }
                ?.key as? String
        }
    }
    val nearEnd by remember {
        derivedStateOf {
            val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= list.layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, listVideos.size) { if (nearEnd && listVideos.isNotEmpty()) feed.loadMore() }
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    LaunchedEffect(scrollToTop) { if (scrollToTop > 0) gridState.animateScrollToItem(0) }
    PullToRefresh(enabled = pullToRefresh, refreshing = feed.refreshing, onRefresh = feed::refresh, topPadding = indicatorTop) {
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(320.dp),
        state = gridState,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        header()
        item(key = "category_chips", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(listOf("Home", "Subs", "Music", "Live", "Podcasts")) { label ->
                    val selected = category == label
                    Text(
                        label,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = c.onSurface,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (selected) Color(0xFF2A1218).copy(alpha = 0.85f) else Color.Transparent)
                            .then(
                                if (selected) Modifier.border(
                                    1.dp,
                                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                                        listOf(Color(0xFFFF4D6D).copy(alpha = 0.55f), Color(0xFF8E2434).copy(alpha = 0.35f)),
                                    ),
                                    RoundedCornerShape(50),
                                ) else Modifier,
                            )
                            .clickable { category = label }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                }
            }
        }
        // Channel posts appear between videos, like the regular YouTube app.
        val shelfAt = if (shortsShelf.isNotEmpty()) minOf(4, listVideos.size) else -1
        var postIndex = 0
        listVideos.chunked(6).forEachIndexed { chunkIndex, chunk ->
            items(count = chunk.size, key = { chunk[it].id }) { index ->
                val video = chunk[index]
                VideoCard(video, onClick = { onOpen(video) }, preview = video.id == previewId)
            }
            if (chunkIndex == 0 && shelfAt >= 0) {
                item(key = "shorts_shelf", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { ShortsShelf(shortsShelf, onOpenShort) }
            }
            feedPosts.getOrNull(postIndex)?.let { post ->
                postIndex++
                item(key = "post-" + post.id, span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { CommunityCard(post, onOpenVideo = onOpen) }
            }
        }
        when {


            feed.error != null && listVideos.isEmpty() -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    icon = Icons.Rounded.CloudOff,
                    title = "Couldn't load this",
                    body = feed.error.orEmpty(),
                    action = { PillButton("Try again", { feed.refresh() }) },
                )
            }
            feed.loading || feed.hasMore -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(28.dp), Alignment.Center) {
                    CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(32.dp))
                }
            }
        }
    }
    }
}





@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PullToRefresh(enabled: Boolean, refreshing: Boolean, onRefresh: () -> Unit, topPadding: Dp = 0.dp, content: @Composable () -> Unit) {
    if (!enabled) { content(); return }
    val c = MaterialTheme.colorScheme
    val pull = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        state = pull,
        indicator = {
            androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                state = pull, isRefreshing = refreshing,
                containerColor = c.primaryContainer, color = c.onPrimaryContainer,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = topPadding),
            )
        },
    ) { content() }
}


/** YouTube-style Shorts shelf for Home: a titled horizontal row of portrait cards. */
@Composable
fun ShortsShelf(shorts: List<VideoItem>, onOpenShort: (VideoItem) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.PlayCircle,
                contentDescription = null,
                tint = c.error,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                I18n.t("tab_shorts", "Shorts"),
                fontWeight = FontWeight.ExtraBold,
                fontSize = 17.sp,
                color = c.onSurface,
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(shorts.take(8), key = { "shelf-" + it.id }) { short ->
                Column(
                    Modifier
                        .width(112.dp)
                        .pressable(pressedScale = 0.96f) { onOpenShort(short) },
                ) {
                    Thumbnail(short.thumbnail, Modifier.fillMaxWidth().aspectRatio(3f / 4f), radius = 12, videoId = short.id)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        short.title,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = c.onSurface,
                    )
                    if (short.views > 0) {
                        Text(
                            formatCount(short.views) + " " + I18n.t("views", "views"),
                            fontSize = 11.5.sp,
                            color = c.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

