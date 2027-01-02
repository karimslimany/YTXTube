package com.tensei.ytxtube

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.AdaptationSet
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Period
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.Stream
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors





@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private var sponsorSkipper: SponsorSkipper? = null
    private var streamRecoverer: StreamRecoverer? = null
    private val resolver = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))

    override fun onCreate() {
        super.onCreate()

        val sources = YouTubeMediaSourceFactory(this)
        // If a hardware decoder fails or hangs at high resolution (the
        // "1080p freezes, audio continues" report on older phones, #34),
        // retry on another (software) decoder instead of freezing. The flag
        // lives on the renderers factory, not the player builder.
        val renderers = SyncedRenderersFactory(this).apply { setEnableDecoderFallback(true) }
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(sources)
            .setBandwidthMeter(PlaybackBandwidth.get())


            .setTrackSelector(
                DefaultTrackSelector(
                    this,
                    // Upshift after 1 s of headroom; only downshift when the buffer
                    // cannot cover the next 30 s, so a momentary dip on a healthy
                    // buffer never drops quality. 0.85 of the estimate is spendable.
                    AdaptiveTrackSelection.Factory(
                        1_000,
                        30_000,
                        25_000,
                        0.85f,
                    ),
                ).apply {



                    setParameters(
                        buildUponParameters()
                            .setAllowVideoMixedDecoderSupportAdaptiveness(true)
                            .setAllowVideoNonSeamlessAdaptiveness(true)
                            // Don't hand a decoder a rendition it says it
                            // cannot handle (#34/#48).
                            .setExceedRendererCapabilitiesIfNecessary(false),
                    )
                },
            )


            .setLoadControl(
                DefaultLoadControl.Builder()
                    // Start after 1 s, keep a 20-60 s runway and a 10 s rewind buffer.
                    // The old 2.5 s minimum buffer left the ABR no runway: any dip
                    // forced a downshift or a stall. Playback still starts fast
                    // because bufferForPlaybackMs stays small.
                    .setAllocator(androidx.media3.exoplayer.upstream.DefaultAllocator(true, 64 * 1024))
                    .setBufferDurationsMs(20_000, 60_000, 1_000, 2_500)
                    .setTargetBufferBytes(targetBufferBytes())
                    .setBackBuffer(10_000, false)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build(),
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
 true,
            )
            .setHandleAudioBecomingNoisy(true)


            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        player.setVideoFrameMetadataListener { _, releaseTimeNs, _, _ -> AvSync.onFrameReleased(releaseTimeNs) }
        sponsorSkipper = SponsorSkipper(player).also(player::addListener)
        player.addListener(SpeedKeeper(player))
        // AV-sync samples from the previous video (possibly another frame
        // rate) must not pollute the next one's median.
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = AvSync.reset()
        })


        if (AudioOnly.enabled) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
        }

        streamRecoverer = StreamRecoverer(player, sources, resolver).also(player::addListener)
        resumeSaver = ResumeSaver(player).also(player::addListener)
        watchTime = WatchTimeReporter(player).also(player::addListener)
        session = MediaLibrarySession.Builder(this, player, SessionCallback())
            .setSessionActivity(openApp)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /**
     * Three-step buffer byte cap by device memory class (was 24/64 MB binary).
     * Time runway stays 20-60 s and time thresholds keep priority, so a lower
     * byte cap only stops hoarding bytes past the runway. PowerSaver steps the
     * cap down one notch; the load control is built once with the player, so
     * this reads the state at build time.
     */
    private fun targetBufferBytes(): Int {
        val mb = when {
            DeviceMemory.isLowRam -> if (PowerSaver.active) 16 else 24
            DeviceMemory.memoryClassMb <= 320 -> if (PowerSaver.active) 32 else 40
            else -> if (PowerSaver.active) 48 else 64
        }
        return mb * 1024 * 1024
    }

    override fun onTaskRemoved(rootIntent: Intent?) {


        pauseAllPlayersAndStopSelf()
    }

    private var resumeSaver: ResumeSaver? = null
    private var watchTime: WatchTimeReporter? = null

    override fun onDestroy() {
        resumeSaver?.saveNow()
        resumeSaver?.release()
        resumeSaver = null
        watchTime?.release()
        watchTime = null
        sponsorSkipper?.release()
        sponsorSkipper = null
        streamRecoverer?.release()
        streamRecoverer = null
        session?.run {
            player.release()
            release()
        }
        session = null
        resolver.shutdownNow()
        super.onDestroy()
    }

    




    private inner class SessionCallback : MediaLibrarySession.Callback {

        private val videoId = Regex("[A-Za-z0-9_-]{11}")

        private fun isOwnApp(controller: MediaSession.ControllerInfo) =
            controller.uid == android.os.Process.myUid()

        // Own app, system-trusted controllers and Android Auto/Automotive only.
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val allowed = isOwnApp(controller) ||
                controller.isTrusted ||
                session.isAutoCompanionController(controller) ||
                session.isAutomotiveController(controller)
            return if (allowed) super.onConnect(session, controller)
            else MediaSession.ConnectionResult.reject()
        }

        // --- Android Auto / media browsing (#33) ---------------------------
        // Browsable tree: Root -> Watch History / Recent Music -> playable
        // videos. Playable items carry the video id as their mediaId, which
        // onAddMediaItems below already resolves into a stream, so car
        // play/pause/next/previous and steering-wheel controls just work.

        private fun browsable(id: String, title: String) = MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()

        private fun playable(video: VideoItem) = MediaItem.Builder()
            .setMediaId(video.id)
            .setUri(YouTube.watchUrl(video.id))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(video.title)
                    .setArtist(video.channel)
                    .setArtworkUri(video.thumbnail?.let(Uri::parse))
                    .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build(),
            )
            .build()

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = com.google.common.util.concurrent.Futures.immediateFuture(
            LibraryResult.ofItem(browsable("root", "Tubo"), params)
        )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            WatchHistory.load()
            val items: List<MediaItem> = when (parentId) {
                "root" -> listOf(browsable("history", "Watch History"))
                "history" -> WatchHistory.videos.take(50).map(::playable)
                else -> emptyList()
            }
            return com.google.common.util.concurrent.Futures.immediateFuture(
                LibraryResult.ofItemList(com.google.common.collect.ImmutableList.copyOf(items), params)
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (mediaId !in setOf("root", "history") && !videoId.matches(mediaId)) {
                return com.google.common.util.concurrent.Futures.immediateFuture(
                    LibraryResult.ofError(SessionError.ERROR_BAD_VALUE),
                )
            }
            WatchHistory.load()
            val item = when (mediaId) {
                "root", "history" -> browsable(mediaId, "Tubo")
                else -> WatchHistory.videos.firstOrNull { it.id == mediaId }
                    ?.let(::playable)
                    ?: MediaItem.Builder().setMediaId(mediaId).setUri(YouTube.watchUrl(mediaId)).build()
            }
            return com.google.common.util.concurrent.Futures.immediateFuture(LibraryResult.ofItem(item, null))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = resolver.submit<MutableList<MediaItem>> {
            val ownApp = isOwnApp(controller)
            // Cap external batches; the app's own queue is not limited.
            require(ownApp || mediaItems.size <= 50) { "Too many media items" }
            mediaItems.map { item ->
                // Local URIs are accepted from this app only. IPTV stream
                // URLs (http/https, iptv: media id) likewise: an external
                // controller must not inject arbitrary stream URLs.
                val local = if (!ownApp) null else {
                    item.requestMetadata.mediaUri?.takeIf {
                        it.scheme == "file" || it.scheme == "content" ||
                            (item.mediaId.startsWith("iptv:") && (it.scheme == "http" || it.scheme == "https"))
                    } ?: item.mediaMetadata.extras?.getString("local_uri")?.let(Uri::parse)
                        ?.takeIf {
                            it.scheme == "file" || it.scheme == "content" ||
                                (item.mediaId.startsWith("iptv:") && (it.scheme == "http" || it.scheme == "https"))
                        }
                }
                if (local != null) {

                    item.buildUpon()
                        .setUri(local)
                        .setMediaMetadata(
                            item.mediaMetadata.buildUpon()
                                .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
                                .build(),
                        )
                        .build()
                } else {
                    require(videoId.matches(item.mediaId)) { "Invalid media id" }
                    // Extraction here pre-warms StreamCache so the media
                    // source can be built when the queue reaches this item.
                    // It must never fail the add itself: a thrown future
                    // silently drops the item (and every other item in the
                    // same batch, e.g. a restored queue) from the timeline,
                    // which is the intermittent "queued but never plays"
                    // report. Retry once, then still add the item — playback
                    // recovery re-extracts, and a truly unplayable item is
                    // skipped instead of wedging the queue.
                    val info = runCatching { StreamCache.getOrLoad(item.mediaId) }
                        .recoverCatching {
                            StreamCache.invalidate(item.mediaId)
                            StreamCache.getOrLoad(item.mediaId)
                        }
                        .onFailure { Log.w("YTXTube", "queue pre-extract failed for ${item.mediaId}; adding anyway", it) }
                        .getOrNull()
                    item.buildUpon()
                        .setUri(YouTube.watchUrl(item.mediaId))
                        .setMediaMetadata(
                            item.mediaMetadata.buildUpon()
                                .setTitle(item.mediaMetadata.title ?: info?.name)
                                .setArtist(item.mediaMetadata.artist ?: info?.uploaderName)
                                .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
                                .build(),
                        )
                        .build()
                }
            }.toMutableList()
        }
    }
}


object StreamRecovery {

    var recovering by mutableStateOf<String?>(null)
        internal set


    var failed by mutableStateOf<Pair<String, String>?>(null)
        internal set
}








/**
 * Delay before recovery attempt [attempt] (1-based). Decoder errors rebuild
 * immediately; network/HTTP failures back off 0.5 s, 1 s, 2 s (capped 4 s)
 * so a refusing server or dead link is not retried in a tight loop.
 */
internal fun streamRecoveryDelayMs(attempt: Int, decoderError: Boolean): Long {
    if (decoderError || attempt <= 0) return 0L
    return minOf(500L shl (attempt - 1).coerceAtMost(3), 4_000L)
}

@OptIn(UnstableApi::class)
private class StreamRecoverer(
    private val player: ExoPlayer,
    private val sources: MediaSource.Factory,
    private val resolver: java.util.concurrent.Executor,
) : Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var released = false

    fun release() {
        released = true
        main.removeCallbacksAndMessages(null)
    }

    private var lastId: String? = null
    private var lastPositionMs = 0L
    private var attempts = 0

    override fun onPlayerError(error: PlaybackException) {
        if (released) return
        // Recoverable: refused/expired streams, transient network failures, and
        // decoder/renderer failures (#34 — with decoder fallback enabled the
        // rebuilt player retries on a working decoder instead of freezing
        // the picture while the audio carries on).
        // Decoder/renderer codes are 4001-4006; 3001-3004 are parsing
        // errors, which need re-extraction, not a decoder rebuild.
        val isDecoderError = error.errorCode in DECODER_ERRORS
        val recoverable = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
            isDecoderError
        if (!recoverable) {
            // Nothing to recover, but a queued item behind this one must
            // not stay wedged behind an unplayable video.
            skipToNextQueued()
            return
        }
        val item = player.currentMediaItem ?: return

        if (item.localConfiguration?.uri?.scheme == "file" ||
            item.localConfiguration?.uri?.scheme == "content") return
        // IPTV has nothing to re-extract: the playlist URL is the stream.
        // Recovery would fail extraction and skip the channel; leave the
        // error to the player's panel (real message + Retry) instead.
        if (item.mediaId.startsWith("iptv:")) return
        val id = item.mediaId
        val position = player.currentPosition
        if (id != lastId || position >= lastPositionMs + PROGRESS_MS) attempts = 0
        if (attempts >= MAX_ATTEMPTS) {
            Log.w("YTXTube", "stream refused again for $id at ${position / 1000}s; giving up")
            skipToNextQueued()
            return
        }
        attempts++
        lastId = id
        lastPositionMs = position
        Log.i("YTXTube", "playback error ${error.errorCodeName} for $id; re-extracting and resuming at ${position / 1000}s")
        StreamRecovery.failed = null
        StreamRecovery.recovering = id
        // For decoder errors the extracted streams are fine — the rendition /
        // decoder choice was not — so keep the cache and just rebuild.
        if (!isDecoderError) StreamCache.invalidate(id)
        // Back off before re-extracting after network/HTTP failures: an
        // immediate retry against a refusing server or a dead link just
        // burns radio and battery three times in a row. Decoder rebuilds
        // stay immediate — the streams are fine, only the rendition was not.
        main.postDelayed({
            if (released) return@postDelayed
            if (player.currentMediaItem?.mediaId != id || player.playerError == null) {
                if (StreamRecovery.recovering == id) StreamRecovery.recovering = null
                return@postDelayed
            }
            resolver.execute {
                val result = runCatching { StreamCache.getOrLoad(id) }
                main.post {
                    if (released) return@post
                    StreamRecovery.recovering = null

                    if (player.currentMediaItem?.mediaId != id || player.playerError == null) return@post
                    result
                        .onSuccess { resume(item, position, isDecoderError) }
                        .onFailure {
                            Log.w("YTXTube", "re-extracting $id failed", it)
                            StreamRecovery.failed = id to YouTube.friendlyError(it)
                            skipToNextQueued()
                        }
                }
            }
        }, streamRecoveryDelayMs(attempts, isDecoderError))
    }

    



    private var paramsBeforeDowngrade: androidx.media3.common.TrackSelectionParameters? = null
    private var cappedId: String? = null

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val saved = paramsBeforeDowngrade ?: return
        if (mediaItem?.mediaId != cappedId) {
            player.trackSelectionParameters = saved
            paramsBeforeDowngrade = null
            cappedId = null
        }
    }

    /**
     * Advance past an unplayable item when the queue has a next one, so a
     * single failed video cannot leave Play next / Play last items stuck
     * behind it forever. No-op when nothing is queued (the error UI stays).
     */
    private fun skipToNextQueued() {
        val next = player.currentMediaItemIndex + 1
        if (next >= player.mediaItemCount) return
        Log.w("YTXTube", "skipping unplayable ${player.currentMediaItem?.mediaId} for queued item")
        attempts = 0
        lastId = null
        // Preserve the user's play/pause intent: an unplayable item the user
        // had paused must not start the next one playing on its own.
        val wasPlayWhenReady = player.playWhenReady
        player.seekTo(next, 0L)
        player.prepare()
        if (wasPlayWhenReady) player.play()
    }

    private fun resume(item: MediaItem, positionMs: Long, downgrade: Boolean) {
        if (downgrade) {
            // Retry below the rendition the decoder choked on; restored
            // when playback moves to another video.
            if (paramsBeforeDowngrade == null) {
                paramsBeforeDowngrade = player.trackSelectionParameters
            }
            cappedId = item.mediaId
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(854, 480)
                .build()
        }
        val index = player.currentMediaItemIndex
        player.addMediaSource(index + 1, sources.createMediaSource(item))
        player.removeMediaItem(index)
        player.seekTo(index, positionMs)
        player.prepare()
    }

    private companion object {
        const val PROGRESS_MS = 30_000L
        const val MAX_ATTEMPTS = 3
        val DECODER_ERRORS = setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
        )
    }
}









private class SpeedKeeper(private val player: ExoPlayer) : Player.Listener {
    private var videoId: String? = null

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val id = mediaItem?.mediaId?.ifBlank { null } ?: return
        if (id == videoId) return
        videoId = id
        player.setPlaybackSpeed(PlaybackSpeed.forChannel(mediaItem.mediaMetadata.artist?.toString()) ?: PlaybackSpeed.forNewVideo)
    }
}









@OptIn(UnstableApi::class)
private class SponsorSkipper(private val player: ExoPlayer) : Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var released = false

    fun release() {
        released = true
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
    }

    // Written on the main thread, read on the io thread to drop queued work.
    @Volatile private var currentId: String? = null
    // (id, index) the skip messages were last scheduled for, main thread only.
    private var scheduledId: String? = null
    private var scheduledIndex = -1

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (released) return
        val id = mediaItem?.mediaId?.takeIf { it.isNotBlank() } ?: run {
            currentId = null
            return
        }
        currentId = id
        // Disabled means no network fetch at all, not just no skipping.
        if (!SponsorBlock.enabled) return
        // A repeat loop replays the same (id, index) after its messages have
        // already fired, so it must schedule them again.
        val repeat = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        io.execute {
            // Drop a queued fetch that was superseded (or disabled) while it
            // waited behind an earlier one on the single io thread.
            if (released || !SponsorBlock.enabled || currentId != id) return@execute
            val segments = SponsorBlock.fetch(id)
            main.post {
                if (released) return@post
                SponsorBlock.forUi[id] = segments
                // forUi is UI state, not a cache: keep it bounded.
                if (SponsorBlock.forUi.size > 20) {
                    SponsorBlock.forUi.keys.filter { it != id }.take(10)
                        .forEach { SponsorBlock.forUi.remove(it) }
                }

                if (player.currentMediaItem?.mediaId != id) return@post
                val index = player.currentMediaItemIndex
                // A duplicate transition for the same item (queue rebuild,
                // resume) would stack a second set of skip messages.
                if (!repeat && scheduledId == id && scheduledIndex == index) return@post
                if (segments.isNotEmpty()) {
                    scheduledId = id
                    scheduledIndex = index
                }
                segments.forEach { segment ->
                    player.createMessage { _, _ -> skip(id, segment) }
                        .setLooper(Looper.getMainLooper())
                        .setPosition(index, segment.startMs)
                        .send()
                }
            }
        }
    }

    private fun skip(videoId: String, segment: SponsorBlock.Segment) {
        if (released || !SponsorBlock.enabled || segment.action != SponsorBlock.Action.Auto) return
        if (player.currentMediaItem?.mediaId != videoId) return
        if (player.currentPosition > segment.endMs - 500) return
        Log.i("YTXTube", "SponsorBlock: skipping ${segment.category.key} ${segment.startMs}-${segment.endMs} in $videoId")
        ramp(from = 1f, to = 0f, durationMs = 300) {
            if (released) return@ramp
            // User may have moved to another video during the ramp.
            if (player.currentMediaItem?.mediaId != videoId) {
                player.volume = 1f
                return@ramp
            }
            player.seekTo(segment.endMs)
            SponsorBlock.lastSkip = SponsorBlock.Skip(videoId, segment)
            ramp(from = 0f, to = 1f, durationMs = 450) {}
        }
    }

    private fun ramp(from: Float, to: Float, durationMs: Long, then: () -> Unit) {
        val start = android.os.SystemClock.uptimeMillis()
        val step = object : Runnable {
            override fun run() {
                if (released) return
                val t = ((android.os.SystemClock.uptimeMillis() - start).toFloat() / durationMs).coerceIn(0f, 1f)
                player.volume = from + (to - from) * t
                if (t < 1f) main.postDelayed(this, 16) else then()
            }
        }
        main.post(step)
    }
}







@OptIn(UnstableApi::class)
private class YouTubeMediaSourceFactory(context: Context) : MediaSource.Factory {
    private val appContext: Context = context.applicationContext
    private val dataSourceFactory: DataSource.Factory = DefaultDataSource.Factory(
        context,
        OkHttpDataSource.Factory(Net.mediaClient).setUserAgent(Net.MEDIA_USER_AGENT),
    )
    // VOD through the shared MediaCache (stable id+itag keys, LRU cap):
    // re-opening a video replays from disk. Live HLS and local files
    // stay on the plain factory — caching live segments is wasteful
    // and local files need no cache.
    private val cachedDataSourceFactory: DataSource.Factory by lazy {
        MediaCache.dataSourceFactory(context)
    }
    private val fallback = DefaultMediaSourceFactory(dataSourceFactory)

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory =
        apply { fallback.setDrmSessionManagerProvider(provider) }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory =
        apply { fallback.setLoadErrorHandlingPolicy(policy) }

    override fun getSupportedTypes(): IntArray = fallback.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        buildSource(mediaItem)

    private fun buildSource(mediaItem: MediaItem): MediaSource {

        if (mediaItem.localConfiguration?.uri?.scheme == "file" ||
            mediaItem.localConfiguration?.uri?.scheme == "content") {
            return fallback.createMediaSource(mediaItem)
        }
        if (mediaItem.mediaId.startsWith("iptv:")) {
            return iptvSource(mediaItem)
        }
        val info = StreamCache.get(mediaItem.mediaId) ?: return fallback.createMediaSource(mediaItem)
        val isLive = info.streamType == org.schabi.newpipe.extractor.stream.StreamType.LIVE_STREAM
        val hlsUrl = info.hlsUrl?.ifBlank { null }
        // HLS is a live fallback only. A VOD HLS manifest carries just YouTube's default audio
        // track, so using it for normal videos silently ignored both the picked language and the
        // picked quality. VOD goes through the generated DASH/progressive path below.
        if (isLive && !hlsUrl.isNullOrBlank()) {
            // Never log the signed stream URL itself.
            Log.i("YTXTube", "media source ${mediaItem.mediaId}: playing live HLS stream")
            return HlsMediaSource.Factory(dataSourceFactory).createMediaSource(
                MediaItem.Builder()
                    .setUri(hlsUrl)
                    .setMediaId(mediaItem.mediaId)
                    .setMediaMetadata(mediaItem.mediaMetadata)
                    .build(),
            )
        }
        val picked = StreamSelection.pick(info)

        // Nothing separable or muxed was extracted: HLS is still better than a black screen.
        if (picked.video == null && picked.muxed == null && !hlsUrl.isNullOrBlank()) {
            Log.i("YTXTube", "media source ${mediaItem.mediaId}: no progressive streams, falling back to HLS")
            return HlsMediaSource.Factory(dataSourceFactory).createMediaSource(
                MediaItem.Builder()
                    .setUri(hlsUrl)
                    .setMediaId(mediaItem.mediaId)
                    .setMediaMetadata(mediaItem.mediaMetadata)
                    .build(),
            )
        }

        // The Settings quality mode must drive the real playback path (#48):
        // HIGH and SPECIFIC used to be ignored here because only the legacy
        // in-player height was checked, so those users silently got the
        // network-capped adaptive ladder and visibly worse quality.
        val qualityMode = QualityPreference.videoQualityMode
        val useAdaptive = QualityPreference.height == null &&
            (qualityMode == PlaybackQualityMode.AUTO || qualityMode == PlaybackQualityMode.HIGH)
        if (useAdaptive && picked.audio != null) {
            val adaptive = adaptiveVideo(info, mediaItem)
            if (adaptive != null) {
                Log.i("YTXTube", "media source ${mediaItem.mediaId}: adaptive video ($qualityMode) + audio itag ${picked.audio.itag}")
                return MergingMediaSource(true, true, adaptive, source(picked.audio, info.duration, mediaItem))
            }
        }
        Log.i(
            "YTXTube",
            "media source ${mediaItem.mediaId}: " + if (picked.usesSeparate) "video itag ${picked.video?.itag} (${picked.video?.height}p) + audio itag ${picked.audio?.itag}"
            else "combined fallback itag ${picked.muxed?.itag} (${picked.muxed?.height}p); video=${picked.video != null} audio=${picked.audio != null}; " +
                "audio offered: " + info.audioStreams.joinToString { "${it.itag}/${it.format}/${it.deliveryMethod}/url=${it.isUrl}/${it.audioTrackType}" },
        )
        val video = picked.video
        val audio = picked.audio
        return when {
            video != null && audio != null -> MergingMediaSource(
 true,
 true,
                source(video, info.duration, mediaItem),
                source(audio, info.duration, mediaItem),
            )
            picked.muxed != null -> source(picked.muxed, info.duration, mediaItem)


            else -> fallback.createMediaSource(mediaItem)
        }
    }

    




    private fun adaptiveVideo(info: org.schabi.newpipe.extractor.stream.StreamInfo, mediaItem: MediaItem): MediaSource? {
        val durationSec = info.duration.takeIf { it > 0 } ?: return null
        // Build the full ladder and let ExoPlayer's bandwidth meter choose the rung
        // from measured throughput. The ladder used to be capped by the link-layer
        // speed, which on cellular reports far below the real throughput and pinned
        // Auto at 360p/480p. Only the user's own caps bound it now: the 480p
        // mobile-data toggle, otherwise the best tier.
        val maxTier = if (QualityPreference.videoQualityMode == PlaybackQualityMode.HIGH) {
            2160
        } else {
            NetworkSpeed.currentCapHeight()
        }
        val ladder = StreamSelection.autoLadder(info, maxTier)
        val manifests = ladder.mapNotNull { stream ->
            runCatching {
                val xml = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(stream.content, stream.itagItem!!, durationSec)
                DashManifestParser().parse(Uri.parse(stream.content), ByteArrayInputStream(xml.toByteArray()))
            }.getOrNull()
        }
        if (manifests.size < 2) return null
        val representations = runCatching {
            manifests.map { it.getPeriod(0).adaptationSets[0].representations[0] }
        }.getOrNull() ?: return null
        val base = manifests.first()
        val manifest = DashManifest(
            base.availabilityStartTimeMs, base.durationMs, base.minBufferTimeMs, false,
            C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, null, null, null, null,
            listOf(Period("0", 0, listOf(AdaptationSet(0, C.TRACK_TYPE_VIDEO, representations, emptyList(), emptyList(), emptyList())))),
        )
        return DashMediaSource.Factory(cachedDataSourceFactory).createMediaSource(manifest, mediaItem)
    }

    private fun source(stream: Stream, durationSec: Long, mediaItem: MediaItem): MediaSource {
        val url = stream.content
        val itag = stream.itagItem
        if (itag != null && durationSec > 0) {
            val dash = runCatching {
                val xml = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(url, itag, durationSec)
                val manifest = DashManifestParser().parse(Uri.parse(url), ByteArrayInputStream(xml.toByteArray()))
                DashMediaSource.Factory(cachedDataSourceFactory).createMediaSource(manifest, mediaItem)
            }.getOrNull()
            if (dash != null) return dash
        }

        return ProgressiveMediaSource.Factory(cachedDataSourceFactory)
            .createMediaSource(mediaItem.buildUpon().setUri(url).build())
    }

    /**
     * IPTV channel: HLS by default (most playlist URLs carry no usable
     * extension, so type inference would misread them as progressive),
     * DASH for .mpd, progressive for known file extensions. Per-channel
     * #EXTVLCOPT user-agent/referrer ride as default request headers.
     * Live segments are never cached.
     */
    private fun iptvSource(mediaItem: MediaItem): MediaSource {
        val extras = mediaItem.mediaMetadata.extras
        val userAgent = extras?.getString("iptv_ua")?.ifBlank { null }
        val referrer = extras?.getString("iptv_referrer")?.ifBlank { null }
        val factory: DataSource.Factory = if (userAgent == null && referrer == null) {
            dataSourceFactory
        } else {
            val headers = buildMap {
                if (referrer != null) put("Referer", referrer)
            }
            DefaultDataSource.Factory(
                appContext,
                OkHttpDataSource.Factory(Net.mediaClient)
                    .setUserAgent(userAgent ?: Net.MEDIA_USER_AGENT)
                    .setDefaultRequestProperties(headers),
            )
        }
        val path = mediaItem.localConfiguration?.uri?.path.orEmpty().lowercase()
        return when {
            path.endsWith(".mpd") -> DashMediaSource.Factory(factory).createMediaSource(mediaItem)
            path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".webm") ||
                path.endsWith(".mp3") || path.endsWith(".aac") || path.endsWith(".ts") ->
                ProgressiveMediaSource.Factory(factory).createMediaSource(mediaItem)
            else -> HlsMediaSource.Factory(factory).createMediaSource(mediaItem)
        }
    }
}
