package com.tensei.ytxtube

import android.content.ComponentName
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.session.MediaController
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext





@Stable
class PlayerState(private val scope: CoroutineScope) {
    var controller by mutableStateOf<MediaController?>(null)
        internal set


    var current by mutableStateOf<VideoItem?>(null)
        private set
    var details by mutableStateOf<VideoDetails?>(null)
        private set
    private var chaptersCacheFor: String? = null
    private var chaptersCache: List<Chapter> = emptyList()

    /** Cached: parsing compiles a regex and scans the whole description;
     *  this is read on every recomposition (2x/s while playing). */
    val chapters: List<Chapter>
        get() {
            val description = details?.description
            if (description !== chaptersCacheFor) {
                chaptersCacheFor = description
                chaptersCache = Chapters.parse(description)
            }
            return chaptersCache
        }
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    var isPlaying by mutableStateOf(false)
        private set
    /** Frame rate of the playing video format, 0 while unknown. */
    var videoFps by mutableFloatStateOf(0f)
        private set
    var isBuffering by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var bufferedMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set

    var speed by mutableFloatStateOf(1f)
        private set
    var loopEnabled by mutableStateOf(PlaybackPresets.loopEnabled)
        private set
    var shuffleEnabled by mutableStateOf(PlaybackPresets.shuffleEnabled)
        private set
    var isMusicMode by mutableStateOf(false)
    var autoPlayEnabled by mutableStateOf(PlaybackPresets.autoPlayEnabled)
        private set
    var videoZoom by mutableFloatStateOf(1f)

    /** Fit / Zoom-to-fill / Stretch (#47: stretch was requested alongside zoom). */
    var aspectMode by mutableStateOf(PlaybackPresets.aspectMode)

    val zoomToFill: Boolean get() = aspectMode == VideoAspectMode.FILL

    fun resetZoom() { videoZoom = 1f; aspectMode = VideoAspectMode.FIT }

    fun toggleZoomToFill() {
        aspectMode = when (aspectMode) {
            VideoAspectMode.FIT -> VideoAspectMode.FILL
            VideoAspectMode.FILL -> VideoAspectMode.STRETCH
            VideoAspectMode.STRETCH -> VideoAspectMode.FIT
        }
        PlaybackPresets.saveAspectMode(aspectMode)
        actionMessage = when (aspectMode) {
            VideoAspectMode.FILL -> "Zoomed to fill screen"
            VideoAspectMode.STRETCH -> "Stretched to fill screen"
            VideoAspectMode.FIT -> "Fit to screen"
        }
    }

    fun toggleAutoPlay() {
        autoPlayEnabled = !autoPlayEnabled
        PlaybackPresets.setAutoPlay(autoPlayEnabled)
        actionMessage = if (autoPlayEnabled) "Autoplay on" else "Autoplay off"
    }

    // --- Sleep timer (#37) -------------------------------------------------
    /** Minutes remaining on the sleep timer, or null when no timer is set. */
    var sleepTimerMinutes by mutableStateOf<Int?>(null)
        private set

    /** Stop when the current video/track ends instead of after N minutes. */
    var sleepAtEndOfVideo by mutableStateOf(false)
        private set

    private var sleepJob: Job? = null
    private var sleepEndsAtMs = 0L

    val sleepTimerLabel: String
        get() = when {
            sleepAtEndOfVideo -> "End of video"
            sleepTimerMinutes != null -> {
                val remainMs = (sleepEndsAtMs - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
                val mins = kotlin.math.ceil(remainMs / 60_000.0).toInt()
                "$mins min"
            }
            else -> "Off"
        }

    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel(); sleepJob = null
        sleepAtEndOfVideo = false
        sleepTimerMinutes = minutes
        if (minutes == null) { actionMessage = "Sleep timer off"; return }
        sleepEndsAtMs = android.os.SystemClock.elapsedRealtime() + minutes * 60_000L
        actionMessage = "Sleep timer: $minutes minutes"
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            sleepTimerMinutes = null
            // Stop playback and do not let autoplay continue afterwards.
            controller?.pause()
            actionMessage = "Sleep timer ended"
        }
    }

    fun enableSleepAtEndOfVideo(enabled: Boolean) {
        sleepJob?.cancel(); sleepJob = null
        sleepTimerMinutes = null
        sleepAtEndOfVideo = enabled
        actionMessage = if (enabled) "Will stop at end of video" else "Sleep timer off"
    }

    fun clearSleepTimer() {
        sleepJob?.cancel(); sleepJob = null
        sleepTimerMinutes = null
        sleepAtEndOfVideo = false
    }

    fun toggleShuffle() {
        val player = controller ?: return
        val next = !player.shuffleModeEnabled
        player.shuffleModeEnabled = next
        shuffleEnabled = next
        PlaybackPresets.setShuffle(next)
        actionMessage = if (shuffleEnabled) "Shuffle on" else "Shuffle off"
    }

    fun skipNext() {
        if (zapIptv(1)) return
        if (isMusicMode && musicQueue.isNotEmpty()) {
            openMusicQueue(musicQueue, 0, expanded)
            return
        }
        if (!isMusicMode && queue.isNotEmpty()) {
            playFromQueue(0)
        } else {
            autoPlayNext()
        }
    }

    private val previousStack = ArrayDeque<VideoItem>()
    private var navigatingBack = false

    private fun pushPrevious(item: VideoItem) = previousStack.pushCapped(item, MAX_PREVIOUS_STACK)

    fun skipPrevious() {
        if (zapIptv(-1)) return
        val player = controller
        if (player != null && player.currentPosition > 3000) {
            player.seekTo(0)
            return
        }
        val prev = previousStack.removeLastOrNull()
        if (prev == null) {
            player?.seekTo(0)
            return
        }
        navigatingBack = true
        try {
            if (isMusicMode) openMusic(prev, expand = expanded) else open(prev, expand = expanded)
        } finally {
            navigatingBack = false
        }
    }

    fun toggleLoop() {
        val player = controller ?: return
        val next = if (player.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        player.repeatMode = next
        loopEnabled = next == Player.REPEAT_MODE_ONE
        PlaybackPresets.setLoop(loopEnabled)
        actionMessage = if (loopEnabled) "Loop on" else "Loop off"
    }
    var speedPanelOpen by mutableStateOf(false)

    var holdSpeedActive by mutableStateOf(false)
        internal set
    var holdSpeedLocked by mutableStateOf(false)
        private set

    var scrubPreviewMs by mutableStateOf<Long?>(null)
        internal set
    var scrubDragging by mutableStateOf(false)
        internal set
    private var resumePlayAfterScrub = false
    private var speedBeforeHold: Float? = null
    var videoControlsVisible by mutableStateOf(false)
        internal set

    init {

        scope.launch {
            snapshotFlow { StreamRecovery.recovering to StreamRecovery.failed }.collect { (_, failed) ->
                syncFromPlayer()
                if (failed != null && failed.first == current?.id) {
                    error = failed.second
                    isBuffering = false
                }
            }
        }
    }
    var videoAspect by mutableFloatStateOf(16f / 9f)
        private set

    private var aspectFromFrames = false

    



    val stageAspect: Float get() = if (AudioOnly.enabled) AudioStageAspect else {
        min(videoAspect.coerceIn(StageMinAspect, StageMaxAspect), StageFrameAspect)
    }
    var firstFrameRendered by mutableStateOf(false)
        private set

    var playingFormat by mutableStateOf<String?>(null)
        private set

    var decodedHeight by mutableStateOf<Int?>(null)
        private set

    /** Dynamic button labels, YouTube-style: always show the current value. */
    val speedLabel: String get() = PlaybackSpeed.label(speed) + "×"
    val qualityLabel: String
        get() = decodedHeight?.let { "${it}p" }
            ?: details?.quality?.substringBefore(' ')
            ?: QualityPreference.height?.let { "${it}p" }
            ?: "Auto"
    val qualityBadge: String?
        get() = when (val h = decodedHeight ?: QualityPreference.height) {
            null -> null
            in 2160..Int.MAX_VALUE -> "4K"
            in 1440..2159 -> "2K"
            in 720..1439 -> "HD"
            else -> null
        }

    var expanded by mutableStateOf(false)

    var fullscreen by mutableStateOf(false)

    /** Screen lock (#51): blocks player touch controls to prevent mistouches. */
    var screenLocked by mutableStateOf(false)

    fun setScreenLock(locked: Boolean) {
        screenLocked = locked
        actionMessage = if (locked) "Screen locked" else "Screen unlocked"
    }

    /** Portrait videos go edge-to-edge without rotating the device, exactly like YouTube. */
    var portraitFullscreen by mutableStateOf(false)

    val portraitVideo get() = videoAspect < 1.02f

    var sheet by mutableStateOf<PlayerSheet?>(null)

    var downloadFor by mutableStateOf<VideoItem?>(null)

    val comments = CommentsState(scope)

    /** Polled only while a live stream's chat sheet is open. */
    val liveChat = LiveChatState(scope)



    var accountState by mutableStateOf<VideoAccountState?>(null)
        private set
    private var originalLike = LikeStatus.None
    var inWatchLater by mutableStateOf(false)
        private set

    /** Audio tracks offered by the current video, Original first. */
    var audioOptions by mutableStateOf<List<AudioTrackOption>>(emptyList())
        private set

    /** The cue text Media3's text renderer is currently showing, or null when captions are off. */
    var captionText by mutableStateOf<String?>(null)
        private set

    private var likeOverrides by mutableStateOf<Map<String, LikeStatus>>(emptyMap())
    private var likeDeltas by mutableStateOf<Map<String, Long>>(emptyMap())
    private var dislikeDeltas by mutableStateOf<Map<String, Long>>(emptyMap())

    val currentLike: LikeStatus
        get() = current?.id?.let { likeOverrides[it] } ?: accountState?.like ?: LikeStatus.None

    var actionMessage by mutableStateOf<String?>(null)

    private var loadJob: Job? = null

    private var pendingStart: VideoItem? = null





    private val known = object : LinkedHashMap<String, VideoItem>(250, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VideoItem>?): Boolean =
            size > 250
    }

    var queue by mutableStateOf<List<VideoItem>>(emptyList())
        private set

    var musicQueue by mutableStateOf<List<VideoItem>>(emptyList())
        private set

    // IPTV channel zapping: the filtered channel list the current
    // channel came from, so Next/Previous walk it like a TV remote.
    private var iptvChannels: List<VideoItem> = emptyList()
    private var iptvIndex: Int = -1

    fun openIptv(channels: List<VideoItem>, index: Int) {
        val item = channels.getOrNull(index) ?: return
        iptvChannels = channels
        iptvIndex = index
        open(item)
    }

    private fun zapIptv(delta: Int): Boolean {
        val currentId = current?.id ?: return false
        if (!currentId.startsWith("iptv:")) return false
        val next = iptvIndex + delta
        val item = iptvChannels.getOrNull(next) ?: return false
        iptvIndex = next
        open(item, expand = expanded)
        return true
    }

    fun open(item: VideoItem, expand: Boolean = true) {
        if (!item.id.startsWith("iptv:")) {
            iptvChannels = emptyList()
            iptvIndex = -1
        }
        isMusicMode = false
        AudioOnly.set(false)
        runCatching { applyVideoTrack() }
        if (expand) expanded = true
        if (current?.id == item.id && error == null) return
        if (!navigatingBack) current?.takeIf { it.id != item.id }?.let { pushPrevious(it) }
        known[item.id] = item
        show(item, startPlayback = true)
        saveSession(force = true)
    }

    fun openMusic(item: VideoItem, expand: Boolean = true) {
        openMusicQueue(listOf(item), 0, expand)
    }

    



    // YTX Music was removed (2027-01-02): former music entry points
    // (audio downloads, old queues) now open as normal videos, keeping
    // the rest as the regular queue. isMusicMode is never set true.
    fun openMusicQueue(items: List<VideoItem>, index: Int, expand: Boolean = true) {
        val item = items.getOrNull(index) ?: return
        queue = items.drop(index + 1).filter { it.id != item.id }
        musicQueue = emptyList()
        open(item, expand)
    }

    fun playNextMusic(item: VideoItem) {
        val player = controller ?: return
        known[item.id] = item
        if (current == null || player.mediaItemCount == 0) { openMusic(item, expand = false); return }
        player.addMediaItem(player.currentMediaItemIndex + 1, mediaItemFor(item))
        actionMessage = "Playing next"
        continueIfEnded(player)
    }

    fun playLastMusic(item: VideoItem) {
        val player = controller ?: return
        known[item.id] = item
        if (current == null || player.mediaItemCount == 0) { openMusic(item, expand = false); return }
        player.addMediaItem(mediaItemFor(item))
        actionMessage = "Added last in queue"
        continueIfEnded(player)
    }

    




    private var openedAt = 0L

    private fun show(item: VideoItem, startPlayback: Boolean) {
        holdSpeedLocked = false
        endHoldSpeed()
        openedAt = android.os.SystemClock.elapsedRealtime()
        Log.i("YTXTubeTime", "open ${item.id}")
        if (startPlayback) Net.prewarmMediaConnection()
        current = item
        screenLocked = false
        // Record every play locally so Watch History works signed out too (#54).
        WatchHistory.record(item)
        details = null
        error = null
        firstFrameRendered = false
        videoAspect = 16f / 9f
        aspectFromFrames = false
        decodedHeight = null
        playingFormat = null
        loading = true
        sheet = null
        comments.clearFor(item.id)
        liveChat.stop()
        accountState = null
        inWatchLater = false
        audioOptions = emptyList()
        captionText = null
        // Captions from the previous video must never leak into this one:
        // activeCues drive captionText in syncFromPlayer, and a stale
        // loadedSubtitleUrl would suppress re-fetching the same track.
        activeCues = emptyList()
        loadedSubtitleUrl = null
        subtitleFetchJob?.cancel()
        speedPanelOpen = false
        videoZoom = 1f
        portraitFullscreen = false
        if (item.localUri != null) {

            details = VideoDetails(
                item = item,
                description = "",
                likes = 0,
                dislikes = -1,
                subscribers = 0,
                related = emptyList(),
                playable = true,
                quality = null,
                qualities = emptyList(),
                aspect = null,
            )
            loading = false
            if (startPlayback) startPlayback(item)
            return
        }
        if (Account.signedIn) {
            scope.launch {
                runCatching { InnerTube.videoState(item.id) }
                    .onSuccess {
                        if (current?.id == item.id) {
                            accountState = it; originalLike = it.like
                        }
                    }
                    .onFailure {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        if (BuildConfig.DEBUG) Log.w(TAG, "account state for ${item.id}", it)
                    }
            }
        }
        loadJob?.cancel()
        val myJob = scope.launch {
            try {
                val d = YouTube.details(item.id)
                if (BuildConfig.DEBUG) {
                    Log.i("TuboTime", "details +${android.os.SystemClock.elapsedRealtime() - openedAt}ms")
                }
                // A queued transition (Next button) may have moved on while
                // details were loading; never let this stale job replace
                // the now-current item or restart the old video.
                if (current?.id != item.id) return@launch
                details = d
                refreshTracks()

                if (!aspectFromFrames) d.aspect?.let { videoAspect = it }

                comments.load(item.id)
                known[item.id] = d.item
                d.related.forEach { known[it.id] = it }
                if (!d.playable) error = "No playable stream was found for this video."
                else if (startPlayback) startPlayback(d.item)

                // Related fallback (up to 7 /next rounds) must not block
                // playback: fetch it async and merge, guarded by video id,
                // like the dislikes fetch below.
                loadFallbackRelated(item.id, d.item.title)
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val dislikes = fetchDislikeCount(item.id)
                    if (dislikes >= 0) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            if (current?.id == item.id) {
                                details = details?.copy(dislikes = dislikes)
                            }
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (current?.id != item.id) return@launch
                if (BuildConfig.DEBUG) Log.w(TAG, "details failed for ${item.id}", t)
                error = YouTube.friendlyError(t)
                comments.load(item.id)
            } finally {
                if (loadJob === coroutineContext[kotlinx.coroutines.Job]) loading = false
            }
        }
        loadJob = myJob
    }

    private fun mediaItemFor(item: VideoItem): MediaItem {
        val localUri = item.localUri
        val metadata = MediaMetadata.Builder()
            .setTitle(item.title)
            .setArtist(item.channel)
            .setArtworkUri(item.thumbnail?.toUri())
            .apply {
                if (localUri != null) {
                    setExtras(android.os.Bundle().apply {
                        putString("local_uri", localUri)
                        item.iptvUserAgent?.let { putString("iptv_ua", it) }
                        item.iptvReferrer?.let { putString("iptv_referrer", it) }
                    })
                }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(item.id)
            .setMediaMetadata(metadata)
            .apply {
                if (localUri != null) {


                    setRequestMetadata(
                        MediaItem.RequestMetadata.Builder().setMediaUri(localUri.toUri()).build(),
                    )
                }
            }
            .build()
    }

    private fun startPlayback(item: VideoItem, startPositionMs: Long? = null, autoPlay: Boolean = true) {
        val player = controller ?: run { pendingStart = item; return }

        // Live IPTV always joins at the live edge, never at a saved
        // position (the window has moved on since it was recorded).
        val startMs = if (item.id.startsWith("iptv:")) {
            androidx.media3.common.C.TIME_UNSET
        } else {
            startPositionMs ?: ResumeStore.startPosition(item.id)
        }
        replaceCurrent(player, item, positionMs = startMs)
        if (autoPlay) player.play() else player.pause()
        if (selectedSubtitleLanguage != null) setSubtitleLanguage(selectedSubtitleLanguage)
        refreshTracks()
    }

    




    private fun replaceCurrent(player: MediaController, item: VideoItem, positionMs: Long) {
        if (player.mediaItemCount == 0) {
            player.setMediaItem(mediaItemFor(item), positionMs)
        } else {


            swapping = true
            try {
                val index = player.currentMediaItemIndex
                player.addMediaItem(index + 1, mediaItemFor(item))
                player.seekTo(index + 1, positionMs)
                player.removeMediaItem(index)
            } finally {
                swapping = false
            }
        }
        player.prepare()
    }


    fun playNext(item: VideoItem) {
        val player = controller ?: return
        known[item.id] = item
        if (current == null || player.mediaItemCount == 0) { open(item, expand = false); return }
        player.addMediaItem(player.currentMediaItemIndex + 1, mediaItemFor(item))
        actionMessage = "Playing next"
        continueIfEnded(player)
    }


    private fun continueIfEnded(player: MediaController) {
        if (player.playbackState == Player.STATE_ENDED && player.currentMediaItemIndex + 1 < player.mediaItemCount) {
            player.seekTo(player.currentMediaItemIndex + 1, 0L)
            player.play()
        }
    }

    fun addToQueue(item: VideoItem) {
        val player = controller ?: return
        known[item.id] = item
        if (current == null || player.mediaItemCount == 0) { open(item, expand = false); return }
        player.addMediaItem(mediaItemFor(item))
        actionMessage = "Added last in queue"
        continueIfEnded(player)
    }


    fun playFromQueue(index: Int) {
        val player = controller ?: return
        val target = player.currentMediaItemIndex + 1 + index
        if (target !in 0 until player.mediaItemCount) return
        player.seekTo(target, 0L)
        // Seeking while IDLE (e.g. after an error) never starts playback
        // on its own — the queue item sits there until another video is
        // opened manually, which calls prepare(). Prepare explicitly.
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    fun removeFromQueue(index: Int) {
        val player = controller ?: return
        player.removeMediaItem(player.currentMediaItemIndex + 1 + index)
    }

    fun clearQueue() {
        val player = controller ?: return
        val from = player.currentMediaItemIndex + 1
        if (from < player.mediaItemCount) player.removeMediaItems(from, player.mediaItemCount)
    }

    private fun rebuildQueue() {
        val player = controller ?: return
        val from = player.currentMediaItemIndex + 1
        queue = (from until player.mediaItemCount).map { i -> itemFor(player.getMediaItemAt(i)) }
        QueueStore.save(queue)
        saveSession(force = true)
    }

    private var lastSessionSaveAtMs = 0L
    private var lastSessionSavedPositionMs = -1L

    /** Persist tab-independent playback session for restore after close/crash/update. */
    fun saveSession(force: Boolean = false) {
        val item = current ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        var position = controller?.currentPosition?.coerceAtLeast(0L) ?: positionMs
        // Right after a restore the player may briefly report 0; never let
        // that overwrite the saved position we just restored from.
        if (position == 0L && lastSessionSavedPositionMs > 10_000) position = lastSessionSavedPositionMs
        if (!force && now - lastSessionSaveAtMs < 4_000 &&
            kotlin.math.abs(position - lastSessionSavedPositionMs) < 4_000
        ) return
        lastSessionSaveAtMs = now
        lastSessionSavedPositionMs = position
        SessionStore.savePlayer(
            current = item,
            queue = if (isMusicMode) musicQueue else queue,
            queueIndex = 0,
            positionMs = position,
            wasPlaying = controller?.playWhenReady == true,
            expanded = expanded,
            isMusicMode = isMusicMode,
        )
    }

    private fun itemFor(media: MediaItem): VideoItem = known[media.mediaId] ?: VideoItem(
        id = media.mediaId,
        title = media.mediaMetadata.title?.toString().orEmpty(),
        channel = media.mediaMetadata.artist?.toString().orEmpty(),
        channelUrl = null,
        thumbnail = media.mediaMetadata.artworkUri?.toString(),
        avatar = null,
        durationSec = 0,
        views = -1,
        uploaded = null,
    ).also { known[media.mediaId] = it }

    /** Async related-fallback merge; no-op when extractor related is full. */
    private fun loadFallbackRelated(itemId: String, title: String) {
        if ((details?.related?.size ?: 0) >= 80) return
        scope.launch(Dispatchers.IO) {
            val extra = runCatching { YouTube.fallbackRelated(itemId, title) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .getOrDefault(emptyList())
            if (extra.isEmpty()) return@launch
            withContext(Dispatchers.Main) {
                if (current?.id != itemId) return@withContext
                val d = details?.takeIf { it.item.id == itemId } ?: return@withContext
                val merged = mergeRelated(d.related, extra, itemId)
                if (merged.size != d.related.size) {
                    details = d.copy(related = merged)
                    merged.forEach { known[it.id] = it }
                }
            }
        }
    }

    private fun autoPlayNext() {
        val curr = current ?: return
        val currId = curr.id

        if (isMusicMode && musicQueue.isNotEmpty()) {
            skipNext()
            return
        }
        val relList = details?.related.orEmpty().filter { it.id != currId }

        val next = if (isMusicMode) {
            relList.firstOrNull { isMusicTrack(it) } ?: relList.firstOrNull()
        } else {
            relList.firstOrNull { it.channel.equals(curr.channel, ignoreCase = true) } ?: relList.firstOrNull()
        }
        if (next != null) {
            actionMessage = "Up next: ${next.title}"
            if (isMusicMode) openMusic(next, expand = expanded) else open(next, expand = expanded)
        } else {
            scope.launch {
                // details() no longer blocks on the related fallback, so
                // fetch it here when the extractor list alone is thin.
                runCatching {
                    val d = YouTube.details(currId)
                    if (d.related.size >= 80) d
                    else d.copy(related = mergeRelated(d.related, YouTube.fallbackRelated(currId, d.item.title), currId))
                }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    .onSuccess { d ->
                        if (current?.id != currId) return@onSuccess
                        val list = d.related.filter { it.id != currId }
                        val rel = if (isMusicMode) {
                            list.firstOrNull { isMusicTrack(it) } ?: list.firstOrNull()
                        } else {
                            list.firstOrNull { it.channel.equals(curr.channel, ignoreCase = true) } ?: list.firstOrNull()
                        }
                        if (rel != null) {
                            actionMessage = "Up next: ${rel.title}"
                            if (isMusicMode) openMusic(rel, expand = expanded) else open(rel, expand = expanded)
                        }
                    }
            }
        }
    }


    private var swapping = false

    private fun onPlayerMovedTo(media: MediaItem) {
        val player = controller ?: return
        if (swapping || media.mediaId.isBlank()) return

        if (player.currentMediaItemIndex > 0) player.removeMediaItems(0, player.currentMediaItemIndex)
        if (media.mediaId != current?.id) show(itemFor(media), startPlayback = false)
    }


    val segments: List<SponsorBlock.Segment>
        get() = current?.id?.let { SponsorBlock.forUi[it] }.orEmpty()


    val askSegment: SponsorBlock.Segment?
        get() = if (!SponsorBlock.enabled) null else segments.firstOrNull {
            it.action == SponsorBlock.Action.Button && positionMs in it.startMs until it.endMs - 500
        }

    fun skipSegment(segment: SponsorBlock.Segment) = seekTo(segment.endMs)

    fun undoSkip(skip: SponsorBlock.Skip) {
        if (skip.videoId == current?.id) seekTo(skip.segment.startMs)
        SponsorBlock.lastSkip = null
    }


    fun refreshAccountState() {
        val item = current ?: return
        accountState = null
        inWatchLater = false
        if (!Account.signedIn) return
        scope.launch {
            runCatching { InnerTube.videoState(item.id) }
                .onSuccess {
                    if (current?.id == item.id) {
                        accountState = it; originalLike = it.like
                    }
                }
                .onFailure { Log.w(TAG, "account state for ${item.id}", it) }
        }
    }


    val displayLikes: Long
        get() {
            val base = details?.likes ?: return -1
            val delta = current?.id?.let { likeDeltas[it] } ?: 0L
            return (base + delta).coerceAtLeast(0)
        }

    val displayDislikes: Long
        get() {
            val base = details?.dislikes ?: return -1
            if (base < 0) return -1
            val delta = current?.id?.let { dislikeDeltas[it] } ?: 0L
            return (base + delta).coerceAtLeast(0)
        }

    private fun likeWeight(status: LikeStatus): Long = when (status) {
        LikeStatus.Like -> 1L
        LikeStatus.Dislike -> -1L
        LikeStatus.None -> 0L
    }

    private fun dislikeWeight(status: LikeStatus): Long = if (status == LikeStatus.Dislike) 1L else 0L

    /**
     * Tapping a thumb is optimistic for everyone, signed in or not. The visible count moves
     * immediately; the network call only decides whether the choice survives a restart.
     */
    fun setLike(target: LikeStatus) {
        val id = current?.id ?: return
        val before = currentLike
        val next = if (before == target) LikeStatus.None else target
        likeOverrides = likeOverrides + (id to next)
        likeDeltas = likeDeltas + (id to ((likeDeltas[id] ?: 0L) + likeWeight(next) - likeWeight(before)))
        dislikeDeltas = dislikeDeltas + (id to ((dislikeDeltas[id] ?: 0L) + dislikeWeight(next) - dislikeWeight(before)))
        actionMessage = when (next) {
            LikeStatus.Like -> "Liked"
            LikeStatus.Dislike -> "Not for me"
            LikeStatus.None -> "Rating removed"
        }

        if (!Account.signedIn) return
        val previousAccount = accountState
        accountState = previousAccount?.copy(like = next)
        scope.launch {
            runCatching { InnerTube.setLike(id, next) }
                .onFailure {
                    if (current?.id == id) {
                        likeOverrides = likeOverrides + (id to before)
                        likeDeltas = likeDeltas + (id to ((likeDeltas[id] ?: 0L) - likeWeight(next) + likeWeight(before)))
                        dislikeDeltas = dislikeDeltas + (id to ((dislikeDeltas[id] ?: 0L) - dislikeWeight(next) + dislikeWeight(before)))
                        accountState = previousAccount
                        actionMessage = "Couldn't update your like."
                    }
                }
        }
    }

    fun toggleLike() = setLike(LikeStatus.Like)

    fun toggleDislike() = setLike(LikeStatus.Dislike)

    fun toggleSubscribe() {
        val before = accountState ?: return
        val channelId = before.channelId
            ?: details?.item?.channelUrl?.substringAfter("/channel/", "")?.takeIf { it.startsWith("UC") }
            ?: return
        val subscribe = before.subscribed != true
        accountState = before.copy(subscribed = subscribe, channelId = channelId)
        scope.launch {
            runCatching { InnerTube.setSubscribed(channelId, subscribe) }
                .onFailure {
                    if (accountState?.channelId == channelId) accountState = before
                    actionMessage = "Couldn't update your subscription."
                }
        }
    }

    var hypeSending by mutableStateOf(false)
        private set

    /**
     * Send one free Hype. No optimistic state and no retry: hype cannot
     * be undone, counts against 3/week, and a silent retry could spend
     * two. On success re-read account state so the offer/points refresh
     * from the server.
     */
    fun sendHype(option: HypeOption) {
        val id = current?.id ?: return
        if (hypeSending) return
        hypeSending = true
        scope.launch {
            runCatching { InnerTube.sendHype(option) }
                .onSuccess { toast ->
                    actionMessage = toast ?: "Hyped! Points sent."
                    runCatching { InnerTube.videoState(id) }.onSuccess {
                        if (current?.id == id) accountState = it
                    }
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    actionMessage = it.message?.takeIf { m -> m.isNotBlank() }
                        ?: "Couldn't hype this video."
                }
            hypeSending = false
        }
    }

    fun toggleWatchLater() {
        val id = current?.id ?: return
        val add = !inWatchLater
        inWatchLater = add
        scope.launch {
            runCatching { InnerTube.setInWatchLater(id, add) }
                .onSuccess { actionMessage = if (add) "Saved to Watch later" else "Removed from Watch later" }
                .onFailure {
                    if (current?.id == id) inWatchLater = !add
                    actionMessage = "Couldn't update Watch later."; Log.w(TAG, "watch later $id", it)
                }
        }
    }


    fun saveToWatchLater(video: VideoItem) {
        scope.launch {
            runCatching { InnerTube.setInWatchLater(video.id, true) }
                .onSuccess {
                    if (current?.id == video.id) inWatchLater = true
                    actionMessage = "Saved to Watch later"
                }
                .onFailure { actionMessage = "Couldn't save to Watch later."; Log.w(TAG, "watch later ${video.id}", it) }
        }
    }

    



    fun setQuality(height: Int?, preferHdr: Boolean = QualityPreference.hdr) {
        QualityPreference.set(height, preferHdr)
        val player = controller ?: return
        val item = details?.item ?: current ?: return

        // The service rebuilds the source from the exact rendition StreamSelection
        // picked. Forcing a min/max height here would filter that rendition out when
        // an HDR row falls back to a lower SDR height, leaving the player with no
        // video track at all.
        if (item.isLive) {
            details = details?.copy(quality = height?.let { "${it}p" } ?: "Live")
            return
        }

        val position = player.currentPosition
        val playWhenReady = player.playWhenReady
        replaceCurrent(player, item, position)
        player.playWhenReady = playWhenReady
        val info = StreamCache.get(item.id) ?: return
        val picked = StreamSelection.pick(info)
        details = details?.copy(
            quality = picked.playedHeight?.let { "${it}p${if (picked.hdr) " HDR" else ""}" },
        )
    }

    /** Refresh the audio-track list from the resolved stream info. */
    fun refreshTracks() {
        val id = current?.id ?: return
        if (id.startsWith("iptv:")) return // no YouTube stream info to fetch
        val cached = StreamCache.get(id)
        if (cached != null) {
            syncAudioPreference(cached)
            audioOptions = StreamSelection.audioOptions(cached)
            if (selectedSubtitleLanguage != null) setSubtitleLanguage(selectedSubtitleLanguage)
            return
        }
        scope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { StreamCache.getOrLoad(id) }.getOrNull()
            } ?: return@launch
            if (current?.id != id) return@launch
            syncAudioPreference(info)
            audioOptions = StreamSelection.audioOptions(info)
            if (selectedSubtitleLanguage != null) setSubtitleLanguage(selectedSubtitleLanguage)
        }
    }

    /** A saved language that this video does not offer falls back to Original, not silence. */
    private fun syncAudioPreference(info: org.schabi.newpipe.extractor.stream.StreamInfo) {
        val wanted = AudioTrackPreference.key ?: return
        val offered = StreamSelection.audioTracks(info)
        if (offered.none { it.key == wanted || wanted.startsWith(it.key) }) AudioTrackPreference.reset()
    }

    /**
     * Swap the audio rendition without losing the place. The service re-reads the persisted
     * preference when it builds the next media source.
     */
    fun setAudioTrack(option: AudioTrackOption?) {
        AudioTrackPreference.set(if (option == null || option.isOriginal) null else option.key, option?.label ?: "Original")
        val player = controller ?: return
        val item = details?.item ?: current ?: return
        val position = player.currentPosition
        val playWhenReady = player.playWhenReady
        replaceCurrent(player, item, position)
        player.playWhenReady = playWhenReady
        actionMessage = "Audio: ${option?.label ?: "Original"}"
    }

    // Restored from the persisted caption preference (CaptionPreference
    // is init'd in YTXTubeApplication before any PlayerState exists):
    // captions the user turned on stay on across restarts, in their
    // language, instead of resetting to off every process start.
    var selectedSubtitleLanguage by mutableStateOf<String?>(
        if (CaptionPreference.enabled) CaptionPreference.languageTag else null
    )
        private set

    private var activeCues by mutableStateOf<List<ParsedCue>>(emptyList())
    private var subtitleFetchJob: kotlinx.coroutines.Job? = null
    private var loadedSubtitleUrl: String? = null

    fun setSubtitleLanguage(code: String?, trackUrl: String? = null) {
        selectedSubtitleLanguage = code
        // Persist the choice. This is also re-applied programmatically
        // on every open/transition, so only write on an actual change.
        if (code == null) {
            if (CaptionPreference.enabled) CaptionPreference.set(false)
        } else {
            if (!CaptionPreference.enabled) CaptionPreference.set(true)
            if (CaptionPreference.languageTag != code) CaptionPreference.setLanguage(code)
        }
        subtitleFetchJob?.cancel()
        val p = controller
        try {
            if (code == null) {
                p?.trackSelectionParameters = p?.trackSelectionParameters
                    ?.buildUpon()
                    ?.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    ?.build() ?: return
                activeCues = emptyList()
                loadedSubtitleUrl = null
                captionText = null
                actionMessage = "Captions off"
                return
            } else {
                p?.trackSelectionParameters = p?.trackSelectionParameters
                    ?.buildUpon()
                    ?.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    ?.setPreferredTextLanguage(code)
                    ?.build() ?: return
                actionMessage = "Captions on"
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error setting subtitle language", e)
        }

        val videoId = current?.id ?: return
        val url = trackUrl ?: run {
            val info = StreamCache.get(videoId)
            info?.subtitles?.firstOrNull { it.languageTag == code }?.content
                ?: CaptionTracks.get(videoId)?.firstOrNull { it.languageTag == code }?.url
        }

        if (url == null) {
            // No track for this language/video: drop any cues still loaded
            // from a previous video or language instead of showing them.
            activeCues = emptyList()
            loadedSubtitleUrl = null
            captionText = null
            return
        }
        // Skip re-fetching the same VTT: this is called from several paths
        // per video open, and cancellation doesn't stop the blocking fetch.
        if (!(url == loadedSubtitleUrl && activeCues.isNotEmpty())) {
            subtitleFetchJob = scope.launch(Dispatchers.IO) {
                val cues = SubtitleParser.fetchAndParse(url)
                withContext(Dispatchers.Main) {
                    if (current?.id != videoId || selectedSubtitleLanguage != code) return@withContext
                    loadedSubtitleUrl = url
                    // Sorted by start: captionCueAt binary-searches.
                    activeCues = cues.sortedBy { it.startMs }
                    val pos = controller?.currentPosition ?: 0L
                    captionText = captionCueAt(activeCues, pos)?.text
                }
            }
        }
    }

    fun setCaptions(on: Boolean) {
        if (!on) {
            setSubtitleLanguage(null)
        } else {
            val videoId = current?.id
            val info = videoId?.let { StreamCache.get(it) }
            val wanted = CaptionPreference.languageTag
            val firstCode = info?.subtitles?.firstOrNull {
                    it.isUrl && it.content.isNotBlank() && it.languageTag == wanted
                }?.languageTag
                ?: info?.subtitles?.firstOrNull { it.isUrl && it.content.isNotBlank() }?.languageTag
                ?: CaptionTracks.get(videoId.orEmpty())
                    ?.firstOrNull { it.languageTag == wanted }?.languageTag
                ?: CaptionTracks.get(videoId.orEmpty())?.firstOrNull()?.languageTag
                ?: wanted
            setSubtitleLanguage(firstCode)
        }
    }


    fun retry() = current?.let { item -> StreamCache.invalidate(item.id); current = null; open(item) }

    fun togglePlay() {
        val player = controller ?: return
        if (player.isPlaying) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
        isPlaying = player.isPlaying
        saveSession(force = true)
    }


    fun seekBy(deltaMs: Long): Long {
        val player = controller ?: return 0L
        val from = player.currentPosition
        seekTo(from + deltaMs)
        return positionMs - from
    }

    fun seekTo(ms: Long) {
        val player = controller ?: return
        val max = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = ms.coerceIn(0L, max)
        positionMs = target
        player.seekTo(target)
    }

    fun beginScrubDragging() {
        if (scrubDragging) return
        val player = controller
        resumePlayAfterScrub = player?.isPlaying == true
        if (resumePlayAfterScrub) player?.pause()
        scrubDragging = true
    }


    fun endScrubDragging(seekMs: Long? = null) {
        if (!scrubDragging) return
        val player = controller
        val resume = resumePlayAfterScrub
        resumePlayAfterScrub = false
        scrubDragging = false
        scrubPreviewMs = null
        if (seekMs != null) seekTo(seekMs)
        if (resume) player?.play()
    }


    fun beginHoldSpeed(): Boolean {
        val player = controller ?: return false
        if (holdSpeedLocked) { unlockHoldSpeed(); return false }
        if (scrubDragging || speedBeforeHold != null) return false
        if (!player.isPlaying) return false
        speedBeforeHold = player.playbackParameters.speed
        holdSpeedActive = true
        previewSpeed(2f)
        return true
    }

    /** Swipe down while holding 2x locks it (YouTube-style); tap the pill to unlock. */
    fun lockHoldSpeed() {
        if (holdSpeedActive) holdSpeedLocked = true
    }

    fun unlockHoldSpeed() {
        if (!holdSpeedLocked) return
        holdSpeedLocked = false
        endHoldSpeed()
    }

    fun endHoldSpeed() {
        if (holdSpeedLocked) return
        val restore = speedBeforeHold ?: return
        speedBeforeHold = null
        holdSpeedActive = false
        previewSpeed(restore)
    }


    fun previewSpeed(value: Float) {
        val player = controller ?: return
        val s = PlaybackSpeed.snap(value)
        if (player.playbackParameters.speed != s) player.setPlaybackSpeed(s)
        speed = s
    }

    




    fun commitSpeed(value: Float) {
        previewSpeed(value)
        val s = PlaybackSpeed.snap(value)
        PlaybackSpeed.saveForChannel(current?.channel, s)
        if (!PlaybackSpeed.remember) return
        if (PlaybackSpeed.isNormal(s) && !PlaybackSpeed.isNormal(PlaybackSpeed.saved)) PlaybackSpeed.setRemember(false, 1f)
        else PlaybackSpeed.save(s)
    }

    fun toggleRememberSpeed() = PlaybackSpeed.setRemember(!PlaybackSpeed.remember, speed)


    fun setAudioOnly(on: Boolean) {
        AudioOnly.set(on)
        applyVideoTrack()
    }

    




    fun setBackground(background: Boolean) {
        if (wantBackground == background) return
        wantBackground = background
        if (isMusicMode) return
        applyVideoTrack()
    }

    





    private var wantBackground = false


    private fun applyVideoTrack() {
        runCatching {
            // Music keeps its video track alive in the background. Toggling it off and on
            // made the decoder re-init, which is the audible dip heard when reopening the
            // app during background playback.
            if (isMusicMode) return
            val off = AudioOnly.enabled || wantBackground
            val player = controller ?: return
            if (player.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_VIDEO) == off) return
            Log.i(TAG, if (off) "video off (${if (AudioOnly.enabled) "audio only" else "background"})" else "video on")
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, off)
                .build()
        }
    }

    fun close() {
        SessionStore.clearPlayer()
        loadJob?.cancel()
        subtitleFetchJob?.cancel()
        // A sleep timer left running would pause whatever plays next,
        // long after this player was closed.
        clearSleepTimer()
        // Caption state belongs to the closed video; the selected
        // language is a user preference and is kept (persisted via
        // CaptionPreference) for the next open.
        captionText = null
        activeCues = emptyList()
        loadedSubtitleUrl = null
        pendingStart = null
        controller?.run { stop(); clearMediaItems() }
        queue = emptyList()
        expanded = false
        fullscreen = false
        portraitFullscreen = false
        sheet = null
        current = null
        details = null
        error = null
        loading = false
    }

    




    internal fun onConnected() {
        controller?.repeatMode =
            if (PlaybackPresets.loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        controller?.shuffleModeEnabled = PlaybackPresets.shuffleEnabled
        syncFromPlayer()
        applyVideoTrack()
        controller?.videoSize?.let(::takeVideoSize)
        pendingStart?.let { pendingStart = null; startPlayback(it); return }
        val player = controller ?: return
        if (player.mediaItemCount == 0 && current == null) {
            val session = SessionStore.loadPlayer()
            if (session != null) {
                // Never resurrect the removed music mode from an old session.
                isMusicMode = false
                expanded = false
                lastSessionSavedPositionMs = session.positionMs
                known[session.current.id] = session.current
                session.queue.forEach { known[it.id] = it }
                queue = session.queue
                show(session.current, startPlayback = false)
                // Restore paused at the saved position, queue behind it.
                startPlayback(session.current, startPositionMs = session.positionMs, autoPlay = false)
                if (session.queue.isNotEmpty()) {
                    player.addMediaItems(session.queue.map { mediaItemFor(it) })
                }
                rebuildQueue()
                syncFromPlayer()
                return
            }
        }
        if (player.mediaItemCount <= 1) {
            QueueStore.load().forEach { item ->
                known[item.id] = item
                player.addMediaItem(mediaItemFor(item))
            }
        }
        rebuildQueue()
        val playing = player.currentMediaItem ?: return
        if (current != null || playing.mediaId.isBlank()) return
        val meta = playing.mediaMetadata
        val item = VideoItem(
            id = playing.mediaId,
            title = meta.title?.toString().orEmpty(),
            channel = meta.artist?.toString().orEmpty(),
            channelUrl = null,
            thumbnail = meta.artworkUri?.toString(),
            avatar = null,
            durationSec = player.duration.takeIf { it > 0 }?.div(1000) ?: 0L,
            views = -1,
            uploaded = null,
        )
        current = item
        loadJob = scope.launch {
            runCatching { YouTube.details(item.id) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .onSuccess {
                    if (current?.id != item.id) return@onSuccess
                    details = it; current = it.item; refreshTracks()
                    loadFallbackRelated(item.id, it.item.title)
                }
        }
    }

    internal fun syncFromPlayer() {
        val player = controller ?: return
        isPlaying = player.isPlaying

        isBuffering = player.playbackState == Player.STATE_BUFFERING || StreamRecovery.recovering == current?.id
        positionMs = player.currentPosition.coerceAtLeast(0L)
        bufferedMs = player.bufferedPosition.coerceAtLeast(0L)
        durationMs = player.duration.takeIf { it > 0 } ?: ((current?.durationSec ?: 0L) * 1000L)
        speed = player.playbackParameters.speed
        // MediaController has no videoFormat; the selected video
        // track's format carries the frame rate.
        videoFps = player.currentTracks.groups
            .firstOrNull { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && it.isSelected }
            ?.let { group ->
                (0 until group.length)
                    .firstOrNull { group.isTrackSelected(it) }
                    ?.let { group.getTrackFormat(it).frameRate }
            }
            ?.takeIf { it > 0f } ?: 0f
        loopEnabled = player.repeatMode == Player.REPEAT_MODE_ONE

        if (selectedSubtitleLanguage != null && activeCues.isNotEmpty()) {
            val pos = positionMs
            captionText = captionCueAt(activeCues, pos)?.text
        } else if (selectedSubtitleLanguage == null) {
            captionText = null
        }
        saveSession()
    }

    internal val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncFromPlayer()
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) rebuildQueue()
            // Queue adds resolve asynchronously in the session, so an item
            // added at/after the end of the current video can land in the
            // timeline after STATE_ENDED already fired — continueIfEnded()
            // at add time saw the old item count and did nothing, and the
            // player stays ENDED with a playable queue behind it. Advance
            // when the timeline actually gains the next item.
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) &&
                player.playbackState == Player.STATE_ENDED &&
                !sleepAtEndOfVideo &&
                player.repeatMode != Player.REPEAT_MODE_ONE &&
                player.currentMediaItemIndex + 1 < player.mediaItemCount
            ) {
                player.seekTo(player.currentMediaItemIndex + 1, 0L)
                player.play()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                val p = controller ?: return
                if (sleepAtEndOfVideo) {
                    // Sleep timer "End of video" (#37): stop here, no autoplay.
                    sleepAtEndOfVideo = false
                    p.pause()
                    actionMessage = "Sleep timer ended"
                    return
                }
                if (p.repeatMode == Player.REPEAT_MODE_ONE) return
                if (p.currentMediaItemIndex + 1 < p.mediaItemCount) {
                    p.seekTo(p.currentMediaItemIndex + 1, 0L)
                    p.play()
                } else if (autoPlayEnabled) {
                    autoPlayNext()
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem != null) onPlayerMovedTo(mediaItem)
            val lang = selectedSubtitleLanguage
            if (lang != null) {
                setSubtitleLanguage(lang)
            } else {
                captionText = null
                activeCues = emptyList()
                loadedSubtitleUrl = null
                subtitleFetchJob?.cancel()
            }
        }

        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            val text = cueGroup.cues
                .mapNotNull { cue -> cue.text?.toString()?.takeIf { it.isNotBlank() } }
                .joinToString("\n")
            // A blank cue group means the line ended: clear instead of
            // leaving the previous line stuck on screen.
            captionText = text.ifBlank { null }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) = takeVideoSize(videoSize)

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            val vs = controller?.videoSize ?: return
            if (vs.width <= 0 || vs.height <= 0) return
            val w = (vs.width * vs.pixelWidthHeightRatio).roundToInt()
            describeFormat(w, vs.height)
        }

        override fun onRenderedFirstFrame() {
            Log.i("YTXTubeTime", "first frame +${android.os.SystemClock.elapsedRealtime() - openedAt}ms")
            firstFrameRendered = true
            error = null
        }

        override fun onPlayerError(e: PlaybackException) {
            val status = (e.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
            Log.w(TAG, "playback error ${e.errorCodeName}${status?.let { " (HTTP $it)" } ?: ""} for ${current?.id}", e)

            // StreamRecoverer also recovers network/timeout/parsing/decoder
            // errors; stamping the error panel for those left it stuck over
            // successfully recovered playback.
            if (StreamRecovery.recovering == current?.id) return
            if (controller?.currentMediaItem?.mediaId?.let { it != current?.id } == true) return
            error = if (current?.id?.startsWith("iptv:") == true) {
                when (e.errorCode) {
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                        "This channel refused the stream${status?.let { " (HTTP $it)" } ?: ""}. It may be offline or geo-blocked — try again or pick another channel."
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                        "Couldn't reach this channel. Check your network and try again."
                    else -> "This channel couldn't be played (${e.errorCodeName}). Try again or pick another channel."
                }
            } else {
                when (e.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Lost the connection. Check your network and try again."
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "YouTube refused the stream. Try again."
                    else -> "This video couldn't be played."
                }
            }
        }
    }

    private fun takeVideoSize(videoSize: VideoSize) {
        if (videoSize.width <= 0 || videoSize.height <= 0) return
        videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
        aspectFromFrames = true

        val w = (videoSize.width * videoSize.pixelWidthHeightRatio).roundToInt()
        describeFormat(w, videoSize.height)
    }


    private fun describeFormat(width: Int, height: Int) {
        val tier = qualityTier(width, height)
        if (decodedHeight != tier) {
            Log.i("YTXTubeTime", "now ${tier}p (${width}×${height}) at +${android.os.SystemClock.elapsedRealtime() - openedAt}ms")
        }
        decodedHeight = tier
        val formats = controller?.currentTracks?.groups.orEmpty()
            .filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
            .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) } }
        val format = formats.firstOrNull { it.height == height }
        if (format == null) {
            playingFormat = "${tier}p"
            return
        }
        run {
            val codec = when {
                format.codecs?.startsWith("avc") == true -> "H.264"
                format.codecs?.startsWith("vp9") == true || format.codecs?.startsWith("vp09") == true -> "VP9"
                format.codecs?.startsWith("av01") == true -> "AV1"
                else -> format.codecs ?: format.sampleMimeType ?: "?"
            }
            val auto = if (formats.size > 1) "Auto" else null
            val labelTier = qualityTier(format.width, format.height)
            val codecText = format.codecs?.lowercase(java.util.Locale.US).orEmpty()
            val hdr = format.colorInfo?.let {
                it.colorTransfer == C.COLOR_TRANSFER_ST2084 || it.colorTransfer == C.COLOR_TRANSFER_HLG ||
                    it.hdrStaticInfo != null
            } == true || codecText.contains("vp09.02") || codecText.contains("vp9.2") ||
                (codecText.startsWith("av01") &&
                    (codecText.split('.').getOrNull(3)?.take(2)?.toIntOrNull() ?: 0) >= 10)
            playingFormat = listOfNotNull(
                auto,
                "${labelTier}p",
                if (hdr) "HDR" else null,
                codec,
                format.id?.substringAfterLast(":")?.let { "itag $it" },
            ).joinToString(" · ")
        }
    }
}

@Composable
fun rememberPlayerState(): PlayerState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { PlayerState(scope) }
    DisposableEffect(context) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            runCatching { future.get() }.getOrNull()?.let { controller ->
                state.controller = controller
                controller.addListener(state.listener)
                state.onConnected()
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            state.controller?.removeListener(state.listener)
            MediaController.releaseFuture(future)
            state.controller = null
        }
    }

    // Position poll only while the UI is started: in background/screen-off
    // playback nothing reads positionMs, and the service-side ResumeSaver
    // already persists progress. Polling there just woke the main looper
    // twice a second (plus a session JSON write every few seconds).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var uiStarted by remember {
        mutableStateOf(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> uiStarted = true
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> uiStarted = false
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(
        state.isPlaying,
        PowerSaver.active,
        uiStarted,
        state.videoControlsVisible,
        state.selectedSubtitleLanguage,
        state.scrubDragging,
    ) {
        while (isActive && state.isPlaying && uiStarted) {
            state.syncFromPlayer()
            // Controls hidden and no captions: nothing on screen needs
            // sub-second position, so wake the main looper half as
            // often through a long video (see positionPollMs).
            delay(
                positionPollMs(
                    powerSaver = PowerSaver.active,
                    controlsVisible = state.videoControlsVisible,
                    captionsOn = state.selectedSubtitleLanguage != null,
                    scrubbing = state.scrubDragging,
                ),
            )
        }
    }
    return state
}

enum class PlayerSheet { Quality, Comments, Queue, Settings, Speed, Audio, Subtitles }

/** How the video surface is fitted into its box. STRETCH distorts to fill (#47). */
enum class VideoAspectMode { FIT, FILL, STRETCH }

private const val TAG = "YTXTube"

/** Back-history depth kept for skipPrevious; older entries are dropped. */
internal const val MAX_PREVIOUS_STACK = 50

/** Append, dropping the oldest entries so the deque never exceeds [max]. */
internal fun <T> ArrayDeque<T>.pushCapped(item: T, max: Int) {
    addLast(item)
    while (size > max) removeFirst()
}

/**
 * Cue active at [posMs], or null. [cues] must be sorted by startMs
 * (PlayerState sorts on assignment). Binary search for the last cue
 * starting at/before [posMs] instead of scanning every cue on every
 * position poll; a short walk back covers overlapping cues (a long
 * cue spanning shorter ones), returning the earliest match like the
 * old firstOrNull scan did for overlaps within that window.
 */
internal fun captionCueAt(cues: List<ParsedCue>, posMs: Long): ParsedCue? {
    if (cues.isEmpty() || posMs < cues.first().startMs) return null
    var lo = 0
    var hi = cues.lastIndex
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (cues[mid].startMs <= posMs) lo = mid else hi = mid - 1
    }
    var match: ParsedCue? = null
    var i = lo
    while (i >= 0 && lo - i < 8) {
        val cue = cues[i]
        if (posMs in cue.startMs..cue.endMs) match = cue
        i--
    }
    return match
}
