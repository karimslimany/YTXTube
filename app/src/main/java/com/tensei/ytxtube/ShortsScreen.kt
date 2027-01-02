package com.tensei.ytxtube

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.TextureView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import org.schabi.newpipe.extractor.stream.Stream
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.AdaptationSet
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Period
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.ByteArrayInputStream


@Stable
/**
 * The first Shorts page, warmed in the background shortly after the app
 * opens (see the warm-up in MainActivity) so tapping the Shorts tab shows
 * Shorts immediately instead of waiting on feed requests + extraction.
 */
object ShortsWarmCache {
    @Volatile
    var page: FeedPage? = null

    @Volatile
    var atMs: Long = 0L

    fun freshPage(): FeedPage? {
        val p = page ?: return null
        return if (System.currentTimeMillis() - atMs < 3 * 60_000L) p else null
    }

    fun store(p: FeedPage) {
        page = p
        atMs = System.currentTimeMillis()
    }
}

private class ShortsFeedState(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val seed: VideoItem? = null,
) {
    var videos by mutableStateOf(seed?.let { listOf(it) } ?: emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var next: String? = null
    private var loaded = false

    private val seen = HashSet<String>()

    fun load(ctx: Context? = null) {
        if (loading || loaded) return
        // Opening Shorts is play intent: start the lazy PoToken
        // WebView/BotGuard warm-up now, in parallel with the feed
        // fetch, instead of when the first extraction prefetch
        // lands — first-Short startup paid the mint serially.
        YTXTubeApplication.prewarmPoToken()
        loading = true
        error = null
        // Instant start from the warmed first page when there is one; a
        // fresh page is still fetched behind it and only appends new items,
        // so the pager never jumps under the user.
        val warm = if (seed == null) ShortsWarmCache.freshPage() else null
        if (warm != null && warm.videos.isNotEmpty()) {
            videos = merge(warm.videos)
            seen += videos.map { it.id }
            next = warm.next
            loaded = true
            StreamCache.prefetchAll(videos.take(shortsPrefetchCount(PowerSaver.active, PowerSaver.thermalSevere)).map { it.id })
        }
        scope.launch {
            runCatching { InnerTube.shorts(null, seen) }
                .onSuccess { page ->
                    if (warm != null) {
                        val extra = page.videos.filter { it.id !in seen }
                        if (extra.isNotEmpty()) {
                            videos = videos + extra
                            seen += extra.map { it.id }
                        }
                        if (!page.next.isNullOrBlank()) next = page.next
                    } else {
                        videos = merge(page.videos)
                        seen += videos.map { it.id }
                        next = page.next
                        loaded = true
                        if (videos.isEmpty()) error = "No Shorts found for this account."
                        // Start resolving streams the moment the list lands,
                        // not when the pager settles — extraction is the
                        // slow part, and the first Shorts should be warm.
                        StreamCache.prefetchAll(videos.take(shortsPrefetchCount(PowerSaver.active, PowerSaver.thermalSevere)).map { it.id })
                    }
                }
                .onFailure { if (warm == null) error = YouTube.friendlyError(it) }
            loading = false
        }
    }

    fun refresh(ctx: Context? = null) {
        if (refreshing || loading) return
        refreshing = true
        error = null
        scope.launch {
            val token = next
            val page = runCatching { InnerTube.newShorts(seen, token) }.getOrNull()
            if (page != null && page.videos.isNotEmpty()) {
                val fresh = page.videos.filter { it.id !in seen }
                val list = if (fresh.isNotEmpty()) fresh else page.videos
                videos = list
                seen += list.map { it.id }
                next = page.next ?: token
                loaded = true
                error = null
            } else {
                error = "Couldn't load new Shorts. Check your connection."
            }
            refreshing = false
        }
    }

    private fun merge(page: List<VideoItem>): List<VideoItem> {
        val merged = LinkedHashMap<String, VideoItem>()
        seed?.let { merged[it.id] = it }
        page.forEach { merged.putIfAbsent(it.id, it) }
        return merged.values.toList()
    }

    fun loadMore(ctx: Context? = null) {
        if (loading) return
        loading = true
        scope.launch {
            val token = next
            runCatching { InnerTube.shorts(token, seen) }
                .onSuccess { page ->
                    val known = videos.mapTo(HashSet()) { it.id }
                    val newItems = page.videos.filter { known.add(it.id) }
                    if (newItems.isNotEmpty()) {
                        videos = videos + newItems
                        seen += newItems.map { it.id }
                        StreamCache.prefetchAll(newItems.take(shortsPrefetchCount(PowerSaver.active, PowerSaver.thermalSevere)).map { it.id })
                    }
                    next = page.next ?: "anon_shorts:${(videos.size / 10) % 9}:start"
                }
            loading = false
        }
    }
}

@Composable
fun ShortsScreen(
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onSearch: () -> Unit,
    bottomInset: Dp = 0.dp,
    startItem: VideoItem? = null,
    active: Boolean = true,
    onOpenChannel: (String) -> Unit = {},
    onCommentsOpenChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    val view = androidx.compose.ui.platform.LocalView.current
    val dark = isDarkTheme()
    DisposableEffect(dark) {
        val activity = view.context as? androidx.activity.ComponentActivity
        val window = activity?.window ?: (view.context as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            controller?.isAppearanceLightStatusBars = !dark
            controller?.isAppearanceLightNavigationBars = !dark
            if (activity != null) {
                val barStyle = if (dark) {
                    androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                runCatching {
                    activity.enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                    controller?.isAppearanceLightStatusBars = !dark
                    controller?.isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }
    val feed = remember(startItem?.id) { ShortsFeedState(scope, startItem) }
    LaunchedEffect(feed) { feed.load(context) }

    val pager = rememberPagerState(pageCount = { feed.videos.size })
    val page = if (feed.videos.isEmpty()) 0 else pager.settledPage.coerceIn(0, feed.videos.lastIndex)
    // Where the pager is HEADING, known the moment the finger lifts. Flow
    // keys all preloading on this instead of the settled page — waiting for
    // the snap to finish started the next Short a snap late.
    val targetPage = if (feed.videos.isEmpty()) 0 else pager.targetPage.coerceIn(0, feed.videos.lastIndex)
    val current = feed.videos.getOrNull(page)
    // Live views for async work that outlives a composition (error
    // recovery, retry, subscribe rollback, pending tap): a plain
    // captured `current`/`active` would be the stale value from when
    // the coroutine was launched, not the page now on screen.
    val currentIdState = rememberUpdatedState(current?.id)
    val activeState = rememberUpdatedState(active)

    LaunchedEffect(page, feed.videos.size) {
        if (feed.videos.isNotEmpty() && page >= feed.videos.lastIndex - 3) {
            feed.loadMore(context)
        }
    }

    // One shared preload manager and player: the next Short is prepared inside the
    // manager, and the wrapped source is handed to the player so a swipe starts on
    // samples that are already buffered instead of rebuilding the source.
    val preload = remember { ShortsPreloader(context) }
    val exo = preload.player
    // Shorts write to the account's online history too (#54), not only the
    // local on-device list.
    val watchTime = remember { WatchTimeReporter(exo).also(exo::addListener) }
    DisposableEffect(Unit) {
        onDispose {
            // Resume-from-stopping-point: persist where this Short stopped.
            exo.currentMediaItem?.mediaId?.let { id ->
                ShortsResume.save(
                    context, id, exo.currentPosition,
                    exo.duration.takeIf { it > 0 } ?: 0L,
                    isLive = feed.videos.firstOrNull { it.id == id }?.isLive == true,
                    force = true,
                )
            }
            // release(), not finish(): finish only flushes the final
            // ping and leaves the reporter's single-thread executor
            // (and its thread) alive for every Shorts visit.
            watchTime.release()
            exo.removeListener(watchTime)
            exo.release()
            preload.release()
        }
    }

    val pip = LocalPictureInPicture.current
    val inPip = pip?.active == true

    DisposableEffect(exo) {
        (context as? MainActivity)?.also { act ->
            act.shortsPlayerHolder = exo
            act.playerHolder?.controller?.pause()
        }
        onDispose {
            if ((context as? MainActivity)?.shortsPlayerHolder == exo) {
                (context as? MainActivity)?.shortsPlayerHolder = null
            }
            pip?.updateAutoPip(false)
        }
    }

    LaunchedEffect(Unit) {
        pip?.updateAutoPip(false)
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, exo) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            // Background: keep playing audio only (no PiP), video track off
            // to save data/battery; restore video when back in foreground.
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                        .build()
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, false)
                        .build()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    var resumeAfterOverlay by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (!active) {
            resumeAfterOverlay = exo.playWhenReady
            exo.currentMediaItem?.mediaId?.let { id ->
                ShortsResume.save(
                    context, id, exo.currentPosition,
                    exo.duration.takeIf { it > 0 } ?: 0L,
                    isLive = feed.videos.firstOrNull { it.id == id }?.isLive == true,
                    // Leaving the screen: don't let the persist
                    // throttle drop this if the process dies behind
                    // the overlay.
                    force = true,
                )
            }
            exo.pause()
        } else if (resumeAfterOverlay) {
            resumeAfterOverlay = false
            exo.playWhenReady = true
        }
    }

    // Start playback only while this screen is the active surface.
    // A source that finishes loading behind an overlay (channel,
    // search, expanded player) must not start playing audio under
    // it; remember the intent so becoming active resumes it instead.
    fun playIfActive() {
        if (activeState.value) exo.play() else resumeAfterOverlay = true
    }

    var info by remember { mutableStateOf<StreamInfo?>(null) }
    var playError by remember { mutableStateOf<String?>(null) }
    // The Short whose first frame has actually rendered (Flow-style poster
    // handoff): the current page keeps its thumbnail over the surface until
    // this matches, so a swipe never flashes a black screen while the
    // preloaded source's first frame is still decoding.
    var renderedId by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(true) }
    // Actual rendering state (isPlaying), distinct from playWhenReady above:
    // the progress poll below only runs while frames are really advancing.
    var actuallyPlaying by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    // Temporary stall diagnostic (see formatStallDiag): only while a
    // stall lasts over two seconds, so a screenshot names the cause.
    var stallDiag by remember { mutableStateOf<String?>(null) }
    // Startup phase timing for the diag line: when this Short became
    // current, and how long its extraction took.
    var loadStartedAtMs by remember { mutableLongStateOf(0L) }
    var extractMs by remember { mutableLongStateOf(0L) }
    var loading by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var liked by remember { mutableStateOf(false) }
    var disliked by remember { mutableStateOf(false) }
    var likeCount by remember { mutableLongStateOf(-1L) }
    var dislikes by remember { mutableLongStateOf(-1L) }
    var likeBump by remember { mutableIntStateOf(0) }
    var dislikeBump by remember { mutableIntStateOf(0) }
    var subscribed by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // Set the moment the user taps like/dislike on this Short, so the
    // slower account-state fetch can never overwrite their tap.
    var likeTouched by remember { mutableStateOf(false) }
    val comments = remember { CommentsState(scope) }
    var commentsOpen by remember { mutableStateOf(false) }
    var commentsLoadedId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(commentsOpen) { onCommentsOpenChange(commentsOpen) }
    var overlayWasPlaying by remember { mutableStateOf(false) }
    var scrubbing by remember { mutableStateOf(false) }
    // Short id that already used its one error-recovery retry (item 6).
    var errorRetriedId by remember { mutableStateOf<String?>(null) }
    var scrubPosition by remember { mutableLongStateOf(0L) }

    fun togglePlayback() {
        // While the player is buffering, a tap should keep playback wanted
        // instead of turning playWhenReady off and creating the old dead pause.
        if (exo.playWhenReady && exo.playbackState == Player.STATE_READY) {
            exo.pause()
        } else {
            exo.playWhenReady = true
        }
    }

    fun resumeAfterOverlayPanel() {
        if (overlayWasPlaying && active) exo.playWhenReady = true
        overlayWasPlaying = false
    }


    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            // The pause/play overlay follows playWhenReady, not isPlaying. While
            // ExoPlayer is buffering isPlaying is false even though playback is
            // wanted, which used to show a dead pause button that could not resume.
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playing = playWhenReady
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                actuallyPlaying = isPlaying
                if (isPlaying) playing = true
                position = exo.currentPosition.coerceAtLeast(0L)
                duration = exo.duration.takeIf { it > 0 } ?: 0L
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                // Seeks and the repeat-one loop wrap land here; keep the
                // progress bar exact without waiting for the next poll tick.
                position = newPosition.positionMs.coerceAtLeast(0L)
                duration = exo.duration.takeIf { it > 0 } ?: 0L
            }

            override fun onRenderedFirstFrame() {
                renderedId = exo.currentMediaItem?.mediaId
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                position = exo.currentPosition.coerceAtLeast(0L)
                duration = exo.duration.takeIf { it > 0 } ?: 0L
                if (state == Player.STATE_READY) {
                    loading = false
                    playError = null
                    // Recovery worked: re-arm the one-shot retry so a
                    // LATER, distinct failure (e.g. the rebuilt URL
                    // expiring mid-Short) can recover too. An immediate
                    // re-error never reaches READY, so this cannot loop.
                    if (errorRetriedId == exo.currentMediaItem?.mediaId) {
                        errorRetriedId = null
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // Shorts stream URLs expire fast: drop the cached extraction
                // and rebuild this Short once from a fresh one instead of
                // stopping on the error. One retry per Short, never a loop.
                val failedId = exo.currentMediaItem?.mediaId
                if (failedId.isNullOrBlank() || failedId == errorRetriedId) {
                    loading = false
                    playError = error.message ?: "Playback failed."
                    return
                }
                errorRetriedId = failedId
                // Where playback died: the rebuilt source resumes here
                // instead of restarting the Short from 0.
                val resumeAtMs = shortsRecoverySeekMs(exo.currentPosition, exo.duration)
                loading = true
                playError = null
                scope.launch {
                    val recovered = withContext(Dispatchers.IO) {
                        StreamCache.invalidate(failedId)
                        runCatching { StreamCache.getOrLoad(failedId) }.getOrNull()
                    }
                    // The user may have swiped away while re-extracting.
                    // The player's media id still names the old Short
                    // until the new page's source lands, so check the
                    // live current id too, not only the player's.
                    if (exo.currentMediaItem?.mediaId != failedId) return@launch
                    if (currentIdState.value != failedId) return@launch
                    val source = recovered?.let { shortsSource(context, it, failedId) }
                    if (currentIdState.value != failedId) return@launch
                    if (source == null) {
                        loading = false
                        playError = error.message ?: "Playback failed."
                        return@launch
                    }
                    info = recovered
                    exo.setMediaSource(source)
                    // Seek before prepare so the first recovered frame
                    // is the pre-error position, not frame 0.
                    if (resumeAtMs > 0) exo.seekTo(resumeAtMs)
                    exo.prepare()
                    playIfActive()
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                // The player now owns the period, so the preload manager can drop
                // its reference without clearing the samples the player is using.
                if (tracks.groups.isNotEmpty()) {
                    preload.releaseAdoptedIfCurrent(exo.currentMediaItem?.mediaId)
                }
            }
        }
        exo.addListener(listener)
        onDispose { exo.removeListener(listener) }
    }
    // Keep the screen on while a Short is actually playing. MainActivity
    // only tracks the main player (its shortsPlayerHolder is a plain var,
    // not snapshot state, so it cannot observe this), and the screen
    // used to dim/sleep mid-Short. On dispose, hand the flag back only
    // if the main player is not playing behind us.
    DisposableEffect(actuallyPlaying, active) {
        view.keepScreenOn = actuallyPlaying && active
        onDispose {
            if ((context as? MainActivity)?.playerHolder?.isPlaying != true) {
                view.keepScreenOn = false
            }
        }
    }
    // Battery: a settled, playing Short caps the panel at 60Hz like
    // long-form playback; swiping (any touch) restores full rate at
    // once so paging stays at 90/120Hz, and the cap re-applies after
    // an idle stretch. Comments/menu/scrubbing release it.
    LaunchedEffect(actuallyPlaying, active, commentsOpen, menuOpen, scrubbing, duration, PowerSaver.active) {
        val cap = if (actuallyPlaying && active && !commentsOpen && !menuOpen && !scrubbing) {
            playbackCapHz(exo.videoFormat?.frameRate ?: 0f, PowerSaver.active)
        } else {
            0f
        }
        RefreshRate.setPlaybackCap(RefreshCapSource.SHORTS, cap)
    }
    DisposableEffect(Unit) {
        onDispose { RefreshRate.setPlaybackCap(RefreshCapSource.SHORTS, 0f) }
    }
    // Progress updates: Player.Listener events do not fire continuously
    // during playback, so a poll is still needed while frames advance —
    // but only then. Paused, buffering, ended or off-screen (inactive)
    // states get exact values from the listener callbacks above and cost
    // zero wakeups; PowerSaver halves the tick rate like the main player.
    LaunchedEffect(exo, active, actuallyPlaying, PowerSaver.active) {
        position = exo.currentPosition.coerceAtLeast(0L)
        duration = exo.duration.takeIf { it > 0 } ?: 0L
        if (!active || !actuallyPlaying) return@LaunchedEffect
        while (true) {
            delay(if (PowerSaver.active) 500 else 200)
            position = exo.currentPosition.coerceAtLeast(0L)
            duration = exo.duration.takeIf { it > 0 } ?: 0L
        }
    }

    LaunchedEffect(buffering, active) {
        stallDiag = null
        if (!buffering || !active) return@LaunchedEffect
        delay(2_000)
        while (buffering && active) {
            val format = exo.videoFormat
            stallDiag = formatStallDiag(
                width = format?.width ?: 0,
                height = format?.height ?: 0,
                codec = format?.codecs,
                bitrateKbps = ((format?.bitrate ?: 0).coerceAtLeast(0)) / 1000,
                aheadMs = exo.bufferedPosition - exo.currentPosition,
                estimateKbps = PlaybackBandwidth.measuredKbps(),
                positionMs = exo.currentPosition,
                preloadCount = preload.activeCount(),
                waitMs = if (loadStartedAtMs > 0) {
                    System.currentTimeMillis() - loadStartedAtMs
                } else {
                    0
                },
                extractMs = extractMs,
            )
            delay(500)
        }
        stallDiag = null
    }

    val currentId = current?.id
    LaunchedEffect(currentId) {
        if (currentId == null) return@LaunchedEffect
        loadStartedAtMs = System.currentTimeMillis()
        extractMs = 0L
        // Save where the previous Short stopped before switching away,
        // so swiping back resumes there instead of restarting at 0.
        exo.currentMediaItem?.mediaId?.takeIf { it != currentId }?.let { prevId ->
            ShortsResume.save(
                context, prevId, exo.currentPosition,
                exo.duration.takeIf { it > 0 } ?: 0L,
                isLive = feed.videos.firstOrNull { it.id == prevId }?.isLive == true,
                // Page change is exactly when this must survive:
                // bypass the persist throttle.
                force = true,
            )
        }
        // 2x (held or locked) belongs to the Short it was set on;
        // the per-page reset misses feed-refresh/id swaps on the
        // same page index, so reset centrally on every id change.
        exo.setPlaybackSpeed(1f)
        val resumePos = if (current?.isLive == true) null
            else ShortsResume.positionFor(
                context, currentId,
                durationMs = (current?.durationSec ?: 0L).coerceAtLeast(0L) * 1_000L,
                isLive = false,
            )
        SeenShorts.markSeen(context, currentId)
        loading = true
        exo.pause()
        info = null
        playError = null
        position = resumePos ?: 0L
        duration = 0L
        liked = false
        disliked = false
        likeCount = -1L
        dislikes = -1L
        likeBump = 0
        dislikeBump = 0
        subscribed = false
        saved = false
        menuOpen = false
        likeTouched = false
        commentsOpen = false
        if (errorRetriedId != currentId) errorRetriedId = null
        comments.clearFor(currentId)
        scrubbing = false

        // Prefetch the comments page in the background so the rail can
        // show the real comment count (and the sheet opens instantly)
        // without delaying playback start.
        launch {
            delay(700)
            if (current?.id == currentId) {
                commentsLoadedId = currentId
                comments.load(currentId)
            }
        }
        launch {
            val count = withContext(Dispatchers.IO) { fetchDislikeCount(currentId) }
            if (current?.id == currentId) dislikes = count
        }
        // Account like/subscribe state in parallel with extraction, not
        // after playback starts: the rail must show the real state early,
        // and a user tap in the meantime always wins (likeTouched).
        if (Account.signedIn) {
            launch {
                val st = runCatching { InnerTube.videoState(currentId) }.getOrNull()
                if (st != null && current?.id == currentId) {
                    if (!likeTouched) {
                        liked = st.like == LikeStatus.Like
                        disliked = st.like == LikeStatus.Dislike
                    }
                    subscribed = st.subscribed == true
                }
            }
        }
        // A preloaded source already has buffered samples: start it now
        // instead of waiting for extraction just to fill in details.
        val preloaded = preload.take(currentId)
        if (preloaded != null) {
            exo.setMediaSource(preloaded)
            // Seek before prepare so the first frame is the resume point.
            resumePos?.let { exo.seekTo(it) }
            exo.prepare()
            playIfActive()
            current?.let { WatchHistory.recordShort(it) }
            val loaded = withContext(Dispatchers.IO) {
                runCatching { StreamCache.getOrLoad(currentId) }.getOrNull()
            }
            if (current?.id == currentId && loaded != null) {
                info = loaded
                likeCount = loaded.likeCount
            }
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            runCatching { StreamCache.getOrLoad(currentId) }.getOrNull()
        }
        extractMs = System.currentTimeMillis() - loadStartedAtMs
        info = loaded
        if (loaded == null) {
            loading = false
            playError = "Couldn't load this Short."
            return@LaunchedEffect
        }
        likeCount = loaded.likeCount
        val source = shortsSource(context, loaded, currentId)
        if (source == null) {
            loading = false
            playError = "This Short has no playable stream."
            return@LaunchedEffect
        }
        exo.setMediaSource(source)
        resumePos?.let { exo.seekTo(it) }
        exo.prepare()
        playIfActive()
        current?.let { WatchHistory.recordShort(it) }
    }

    // Resolve the next Short(s) while this one plays and hand them to Media3's
    // preload manager. Preloading several ahead stole bandwidth from the playing
    // Short and dragged its quality down, so the count follows the network:
    // Smart preload: extraction (StreamCache) plus the first seconds of
    // media through Media3's preload manager, at the same quality cap as
    // playback (shortsSource). Strongest on Wi-Fi with a healthy estimate
    // (two ahead, deeper first range), conservative on mobile data (one
    // ahead), and off on a very weak link, PowerSaver or low-RAM, where
    // every byte belongs to the Short on screen. Keyed on the pager's
    // TARGET page so the incoming Short is already buffered when the
    // snap lands, not started after it.
    LaunchedEffect(feed.videos, targetPage, active) {
        // Off-screen (another tab/overlay): no preload work or wait-loop
        // wakeups at all; becoming active again re-runs this effect.
        if (!active) return@LaunchedEffect
        val sustainable = NetworkSpeed.sustainableKbps()
        // One Short ahead only (was two on Wi-Fi): every preloaded
        // second is downloaded over the same link the playing Short
        // is trying to buffer on.
        val preloadCount = when {
            sustainable < 800 || PowerSaver.active || DeviceMemory.isLowRam -> 0
            else -> 1
        }
        // 4s of media for the next Short (was up to 8s): enough for an
        // instant first frame without a long competing download.
        val firstRangeMs = 4_000L
        preload.setPreloadRanges(firstRangeMs, 4_000L)
        val upcoming = feed.videos.drop(targetPage + 1).take(preloadCount)
        val keep = upcoming.mapTo(HashSet()) { it.id }
        feed.videos.getOrNull(targetPage)?.let { keep.add(it.id) }
        preload.setCurrentPlayingIndex(targetPage)
        preload.keepOnly(keep)
        if (upcoming.isEmpty()) return@LaunchedEffect

        // Do not steal the network from the current Short: wait for a
        // real runway before starting (shortsPreloadGate), and — the
        // 2.3.6.126 diag showed this was missing — keep yielding it
        // back: a preload that started on a healthy runway used to
        // keep downloading through a mid-playback buffer decline
        // (pos 17s, buf 1700ms, preload 1) and drained the playing
        // Short into a stall. Now the preload is cancelled the moment
        // the runway drops under 8s or the player buffers, and only
        // restarts once 10s ahead is sustained again (hysteresis in
        // shortsPreloadYield vs the gate, so it cannot flap). Swiping
        // cancels this effect and re-evaluates for the new page.
        val currentTargetId = feed.videos.getOrNull(targetPage)?.id
        val nextItem = upcoming.first()
        var cycles = 0
        while (cycles < 4) {
            cycles++
            var waitedMs = 0
            var gatePolls = 0
            var settled = preload.has(nextItem.id)
            while (!settled && waitedMs < 20_000) {
                val aheadMs = exo.bufferedPosition - exo.currentPosition
                if (exo.currentMediaItem?.mediaId == currentTargetId &&
                    exo.playbackState == Player.STATE_READY &&
                    shortsPreloadGate(aheadMs, exo.currentPosition, exo.duration, exo.bufferedPosition)
                ) {
                    // Sustained, not a one-poll spike from a segment landing.
                    gatePolls++
                    if (gatePolls >= 2) settled = true
                } else {
                    gatePolls = 0
                }
                if (!settled) {
                    delay(250)
                    waitedMs += 250
                }
            }
            // Timed out without settling (thin buffer or mismatched
            // item): skip the head start instead of competing with
            // playback. The next swipe/page change re-evaluates.
            if (!settled) return@LaunchedEffect

            if (!preload.has(nextItem.id)) {
                withContext(Dispatchers.IO) { StreamCache.prefetch(nextItem.id) }
                val loaded = withContext(Dispatchers.IO) {
                    runCatching { StreamCache.getOrLoad(nextItem.id) }.getOrNull()
                } ?: return@LaunchedEffect
                val source = shortsSource(context, loaded, nextItem.id)
                    ?: return@LaunchedEffect
                // Extraction took time; the runway may have drained
                // meanwhile. Re-check before handing bytes to the
                // preload manager, and go back to waiting if so.
                if (shortsPreloadYield(
                        exo.bufferedPosition - exo.currentPosition,
                        exo.playbackState == Player.STATE_BUFFERING,
                        exo.duration,
                        exo.bufferedPosition,
                    )
                ) {
                    continue
                }
                preload.prepare(nextItem.id, source, targetPage + 1)
            }

            // Monitor while the preload downloads: yield instantly on
            // a runway decline. Bounded at 60s — a 4s head start is
            // long done by then, and the progress poll already wakes
            // more often than this while playing.
            var monitoredMs = 0
            var yielded = false
            while (monitoredMs < 60_000) {
                delay(500)
                monitoredMs += 500
                if (exo.currentMediaItem?.mediaId != currentTargetId) {
                    return@LaunchedEffect
                }
                if (!preload.has(nextItem.id)) break
                if (shortsPreloadYield(
                        exo.bufferedPosition - exo.currentPosition,
                        exo.playbackState == Player.STATE_BUFFERING,
                        exo.duration,
                        exo.bufferedPosition,
                    )
                ) {
                    // Cached samples stay in the media cache, so a
                    // later restart after the runway recovers is cheap.
                    preload.cancel(nextItem.id)
                    yielded = true
                    break
                }
            }
            if (!yielded) return@LaunchedEffect
        }
    }

    LaunchedEffect(muted) { exo.volume = if (muted) 0f else 1f }

    fun requireSignIn(): Boolean {
        if (Account.signedIn) return true
        onSignIn()
        return false
    }

    fun share(item: VideoItem) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "https://www.youtube.com/shorts/${item.id}")
        }
        context.startActivity(Intent.createChooser(intent, "Share Short"))
    }

    // Progress/details/rail sit above the system navigation bar, not
    // under it: callers pass 0, so add the real nav inset here.
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomPad = bottomInset + maxOf(navInset, 18.dp)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (feed.videos.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (feed.loading) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            feed.error ?: "No Shorts right now.",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 14.sp,
                        )
                        Spacer(Modifier.height(16.dp))
                        PillButton("Retry", { feed.load(context) })
                    }
                }
            }
        } else {
            val pagerFraction by animateFloatAsState(
                if (commentsOpen) 0.38f else 1f, tween(300), label = "pagerFraction",
            )
            VerticalPager(
                state = pager,
                modifier = Modifier.fillMaxWidth().fillMaxHeight(pagerFraction).align(Alignment.TopCenter),
                beyondViewportPageCount = 1,
                pageSpacing = 0.dp,
                key = { index -> feed.videos.getOrNull(index)?.id ?: index },
            ) { index ->
                val item = feed.videos.getOrNull(index) ?: return@VerticalPager
                val pageFocus = remember { FocusRequester() }
                var selfFocused by remember { mutableStateOf(false) }
                LaunchedEffect(index, page) {
                    if (TvMode.isTv && index == page && feed.videos.isNotEmpty()) {
                        runCatching { pageFocus.requestFocus() }
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (TvMode.isTv) Modifier
                                .focusRequester(pageFocus)
                                .onFocusChanged { selfFocused = it.isFocused }
                                .onPreviewKeyEvent { e ->
                                    if (!selfFocused || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (e.key) {
                                        Key.DirectionUp -> {
                                            if (pager.currentPage > 0) scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                                            true
                                        }
                                        Key.DirectionDown -> {
                                            if (pager.currentPage < feed.videos.lastIndex) {
                                                scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                                            }
                                            true
                                        }
                                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                            togglePlayback()
                                            true
                                        }
                                        Key.MediaPlayPause -> {
                                            togglePlayback()
                                            true
                                        }
                                        Key.DirectionRight -> {
                                            focusManager.moveFocus(FocusDirection.Right)
                                            true
                                        }
                                        else -> false
                                    }
                                }
                                .focusable()
                            else Modifier,
                        )
                        .background(Color.Black),
                ) {
                    Box(Modifier.fillMaxSize()) {
                    if (index == page && playError == null) {


                        ShortsVideo(exo, Modifier.fillMaxSize())
                        // Poster until this Short's first frame renders —
                        // the swipe feels instant instead of flashing black.
                        if (renderedId != item.id) {
                            AsyncImage(
                                model = item.thumbnail ?: feedThumbnailUrl(item.id),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else {
                        AsyncImage(
                            model = item.thumbnail ?: feedThumbnailUrl(item.id),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
                        if (index != page) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(64.dp).align(Alignment.Center),
                            )
                        }
                    }


                    if (!inPip) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                                .align(Alignment.BottomCenter)
                                .background(ShortsBottomScrim),
                        )
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(110.dp)
                                .background(ShortsTopScrim),
                        )
                    }
                    }

                    var is2xSpeed by remember { mutableStateOf(false) }
                    var is2xLocked by remember { mutableStateOf(false) }
                    // 2x pill auto-hides: stays while holding, shows briefly
                    // on lock and on cancel, then fades out while locked.
                    var pill2xVisible by remember { mutableStateOf(false) }
                    var pill2xCancelled by remember { mutableStateOf(false) }
                    var was2xLocked by remember { mutableStateOf(false) }
                    LaunchedEffect(is2xSpeed, is2xLocked) {
                        when {
                            is2xLocked -> {
                                was2xLocked = true
                                pill2xCancelled = false
                                pill2xVisible = true
                                delay(1200)
                                pill2xVisible = false
                            }
                            is2xSpeed -> {
                                pill2xCancelled = false
                                pill2xVisible = true
                            }
                            was2xLocked -> {
                                was2xLocked = false
                                pill2xCancelled = true
                                pill2xVisible = true
                                delay(1200)
                                pill2xVisible = false
                                pill2xCancelled = false
                            }
                            else -> pill2xVisible = false
                        }
                    }
                    val pill2xAlpha by animateFloatAsState(
                        if (pill2xVisible) 1f else 0f, tween(250), label = "pill2xAlpha",
                    )
                    var heartBurst by remember { mutableIntStateOf(0) }
                    LaunchedEffect(index == page) {
                        if (index != page && (is2xSpeed || is2xLocked)) {
                            is2xSpeed = false
                            is2xLocked = false
                            exo.setPlaybackSpeed(1.0f)
                        }
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(index == page) {
                                if (index != page) return@pointerInput
                                var lastTapAt = 0L
                                var pendingTap: kotlinx.coroutines.Job? = null
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val downAt = down.uptimeMillis
                                    var moved = false
                                    var holding = false
                                    var released = false
                                    while (!released) {
                                        // Time-based hold: micro-movements must not
                                        // reset the timer (that killed 2x on device).
                                        val remaining = 450L - (android.os.SystemClock.uptimeMillis() - downAt)
                                        val event = when {
                                            holding || moved -> awaitPointerEvent()
                                            remaining <= 0 -> null
                                            else -> withTimeoutOrNull(remaining) { awaitPointerEvent() }
                                        }
                                        if (event == null) {
                                            // Held: 2x, like YouTube.
                                            // Holding again while locked unlocks.
                                            if (!moved && !holding) {
                                                holding = true
                                                if (is2xLocked) {
                                                    is2xLocked = false
                                                    is2xSpeed = false
                                                    exo.setPlaybackSpeed(1.0f)
                                                } else {
                                                    is2xSpeed = true
                                                    exo.setPlaybackSpeed(2.0f)
                                                }
                                            }
                                            continue
                                        }
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        val dx = change.position.x - down.position.x
                                        val dy = change.position.y - down.position.y
                                        if (holding) {
                                            // Consume so the pager does not change
                                            // page while swipe-down locks 2x.
                                            change.consume()
                                            if (!is2xLocked && is2xSpeed && dy > 90f) {
                                                is2xLocked = true
                                            }
                                        }
                                        if (!holding && (kotlin.math.abs(dx) > 48f || kotlin.math.abs(dy) > 48f)) {
                                            moved = true
                                        }
                                        if (!change.pressed) released = true
                                    }
                                    if (holding) {
                                        if (!is2xLocked) {
                                            is2xSpeed = false
                                            exo.setPlaybackSpeed(1.0f)
                                        }
                                    } else if (!moved) {
                                        val now = System.currentTimeMillis()
                                        if (now - lastTapAt < 300) {
                                            // Double tap: like, with heart burst.
                                            pendingTap?.cancel()
                                            lastTapAt = 0L
                                            heartBurst++
                                            if (!liked) {
                                                if (!requireSignIn()) return@awaitEachGesture
                                                likeTouched = true
                                                val wasDisliked = disliked
                                                liked = true
                                                if (disliked) { disliked = false; dislikeBump -= 1 }
                                                likeBump += 1
                                                scope.launch {
                                                    runCatching { InnerTube.setLike(item.id, LikeStatus.Like) }
                                                        .onFailure {
                                                            if (current?.id == item.id) {
                                                                liked = false
                                                                likeBump -= 1
                                                                if (wasDisliked) { disliked = true; dislikeBump += 1 }
                                                            }
                                                            Toast.makeText(context, "Couldn't like. Try again.", Toast.LENGTH_SHORT).show()
                                                        }
                                                }
                                            }
                                        } else {
                                            lastTapAt = now
                                            // Capture the tapped Short: a swipe
                                            // inside the double-tap window must
                                            // not pause the Short swiped to.
                                            val tapId = item.id
                                            pendingTap = scope.launch {
                                                kotlinx.coroutines.delay(280)
                                                if (currentIdState.value == tapId) togglePlayback()
                                            }
                                        }
                                    }
                                }
                            },
                    )

                    if (heartBurst > 0 && index == page) {
                        var heartScale by remember(heartBurst) { mutableFloatStateOf(0.4f) }
                        var heartAlpha by remember(heartBurst) { mutableFloatStateOf(1f) }
                        LaunchedEffect(heartBurst) {
                            heartScale = 1.15f
                            kotlinx.coroutines.delay(420)
                            heartAlpha = 0f
                        }
                        val animScale by animateFloatAsState(heartScale, tween(220), label = "heartScale")
                        val animAlpha by animateFloatAsState(heartAlpha, tween(260), label = "heartAlpha")
                        Icon(
                            Icons.Rounded.Favorite,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = animAlpha),
                            modifier = Modifier
                                .size(96.dp)
                                .align(Alignment.Center)
                                .graphicsLayer { scaleX = animScale; scaleY = animScale },
                        )
                    }

                    if (pill2xAlpha > 0.01f && index == page) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 70.dp)
                                .graphicsLayer { alpha = pill2xAlpha }
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color.Black.copy(alpha = 0.65f))
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!is2xLocked && !pill2xCancelled) {
                                    Icon(
                                        Icons.Rounded.FastForward,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    when {
                                        pill2xCancelled -> "2× off"
                                        is2xLocked -> "2×"
                                        else -> "2× · Swipe down to lock"
                                    },
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.5.sp,
                                )
                            }
                        }
                    }

                    if (index == page && playError == null && (loading || (buffering && exo.playWhenReady))) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(36.dp).align(Alignment.Center),
                        )
                    }

                    if (index == page && stallDiag != null) {
                        Text(
                            stallDiag.orEmpty(),
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 72.dp, start = 16.dp, end = 16.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }

                    if (index == page && !playing && !loading && playError == null) {
                        Box(
                            Modifier
                                .size(64.dp)
                                .align(Alignment.Center)
                                .pressable(pressedScale = 0.9f) { exo.playWhenReady = true }
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = "Play",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }

                    if (playError != null && index == page) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(playError.orEmpty(), color = Color.White, fontSize = 14.sp)
                                Spacer(Modifier.height(12.dp))
                                PillButton("Retry", {
                                    info = null
                                    loading = true
                                    playError = null
                                    scope.launch {
                                        val retryId = item.id
                                        val loaded = withContext(Dispatchers.IO) {
                                            // Drop any stale/expired cached entry first,
                                            // otherwise Retry just fails the same way (#52).
                                            StreamCache.invalidate(retryId)
                                            runCatching { StreamCache.getOrLoad(retryId) }.getOrNull()
                                        }
                                        // Swiped away while re-extracting: bail
                                        // instead of clobbering the new Short's
                                        // info/player with this retry's source.
                                        if (currentIdState.value != retryId) return@launch
                                        val source = loaded?.let { shortsSource(context, it, retryId) }
                                        if (currentIdState.value != retryId) return@launch
                                        info = loaded
                                        if (source != null) {
                                            playError = null
                                            exo.setMediaSource(source)
                                            if (!item.isLive) {
                                                ShortsResume.positionFor(
                                                    context, retryId,
                                                    durationMs = item.durationSec.coerceAtLeast(0L) * 1_000L,
                                                    isLive = false,
                                                )?.let { exo.seekTo(it) }
                                            }
                                            exo.prepare()
                                            playIfActive()
                                        } else {
                                            loading = false
                                        }
                                    }
                                })
                            }
                        }
                    }

                    val toggleDislike: () -> Unit = toggleDislike@{

                            if (!requireSignIn()) return@toggleDislike
                            likeTouched = true
                            val beforeLiked = liked
                            val beforeDisliked = disliked
                            val next = !beforeDisliked
                            disliked = next
                            if (next) liked = false
                            dislikeBump += (if (next) 1 else 0) - (if (beforeDisliked) 1 else 0)
                            if (beforeLiked) likeBump -= 1
                            val target = if (next) LikeStatus.Dislike else LikeStatus.None
                            scope.launch {
                                runCatching { InnerTube.setLike(item.id, target) }.onFailure {
                                    if (current?.id == item.id) {
                                        liked = beforeLiked
                                        disliked = beforeDisliked
                                        dislikeBump -= (if (next) 1 else 0) - (if (beforeDisliked) 1 else 0)
                                        if (beforeLiked) likeBump += 1
                                    }
                                    Toast.makeText(context, "Couldn't update dislike. Try again.", Toast.LENGTH_SHORT).show()
                                }
                            }
                    }

                    if (index == page && !inPip && !commentsOpen) {
                        ShortsTopBar(
                            onBack = onBack,
                            onSearch = onSearch,
                            menuOpen = menuOpen,
                            onMenuOpenChange = { menuOpen = it },
                            disliked = disliked,
                            onDislike = toggleDislike,
                            muted = muted,
                            onToggleMute = { muted = !muted },
                            refreshing = feed.refreshing,
                            onRefresh = {
                                feed.refresh(context)
                                scope.launch { if (feed.videos.isNotEmpty()) pager.scrollToPage(0) }
                            },
                        )
                    }

                    if (index == page && !inPip && !commentsOpen) {
                        val currentLikeCount = if (likeCount >= 0) (likeCount + likeBump).coerceAtLeast(0L) else if (liked) 1L else -1L
                        ShortsRail(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(
                                    end = 18.dp,
                                    bottom = bottomPad + 36.dp,
                                ),
                            item = item,
                            info = info,
                            liked = liked,
                            likeCount = currentLikeCount,
                            commentCount = comments.total.toLong(),
                            saved = saved,
                            onLike = {
                                if (!requireSignIn()) return@ShortsRail
                                likeTouched = true
                                val beforeLiked = liked
                                val beforeDisliked = disliked
                                val next = !beforeLiked
                                liked = next
                                if (next) disliked = false
                                likeBump += (if (next) 1 else 0) - (if (beforeLiked) 1 else 0)
                                if (beforeDisliked) dislikeBump -= 1
                                val target = if (next) LikeStatus.Like else LikeStatus.None
                                scope.launch {
                                    runCatching { InnerTube.setLike(item.id, target) }.onFailure {
                                        if (current?.id == item.id) {
                                            liked = beforeLiked
                                            disliked = beforeDisliked
                                            likeBump -= (if (next) 1 else 0) - (if (beforeLiked) 1 else 0)
                                            if (beforeDisliked) dislikeBump += 1
                                        }
                                        Toast.makeText(context, "Couldn't update like. Try again.", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onShare = { share(item) },
                            onComments = {
                                if (commentsLoadedId != item.id) {
                                    commentsLoadedId = item.id
                                    comments.load(item.id)
                                }
                                commentsOpen = true
                            },
                            onSave = {
                                if (!requireSignIn()) return@ShortsRail
                                val target = !saved
                                saved = target
                                scope.launch {
                                    runCatching { InnerTube.setInWatchLater(item.id, target) }
                                        .onSuccess {
                                            Toast.makeText(
                                                context,
                                                if (target) "Saved to Watch later" else "Removed from Watch later",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                        .onFailure {
                                            if (current?.id == item.id) saved = !target
                                            Toast.makeText(context, "Couldn't save. Try again.", Toast.LENGTH_SHORT).show()
                                        }
                                }
                            },
                            onRemix = {
                                Toast.makeText(context, "Remix isn't available yet.", Toast.LENGTH_SHORT).show()
                            },
                            onOpenChannel = {
                                val url = info?.uploaderUrl
                                    ?: item.channelUrl
                                    ?: item.channelId()?.let { "https://www.youtube.com/channel/$it" }
                                if (url != null) {
                                    exo.pause()
                                    onOpenChannel(url)
                                } else {
                                    Toast.makeText(context, "Channel unavailable", Toast.LENGTH_SHORT).show()
                                }
                            },
                        )

                        ShortsDetails(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(
                                    start = 16.dp,
                                    end = 76.dp,
                                    bottom = bottomPad + 36.dp,
                                ),
                            item = item,
                            info = info,
                            published = item.uploaded?.takeIf { it.isNotBlank() }
                                ?: info?.let { YouTube.uploadedText(it.textualUploadDate, it.uploadDate) },
                            subscribed = subscribed,
                            onSubscribe = {
                                if (!requireSignIn()) return@ShortsDetails
                                val channelId = info?.uploaderUrl?.substringAfter("/channel/")?.substringBefore('?')
                                    ?.takeIf { it.startsWith("UC") }
                                if (channelId == null) {
                                    Toast.makeText(context, "Channel unavailable", Toast.LENGTH_SHORT).show()
                                    return@ShortsDetails
                                }
                                val target = !subscribed
                                subscribed = target
                                val subscribeId = item.id
                                scope.launch {
                                    runCatching { InnerTube.setSubscribed(channelId, target) }.onFailure {
                                        // Roll back only if this Short is
                                        // still current; otherwise the
                                        // write would flip the new
                                        // Short's subscribe state.
                                        if (currentIdState.value == subscribeId) subscribed = !target
                                        Toast.makeText(context, "Couldn't update subscription.", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onOpenChannel = {
                                val url = info?.uploaderUrl
                                    ?: item.channelUrl
                                    ?: item.channelId()?.let { "https://www.youtube.com/channel/$it" }
                                if (url != null) {
                                    exo.pause()
                                    onOpenChannel(url)
                                } else {
                                    Toast.makeText(context, "Channel unavailable", Toast.LENGTH_SHORT).show()
                                }
                            },
                        )


                        ShortsProgressBar(
                            position = { position },
                            duration = { duration },
                            scrubbing = { scrubbing },
                            scrubPosition = { scrubPosition },
                            bottomPad = bottomPad,
                            onScrubStart = { target ->
                                scrubbing = true
                                scrubPosition = target
                            },
                            onScrubMove = { target -> scrubPosition = target },
                            onScrubEnd = { target ->
                                exo.seekTo(target)
                                position = target
                                scrubbing = false
                            },
                            onScrubCancel = { scrubbing = false },
                            onSeek = { target -> exo.seekTo(target) },
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = feed.refreshing,
            enter = fadeIn(tween(160)) + slideInVertically(tween(220)) { -it / 2 },
            exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 58.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    I18n.t("finding_shorts", "Finding new Shorts…"),
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (commentsOpen) {
            CommentsPanel(
                state = comments,
                partialTop = LocalConfiguration.current.screenHeightDp.dp * 0.38f,
                onClose = {
                    commentsOpen = false
                    resumeAfterOverlayPanel()
                },
                creatorAvatar = info?.uploaderAvatars?.maxByOrNull { it.width }?.url,
                creatorName = info?.uploaderName.orEmpty(),
            )
        }

    }
}


// One consistent outlined icon set for Shorts, drawn with a single
// stroke width and optical size like the original YouTube rail,
// instead of mismatched Material glyphs.
internal enum class ShortsGlyph { Heart, Comment, Bookmark, Share, Remix, Search, More }

@Composable
internal fun ShortsGlyphIcon(
    glyph: ShortsGlyph,
    tint: Color,
    filled: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val u = size.width / 24f
        fun x(v: Float) = v * u
        val stroke = Stroke(width = 1.9f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun draw(path: Path, fill: Boolean = false) {
            if (fill) drawPath(path, tint) else drawPath(path, tint, style = stroke)
        }
        when (glyph) {
            ShortsGlyph.Heart -> draw(Path().apply {
                moveTo(x(12f), x(20.3f))
                cubicTo(x(7f), x(16.3f), x(3.6f), x(13.1f), x(3.6f), x(9.7f))
                cubicTo(x(3.6f), x(7.1f), x(5.5f), x(5.2f), x(7.9f), x(5.2f))
                cubicTo(x(9.5f), x(5.2f), x(11f), x(6f), x(12f), x(7.2f))
                cubicTo(x(13f), x(6f), x(14.5f), x(5.2f), x(16.1f), x(5.2f))
                cubicTo(x(18.5f), x(5.2f), x(20.4f), x(7.1f), x(20.4f), x(9.7f))
                cubicTo(x(20.4f), x(13.1f), x(17f), x(16.3f), x(12f), x(20.3f))
                close()
            }, fill = filled)
            ShortsGlyph.Comment -> {
                draw(Path().apply {
                    moveTo(x(7f), x(4.2f))
                    lineTo(x(17f), x(4.2f))
                    quadraticBezierTo(x(19.8f), x(4.2f), x(19.8f), x(7f))
                    lineTo(x(19.8f), x(13.2f))
                    quadraticBezierTo(x(19.8f), x(16f), x(17f), x(16f))
                    lineTo(x(10.2f), x(16f))
                    lineTo(x(5.6f), x(19.8f))
                    lineTo(x(5.6f), x(16f))
                    quadraticBezierTo(x(4.2f), x(16f), x(4.2f), x(13.2f))
                    lineTo(x(4.2f), x(7f))
                    quadraticBezierTo(x(4.2f), x(4.2f), x(7f), x(4.2f))
                    close()
                })
                drawLine(tint, Offset(x(8.2f), x(8.8f)), Offset(x(15.8f), x(8.8f)), strokeWidth = 1.9f * u, cap = StrokeCap.Round)
                drawLine(tint, Offset(x(8.2f), x(12f)), Offset(x(13.4f), x(12f)), strokeWidth = 1.9f * u, cap = StrokeCap.Round)
            }
            ShortsGlyph.Bookmark -> draw(Path().apply {
                moveTo(x(6.2f), x(3.8f))
                lineTo(x(17.8f), x(3.8f))
                lineTo(x(17.8f), x(20.2f))
                lineTo(x(12f), x(16.4f))
                lineTo(x(6.2f), x(20.2f))
                close()
            }, fill = filled)
            ShortsGlyph.Share -> draw(Path().apply {
                moveTo(x(13.2f), x(4.2f))
                lineTo(x(20.4f), x(11.2f))
                lineTo(x(13.2f), x(18.2f))
                lineTo(x(13.2f), x(14f))
                cubicTo(x(8.8f), x(14f), x(5.8f), x(15.8f), x(4f), x(19.6f))
                cubicTo(x(4.2f), x(12.8f), x(7.4f), x(9.2f), x(13.2f), x(8.6f))
                close()
            })
            ShortsGlyph.Remix -> {
                val rect = Rect(x(5.2f), x(5.2f), x(18.8f), x(18.8f))
                draw(Path().apply { arcTo(rect, 195f, 145f, false) })
                draw(Path().apply {
                    moveTo(x(18.2f), x(6.1f)); lineTo(x(18.1f), x(9.9f)); lineTo(x(14.7f), x(8.7f))
                })
                draw(Path().apply { arcTo(rect, 15f, 145f, false) })
                draw(Path().apply {
                    moveTo(x(5.8f), x(17.9f)); lineTo(x(5.9f), x(14.1f)); lineTo(x(9.3f), x(15.3f))
                })
                drawLine(tint, Offset(x(12f), x(9.4f)), Offset(x(12f), x(14.6f)), strokeWidth = 1.9f * u, cap = StrokeCap.Round)
                drawLine(tint, Offset(x(9.4f), x(12f)), Offset(x(14.6f), x(12f)), strokeWidth = 1.9f * u, cap = StrokeCap.Round)
            }
            ShortsGlyph.Search -> {
                drawCircle(tint, radius = x(6f), center = Offset(x(10.8f), x(10.8f)), style = stroke)
                drawLine(tint, Offset(x(15.3f), x(15.3f)), Offset(x(20f), x(20f)), strokeWidth = 1.9f * u, cap = StrokeCap.Round)
            }
            ShortsGlyph.More -> {
                for (cx in listOf(5.5f, 12f, 18.5f)) {
                    drawCircle(tint, radius = x(1.55f), center = Offset(x(cx), x(12f)))
                }
            }
        }
    }
}

@Composable
private fun ShortsTopBar(
    onBack: () -> Unit,
    onSearch: () -> Unit,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    disliked: Boolean,
    onDislike: () -> Unit,
    muted: Boolean,
    onToggleMute: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(WindowInsets.statusBars.asPaddingValues())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Visible exit from Shorts (user request): back arrow at the
        // top-start, mirroring the system back action.
        Box(
            Modifier
                .size(44.dp)
                .pressable(onClick = onBack)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                tint = Color.White,
                modifier = Modifier.size(27.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        ShortsCircleButton(ShortsGlyph.Search, "Search", onSearch)
        Box {
            ShortsCircleButton(
                ShortsGlyph.More,
                "More options",
                { onMenuOpenChange(true) },
                loading = refreshing,
            )
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { onMenuOpenChange(false) },
            ) {
                DropdownMenuItem(
                    text = { Text(if (disliked) "Remove dislike" else "Dislike") },
                    leadingIcon = {
                        Icon(
                            if (disliked) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDown,
                            contentDescription = null,
                        )
                    },
                    onClick = {
                        onMenuOpenChange(false)
                        onDislike()
                    },
                )
                DropdownMenuItem(
                    text = { Text(if (muted) "Unmute" else "Mute") },
                    leadingIcon = {
                        Icon(
                            if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                            contentDescription = null,
                        )
                    },
                    onClick = {
                        onMenuOpenChange(false)
                        onToggleMute()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Load new Shorts") },
                    enabled = !refreshing,
                    onClick = {
                        onMenuOpenChange(false)
                        onRefresh()
                    },
                )
            }
        }
    }
}

@Composable
private fun ShortsCircleButton(
    glyph: ShortsGlyph,
    label: String,
    onClick: () -> Unit,
    loading: Boolean = false,
    enabled: Boolean = true,
) {
    Box(
        Modifier
            .size(44.dp)
            .pressable(enabled = enabled, onClick = onClick)
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        } else {
            ShortsGlyphIcon(glyph, Color.White, modifier = Modifier.size(27.dp))
        }
    }
}

@Composable
private fun ShortsRail(
    modifier: Modifier,
    item: VideoItem,
    info: StreamInfo?,
    liked: Boolean,
    likeCount: Long,
    commentCount: Long,
    saved: Boolean,
    onLike: () -> Unit,
    onShare: () -> Unit,
    onComments: () -> Unit,
    onSave: () -> Unit,
    onRemix: () -> Unit,
    onOpenChannel: () -> Unit,
) {
    val channel = info?.uploaderName?.ifBlank { null } ?: item.channel.ifBlank { "YouTube" }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Image rail: bare thin outlined icons, no circle background,
        // count/label tight underneath each icon.
        ShortsAction(
            glyph = ShortsGlyph.Heart,
            label = countLabel(likeCount),
            tint = if (liked) Color(0xFFFF0033) else Color.White,
            filled = liked,
            active = liked,
            onClick = onLike,
        )
        ShortsAction(
            ShortsGlyph.Comment,
            countLabel(commentCount),
            onClick = onComments,
        )
        ShortsAction(
            glyph = ShortsGlyph.Bookmark,
            label = "",
            filled = saved,
            active = saved,
            onClick = onSave,
        )
        ShortsAction(ShortsGlyph.Share, "", onClick = onShare)
        ShortsAction(ShortsGlyph.Remix, "", onClick = onRemix)
        // Audio/channel thumbnail: small rounded square with a music
        // badge, as at the bottom of the image rail.
        Box(
            Modifier
                .size(40.dp)
                .pressable(onClick = onOpenChannel),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.5.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                ChannelAvatar(
                    info?.uploaderAvatars?.maxByOrNull { it.width }?.url ?: item.avatar,
                    channel,
                    size = 40,
                )
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

private val ShortsBottomScrim = Brush.verticalGradient(
    listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f)),
)
private val ShortsTopScrim = Brush.verticalGradient(
    listOf(Color.Black.copy(alpha = 0.34f), Color.Transparent),
)
private val ShortsActionSpring = spring<Float>(dampingRatio = 0.42f, stiffness = 450f)

@Composable
private fun ShortsAction(
    glyph: ShortsGlyph,
    label: String,
    tint: Color = Color.White,
    filled: Boolean = false,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val scaleState = animateFloatAsState(
        targetValue = if (active) 1.18f else 1f,
        animationSpec = ShortsActionSpring,
        label = "actionScale",
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .pressable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        ShortsGlyphIcon(
            glyph,
            tint,
            filled = filled,
            modifier = Modifier
                .size(32.dp)
                .graphicsLayer {
                    val s = scaleState.value
                    scaleX = s
                    scaleY = s
                },
        )
        Spacer(Modifier.height(3.dp))
        if (label.isEmpty()) {
            // Reserve the count line's height so every icon keeps the
            // same spacing whether or not YouTube provides a count.
            Spacer(Modifier.height(16.dp))
        } else {
            Text(
                label,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ShortsDetails(
    modifier: Modifier,
    item: VideoItem,
    info: StreamInfo?,
    published: String?,
    subscribed: Boolean,
    onSubscribe: () -> Unit,
    onOpenChannel: () -> Unit,
) {
    val channel = info?.uploaderName?.ifBlank { null } ?: item.channel.ifBlank { "YouTube" }
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.pressable(onClick = onOpenChannel)) {
                ChannelAvatar(
                    info?.uploaderAvatars?.maxByOrNull { it.width }?.url ?: item.avatar,
                    channel,
                    size = 36,
                )
            }
            Spacer(Modifier.width(9.dp))
            Text(
                channel,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .pressable(onClick = onOpenChannel),
            )
            Spacer(Modifier.width(10.dp))
            if (!subscribed) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(Color(0xFF3EA6FF))
                        .pressable(onClick = onSubscribe)
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                ) {
                    Text(I18n.t("subscribe", "Subscribe"), color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                        .pressable(onClick = onSubscribe)
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                ) {
                    Text(I18n.t("subscribed", "Subscribed"), color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(
            info?.name?.ifBlank { null } ?: item.title,
            color = Color.White,
            fontSize = 14.5.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "Shorts",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    if (!published.isNullOrBlank()) {
                        Text(
                            "  ·  $published",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 11.5.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private fun countLabel(value: Long): String = when {
    value < 0 -> ""
    value >= 1_000_000 -> String.format("%.1fM", value / 1_000_000f).replace(".0M", "M")
    value >= 1_000 -> String.format("%.1fK", value / 1_000f).replace(".0K", "K")
    else -> value.toString()
}





@Composable
private fun ShortsVideo(player: ExoPlayer, modifier: Modifier = Modifier) {
    var video by remember { mutableStateOf(VideoSize(0, 0)) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) video = videoSize
            }
        }
        player.addListener(listener)
        val current = player.videoSize
        if (current.width > 0 && current.height > 0) video = current
        onDispose { player.removeListener(listener) }
    }

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val ratio = if (video.width > 0 && video.height > 0) {
            video.width.toFloat() / video.height
        } else {
            9f / 16f
        }
        val containerRatio = if (maxHeight.value > 0f) maxWidth / maxHeight else ratio
        // Fit the whole Short centered on screen (no crop pushing it high).
        val videoWidth = if (ratio >= containerRatio) maxWidth else maxHeight * ratio
        val videoHeight = if (ratio >= containerRatio) maxWidth / ratio else maxHeight
        AndroidView(
            factory = { context ->



                TextureView(context).apply {


                    runCatching { player.setVideoTextureView(this) }
                }
            },
            modifier = Modifier.size(videoWidth, videoHeight),
            update = { },
            onRelease = { view -> runCatching { player.clearVideoTextureView(view) } },
        )
    }
}

/**
 * Owns the Shorts player and Media3's preload manager. Both come from one builder so
 * they share the playback looper, renderer capabilities, bandwidth meter and load
 * control; that is what lets [PreloadMediaSource] hand a prepared period straight to
 * the player on a swipe.
 */
@OptIn(UnstableApi::class)
private class ShortsPreloader(context: Context) {
    // Buffer and ABR follow the transport actually carrying traffic and the
    // measured estimate at build time. A fixed 4-15s/24MB with an 0.85
    // bandwidth fraction picked renditions a weak 4G link could not feed and
    // drained on every dip; Wi-Fi keeps the confirmed full-quality behaviour.
    private val onMobileData = NetworkSpeed.isOnMobileData()
    private val weakLink = NetworkSpeed.sustainableKbps() < 1_500
    private val loadControl = DefaultLoadControl.Builder()
        .setAllocator(DefaultAllocator(true, 64 * 1024))
        .setBufferDurationsMs(
            // min, max, bufferForPlayback, bufferForPlaybackAfterRebuffer
            when {
                weakLink -> 3_000
                !onMobileData -> 6_000
                else -> 4_000
            },
            when {
                DeviceMemory.isLowRam || weakLink -> 12_000
                !onMobileData -> 25_000
                else -> 15_000
            },
            // Start on 700ms buffered (was 300ms): starting on a
            // sliver meant the first segment boundary at ~3-5s was
            // reached with almost no runway. Min/max runway unchanged.
            700,
            if (weakLink) 2_000 else 1_500,
        )
        .setBackBuffer(2_000, true)
        .setPrioritizeTimeOverSizeThresholds(true)
        .setTargetBufferBytes(
            when {
                DeviceMemory.isLowRam -> 16 * 1024 * 1024
                weakLink -> 20 * 1024 * 1024
                !onMobileData -> 40 * 1024 * 1024
                else -> 24 * 1024 * 1024
            },
        )
        .build()

    @Volatile
    private var currentIndex = 0

    // Media depth per distance ahead, set from the network policy in the
    // UI layer before each prepare; defaults keep the old 4s behaviour.
    @Volatile
    private var firstRangeMs = 4_000L

    @Volatile
    private var secondRangeMs = 4_000L

    private val builder = DefaultPreloadManager.Builder(
        context,
        TargetPreloadStatusControl<Int, DefaultPreloadManager.PreloadStatus> { rank ->
            // Rank is the absolute feed position; the manager orders by distance
            // from the current page. The immediate next Short gets the deepest
            // head start, the ones after it progressively less.
            val distance = (rank - currentIndex).coerceAtLeast(1)
            val targetMs = if (distance == 1) firstRangeMs else secondRangeMs
            DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(targetMs)
        },
    )
        .setLoadControl(loadControl)
        // The preload manager gets its OWN bandwidth meter, seeded
        // from the shared estimate. Sharing PlaybackBandwidth meant
        // preload bytes inflated the player's estimate (diag: est
        // 3883kbps while the 1536kbps rendition drained to 1700ms):
        // the meter measured player+preload aggregate, and ABR then
        // assumed that whole aggregate was available to playback
        // alone. The player below keeps the shared meter, so its
        // estimate now reflects only what playback itself sustains.
        .setBandwidthMeter(
            DefaultBandwidthMeter.Builder(context)
                .setInitialBitrateEstimate(
                    (PlaybackBandwidth.measuredKbps() * 1000L).coerceAtLeast(1_000_000L),
                )
                .build(),
        )
        .setDataSourceFactory(MediaCache.dataSourceFactory(context, stableCacheKey = false))

    private val manager = builder.build()

    val player: ExoPlayer = builder.buildExoPlayer(
        ExoPlayer.Builder(context)
            .setBandwidthMeter(PlaybackBandwidth.get())
            .setTrackSelector(
                DefaultTrackSelector(
                    context,
                    // Cellular: trust less of the estimate (0.70) and drop
                    // quality sooner under pressure, so a weak link settles
                    // instead of buffering; Wi-Fi drops quicker (6s) at 0.75.
                    // No quality increase in the first 4s (was 1.5-2s):
                    // an upswitch at ~2-4s into a heavier rendition is
                    // exactly where the stall landed. The initial rung
                    // (from the measured estimate) plays first; climbing
                    // waits until throughput is proven on this Short.
                    if (onMobileData) {
                        AdaptiveTrackSelection.Factory(4_000, 8_000, 5_000, 0.70f)
                    } else {
                        AdaptiveTrackSelection.Factory(4_000, 6_000, 4_000, 0.75f)
                    },
                ).apply {
                    setParameters(
                        buildUponParameters()
                            .setAllowVideoMixedDecoderSupportAdaptiveness(true)
                            .setAllowVideoNonSeamlessAdaptiveness(true)
                            .setExceedRendererCapabilitiesIfNecessary(false),
                    )
                },
            )
            // Same audio-focus contract as the main player: without it,
            // other apps' audio overlaps Shorts and unplugging headphones
            // keeps blasting through the speaker.
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true),
    ).apply {
        videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
        repeatMode = Player.REPEAT_MODE_ONE
        playWhenReady = true
    }

    private val owned = HashMap<String, MediaSource>()
    private val wrapped = HashMap<String, MediaSource>()
    private var adoptedId: String? = null
    private var adoptedWrapped: MediaSource? = null
    private var released = false

    init {
        manager.addListener(object : PreloadManagerListener {
            override fun onError(error: PreloadException) {
                val id = error.mediaItem.mediaId
                if (id.isBlank() || id == adoptedId) return
                removeInternal(id)
            }
        })
    }

    /**
     * The preload manager keys its holders by the wrapped [PreloadMediaSource], not by
     * the source handed to [DefaultPreloadManager.add], so always remove the wrapper.
     */
    private fun removeInternal(id: String) {
        val prepared = wrapped.remove(id)
        val raw = owned.remove(id)
        when {
            prepared != null -> runCatching { manager.remove(prepared) }
            raw != null -> runCatching { manager.remove(raw.mediaItem) }
        }
    }

    fun has(id: String): Boolean = owned.containsKey(id) || wrapped.containsKey(id)

    /** Preloads currently held (diagnostic overlay). */
    fun activeCount(): Int = owned.size

    /** Updates media preload depth (next / one after) from network policy. */
    fun setPreloadRanges(firstMs: Long, secondMs: Long) {
        if (released) return
        if (firstRangeMs == firstMs && secondRangeMs == secondMs) return
        firstRangeMs = firstMs
        secondRangeMs = secondMs
        runCatching { manager.invalidate() }
    }

    fun prepare(id: String, source: MediaSource, rank: Int) {
        if (released || has(id)) return
        runCatching {
            manager.add(source, rank)
            owned[id] = source
            wrapped[id] = manager.getMediaSource(source.mediaItem)
                ?: throw IllegalStateException("No preload source")
            manager.invalidate()
        }.onFailure {
            removeInternal(id)
        }
    }

    /** Returns the prepared wrapper for [id], or null when it was never offered. */
    fun take(id: String): MediaSource? {
        if (released) return null
        releaseAdopted()
        val source = wrapped.remove(id) ?: run {
            owned.remove(id)
            return null
        }
        owned.remove(id)
        adoptedId = id
        adoptedWrapped = source
        return source
    }

    /** Called once the foreground player owns the period and its tracks are selected. */
    fun releaseAdoptedIfCurrent(mediaId: String?) {
        if (mediaId != null && mediaId == adoptedId) releaseAdopted()
    }

    fun releaseAdopted() {
        if (adoptedId == null) return
        adoptedId = null
        val source = adoptedWrapped
        adoptedWrapped = null
        if (source != null) runCatching { manager.remove(source) }
    }

    /**
     * Cancels one preload immediately, handing the link back to the
     * playing Short. Samples already fetched stay in the media cache.
     * Never touches the adopted source the player is using.
     */
    fun cancel(id: String) {
        if (released || id == adoptedId) return
        removeInternal(id)
    }

    /** Drops preloads for pages that are no longer close to the current one. */
    fun keepOnly(ids: Set<String>) {
        if (released) return
        (owned.keys + wrapped.keys).toSet()
            .filter { it !in ids && it != adoptedId }
            .forEach(::removeInternal)
    }

    fun setCurrentPlayingIndex(index: Int) {
        if (released) return
        currentIndex = index
        manager.setCurrentPlayingIndex(index)
    }

    fun release() {
        if (released) return
        released = true
        adoptedId = null
        adoptedWrapped = null
        owned.clear()
        wrapped.clear()
        runCatching { manager.release() }
    }
}

@OptIn(UnstableApi::class)
private fun createStreamSource(
    context: Context,
    stream: Stream,
    mediaId: String,
    durationSec: Long,
): MediaSource {
    val url = stream.content
    val dsFactory = MediaCache.dataSourceFactory(context, stableCacheKey = false)
    val mediaItem = MediaItem.Builder()
        .setUri(url)
        .setMediaId(mediaId)
        .build()
    // Segmented DASH range requests, exactly like the main player's
    // source(): Shorts audio/video used to be one progressive download,
    // which googlevideo can throttle after the initial burst and which
    // cannot seek/retry per segment. Falls back to progressive when the
    // stream carries no itag or duration.
    val itag = stream.itagItem
    if (itag != null && durationSec > 0) {
        val dash = runCatching {
            val xml = YoutubeProgressiveDashManifestCreator
                .fromProgressiveStreamingUrl(url, itag, durationSec)
            val manifest = DashManifestParser().parse(
                Uri.parse(url), ByteArrayInputStream(xml.toByteArray()),
            )
            DashMediaSource.Factory(dsFactory).createMediaSource(manifest, mediaItem)
        }.getOrNull()
        if (dash != null) return dash
    }
    return ProgressiveMediaSource.Factory(dsFactory).createMediaSource(mediaItem)
}

/**
 * Build a Short's media source off the main thread: the adaptive
 * ladder creates and XML-parses a DASH manifest per rendition, which
 * is CPU work that used to run on the UI thread on every swipe,
 * retry and preload. Only the building moves — callers still call
 * setMediaSource/prepare/play on the main (player) thread.
 */
private suspend fun shortsSource(context: Context, info: StreamInfo, mediaId: String): MediaSource? =
    withContext(Dispatchers.Default) { buildShortsSource(context, info, mediaId) }

@OptIn(UnstableApi::class)
private fun buildShortsSource(context: Context, info: StreamInfo, mediaId: String): MediaSource? {
    val picked = StreamSelection.pickShorts(info)

    // Auto/HIGH play an adaptive ladder instead of one fixed rendition: a fixed
    // pick made from a momentary estimate stayed at 360p for the whole Short,
    // while the ladder climbs as real throughput is measured. Auto caps at
    // 1080p (480p on mobile data when the toggle is on); HIGH goes to 2160p.
    val mode = QualityPreference.effectiveShortsQualityMode
    val audio = picked.audio
    if (
        QualityPreference.height == null && audio != null && info.duration > 0 &&
        (mode == PlaybackQualityMode.AUTO || mode == PlaybackQualityMode.HIGH)
    ) {
        val maxTier = if (mode == PlaybackQualityMode.HIGH) {
            2160
        } else {
            // Auto on a very weak mobile link: do not even offer tiers the
            // measured estimate cannot feed. The confirmed caps stand —
            // Wi-Fi full quality, mobile 480p while its toggle is on.
            val speedCap = if (NetworkSpeed.isOnMobileData() &&
                NetworkSpeed.sustainableKbps() < 1_500
            ) 480 else 1080
            // A measured-fast cellular link lifts the Shorts 480p cap
            // (weak/unmeasured keeps it); see NetworkSpeed.
            val capHeight = if (NetworkSpeed.shortsMobileCapLifted()) 1080
                else NetworkSpeed.currentCapHeight()
            minOf(1080, capHeight, speedCap)
        }
        val ladder = StreamSelection.autoLadder(info, maxTier)
        val manifests = ladder.mapNotNull { stream ->
            runCatching {
                val xml = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(
                    stream.content, stream.itagItem!!, info.duration,
                )
                DashManifestParser().parse(
                    Uri.parse(stream.content), ByteArrayInputStream(xml.toByteArray()),
                )
            }.getOrNull()
        }
        if (manifests.size >= 2) {
            // A parsed manifest can still have no period/adaptation set/
            // representation (malformed ladder rung): indexing blindly
            // crashed with IndexOutOfBounds. Mirror PlaybackService:
            // any failure here falls through to the fixed-rendition
            // picks below instead of taking the Short down.
            val adaptive = runCatching {
                val representations =
                    manifests.map { it.getPeriod(0).adaptationSets[0].representations[0] }
                val base = manifests.first()
                val manifest = DashManifest(
                    base.availabilityStartTimeMs, base.durationMs, base.minBufferTimeMs, false,
                    C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, null, null, null, null,
                    listOf(
                        Period(
                            "0", 0,
                            listOf(
                                AdaptationSet(
                                    0, C.TRACK_TYPE_VIDEO, representations,
                                    emptyList(), emptyList(), emptyList(),
                                ),
                            ),
                        ),
                    ),
                )
                val mediaItem = MediaItem.Builder().setMediaId(mediaId).build()
                val videoSource = DashMediaSource.Factory(
                    MediaCache.dataSourceFactory(context, stableCacheKey = false),
                ).createMediaSource(manifest, mediaItem)
                MergingMediaSource(true, true, videoSource, createStreamSource(context, audio, mediaId, info.duration))
            }.getOrNull()
            if (adaptive != null) return adaptive
        }
    }

    val muxed = picked.muxed
    if (muxed != null && !muxed.content.isNullOrBlank()) {
        return createStreamSource(context, muxed, mediaId, info.duration)
    }

    val video = picked.video
    if (video != null && audio != null && !video.content.isNullOrBlank() && !audio.content.isNullOrBlank()) {
        val videoSource = createStreamSource(context, video, mediaId, info.duration)
        val audioSource = createStreamSource(context, audio, mediaId, info.duration)
        return MergingMediaSource(true, true, videoSource, audioSource)
    }

    val fallback = info.videoStreams.firstOrNull { it.isUrl }
        ?: info.videoOnlyStreams.firstOrNull { it.isUrl }
    return fallback?.let { createStreamSource(context, it, mediaId, info.duration) }
}



/** m:ss (or h:mm:ss) label for the Shorts seek preview. */
internal fun formatShortsTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/**
 * Extracted so the 200 ms progress tick recomposes only this bar, not the
 * whole page overlay (rail, details, glyphs). State is read through
 * lambdas inside this composable's own restart scope.
 *
 * Seek timeline (user request 2027-01-01): drag horizontally to scrub
 * with a current/total time preview, tap to jump. A mostly-vertical
 * drag starting on the bar is left unconsumed so the pager still
 * swipes to the next Short instead of seeking.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ShortsProgressBar(
    position: () -> Long,
    duration: () -> Long,
    scrubbing: () -> Boolean,
    scrubPosition: () -> Long,
    bottomPad: androidx.compose.ui.unit.Dp,
    onScrubStart: (Long) -> Unit,
    onScrubMove: (Long) -> Unit,
    onScrubEnd: (Long) -> Unit,
    onScrubCancel: () -> Unit,
    onSeek: (Long) -> Unit,
) {
    val durationMs = duration()
    if (durationMs <= 0) return
    val isScrubbing = scrubbing()
    val shownPosition = if (isScrubbing) scrubPosition() else position()
    val fraction = (shownPosition.toFloat() / durationMs).coerceIn(0f, 1f)
    Box(
        Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .padding(bottom = bottomPad),
    ) {
        if (isScrubbing) {
            Text(
                "${formatShortsTime(shownPosition)} / ${formatShortsTime(durationMs)}",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 34.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        Canvas(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(30.dp)
                .pointerInput(durationMs) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop
                        fun targetAt(x: Float): Long =
                            (x / size.width * durationMs).toLong()
                                .coerceIn(0L, durationMs)
                        var target = targetAt(down.position.x)
                        var started = false
                        var aborted = false
                        var lastSeekAt = 0L
                        var lastX = down.position.x
                        var lastY = down.position.y
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes
                                    .firstOrNull { it.id == down.id } ?: break
                                lastX = change.position.x
                                lastY = change.position.y
                                if (!change.pressed) break
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (!started) {
                                    if (kotlin.math.abs(dy) > slop &&
                                        kotlin.math.abs(dy) > kotlin.math.abs(dx)
                                    ) {
                                        // Vertical swipe: the pager owns
                                        // this gesture; do not seek.
                                        aborted = true
                                        break
                                    }
                                    if (kotlin.math.abs(dx) <= slop) continue
                                    started = true
                                    onScrubStart(target)
                                }
                                target = targetAt(change.position.x)
                                onScrubMove(target)
                                // Throttle decoder seeks while dragging;
                                // the final seek lands on release.
                                val now = android.os.SystemClock.uptimeMillis()
                                if (now - lastSeekAt >= 120L) {
                                    lastSeekAt = now
                                    onSeek(target)
                                }
                                change.consume()
                            }
                        } finally {
                            when {
                                aborted -> onScrubCancel()
                                started -> onScrubEnd(target)
                                else -> {
                                    // Plain tap on the bar: jump there.
                                    // A cancelled gesture (pager took
                                    // over) ends displaced — no seek.
                                    if (kotlin.math.abs(lastX - down.position.x) <= slop &&
                                        kotlin.math.abs(lastY - down.position.y) <= slop
                                    ) {
                                        onScrubStart(target)
                                        onScrubEnd(target)
                                    } else {
                                        onScrubCancel()
                                    }
                                }
                            }
                        }
                    }
                },
        ) {
            val y = size.height - 6.dp.toPx()
            val stroke = (if (isScrubbing) 3.5.dp else 2.5.dp).toPx()
            drawLine(
                Color.White.copy(alpha = 0.24f),
                Offset(0f, y),
                Offset(size.width, y),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                Color(0xFFFF0033),
                Offset(0f, y),
                Offset(size.width * fraction, y),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawCircle(
                Color(0xFFFF0033),
                radius = if (isScrubbing) 7.dp.toPx() else 4.dp.toPx(),
                center = Offset(size.width * fraction, y),
            )
        }
    }
}
