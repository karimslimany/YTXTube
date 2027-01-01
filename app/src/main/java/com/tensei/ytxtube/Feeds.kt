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


/** Next continuation, or null when the server repeats the token with no new items (would loop). */
internal fun nextPageToken(current: String?, next: String?, newItems: Int): String? =
    if (next != null && next == current && newItems == 0) null else next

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
    // Observable so FeedList's load-more effect can key on it: a page
    // adding no new items otherwise never retriggers the effect.
    var nextToken by mutableStateOf<String?>(null)
        private set
    /** Set only by a failed load-more (not refresh), for the footer retry. */
    var loadMoreError by mutableStateOf<String?>(null)
        private set
    // Bumped by refresh/reset: a blocking loader can return after its
    // job was cancelled, and its page must not overwrite the newer load.
    private var loadGeneration = 0
    private var loaded = false
    private var lastLoadedAtMs = 0L

    private val shown = HashSet<String>()
    private val maxShown = 500
    private var job: Job? = null
    val hasMore get() = nextToken != null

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
        loadMoreError = null
        job?.cancel()
        val gen = ++loadGeneration
        val myJob = scope.launch {
            try {
                val page = if (freshOnRefresh && shown.isNotEmpty()) loadFresh() else loader(null)
                if (gen != loadGeneration) return@launch
                lastLoadedAtMs = System.currentTimeMillis()
                videos = page.videos
                posts = page.posts
                if (page.shorts.isNotEmpty()) shorts = page.shorts
                nextToken = page.next
                generation++
                if (freshOnRefresh) {
                    if (shown.size > maxShown) shown.clear()
                    page.videos.forEach { v -> shown += v.id }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (gen == loadGeneration) error = friendly(t)
            } finally {
                if (gen == loadGeneration && job === coroutineContext[Job]) {
                    loading = false
                    refreshing = false
                }
            }
        }
        job = myJob
    }

    fun loadMore() {
        val token = nextToken ?: return
        if (loading) return
        loading = true
        loadMoreError = null
        error = null
        val gen = loadGeneration
        val myJob = scope.launch {
            try {
                val page = loader(token)
                if (gen != loadGeneration) return@launch
                val seen = videos.mapTo(HashSet()) { it.id }
                val added = page.videos.filter { seen.add(it.id) }
                videos = videos + added
                val seenPosts = posts.mapTo(HashSet()) { it.id }
                val addedPosts = page.posts.filter { seenPosts.add(it.id) }
                posts = posts + addedPosts
                if (freshOnRefresh) {
                    if (shown.size > maxShown) shown.clear()
                    added.forEach { v -> shown += v.id }
                }
                // Same token again with nothing new: pagination would
                // loop forever re-fetching this page. Stop.
                nextToken = nextPageToken(token, page.next, added.size + addedPosts.size)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (gen == loadGeneration) {
                    error = friendly(t)
                    loadMoreError = error
                }
            } finally {
                if (gen == loadGeneration && job === coroutineContext[Job]) loading = false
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
            val before = fresh.size
            page.videos.filter { it.id !in shown }.forEach { fresh.putIfAbsent(it.id, it) }
            // Same token + nothing new = loop; stop paginating.
            token = nextPageToken(token, page.next, fresh.size - before)
            pages++
        }
        if (fresh.isEmpty()) return first
        return FeedPage(fresh.values.toList(), token, shorts = first.shorts, posts = first.posts)
    }

    fun reset() {
        loadGeneration++
        job?.cancel()
        shown.clear()
        videos = emptyList(); shorts = emptyList(); posts = emptyList(); nextToken = null; loaded = false; loading = false; error = null; loadMoreError = null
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
    val music = FeedState(scope) { YouTube.searchPage("music", it) }
    val live = FeedState(scope) { YouTube.searchPage("live", it, liveOnly = true) }
    val podcasts = FeedState(scope) { YouTube.searchPage("podcast", it) }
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
        music.reset(); live.reset(); podcasts.reset()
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
) {
    val c = MaterialTheme.colorScheme
    val hiddenVersion = HiddenStore.version
    val source = videos ?: feed.videos
    val listVideos = remember(source, hiddenVersion) { source.filter { !HiddenStore.isHidden(it) }.distinctBy { it.id } }
    val scope = rememberCoroutineScope()
    LaunchedEffect(listVideos, channelAvatarSeed) {
        ChannelAvatars.resolve(scope, listVideos, channelAvatarSeed)
    }
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    LaunchedEffect(feed.generation, filterScrollKey) { gridState.scrollToItem(0) }
    // Read the grid that is actually on screen: the old list state was never attached,
    // so "near the end" was always true and pages kept loading on their own.
    val nearEnd by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    // Keyed on the token as well as size, and never auto-retries after
    // a failed page (the footer offers a manual retry instead).
    LaunchedEffect(nearEnd, listVideos.size, feed.nextToken, feed.loadMoreError) {
        if (nearEnd && listVideos.isNotEmpty() && feed.loadMoreError == null) feed.loadMore()
    }
    val initialScroll = remember { scrollToTop }
    LaunchedEffect(scrollToTop) { if (scrollToTop != initialScroll) gridState.animateScrollToItem(0) }
    PullToRefresh(enabled = pullToRefresh, refreshing = feed.refreshing, onRefresh = feed::refresh, topPadding = indicatorTop) {
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(320.dp),
        state = gridState,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        header()
        // Channel posts appear between videos, like the regular YouTube app.
        val shelfAt = if (shortsShelf.isNotEmpty()) minOf(4, listVideos.size) else -1
        var postIndex = 0
        listVideos.chunked(6).forEachIndexed { chunkIndex, chunk ->
            items(count = chunk.size, key = { chunk[it].id }, contentType = { "video" }) { index ->
                val video = chunk[index]
                VideoCard(video, onClick = { onOpen(video) })
            }
            if (chunkIndex == 0 && shelfAt >= 0) {
                item(key = "shorts_shelf", contentType = "shorts-shelf", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { ShortsShelf(shortsShelf, onOpenShort) }
            }
            feed.posts.getOrNull(postIndex)?.let { post ->
                postIndex++
                item(key = "post-" + post.id, contentType = "community-post", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { CommunityCard(post) }
            }
        }
        when {
            feed.loadMoreError != null && listVideos.isNotEmpty() -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(feed.loadMoreError.orEmpty(), color = c.onSurfaceVariant, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    PillButton(I18n.t("try_again", "Try again"), onClick = { feed.loadMore() })
                }
            }
            feed.error != null && listVideos.isEmpty() -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    icon = Icons.Rounded.CloudOff,
                    title = "Couldn't load this",
                    body = feed.error.orEmpty(),
                    action = { PillButton("Try again", { feed.refresh() }) },
                )
            }
            feed.loading -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(28.dp), Alignment.Center) {
                    CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(32.dp))
                }
            }
            feed.generation > 0 && listVideos.isEmpty() -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    icon = Icons.Rounded.CloudOff,
                    title = I18n.t("nothing_here", "Nothing here right now"),
                    body = I18n.t("pull_or_retry", "Pull down or try again."),
                    action = { PillButton(I18n.t("try_again", "Try again"), { feed.refresh() }) },
                )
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

