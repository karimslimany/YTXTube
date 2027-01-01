package com.tensei.ytxtube

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Reports playback to the signed-in YouTube account so watch history is
 * written server-side (#54) — visible on every device, not just in this
 * app's local history.
 *
 * Robustness rules learned from the old implementation silently losing
 * history:
 *  - The tracking session is fetched asynchronously, but pings (especially
 *    the final one on a quick exit) are queued behind that fetch instead of
 *    being dropped while the session is still null.
 *  - A failed session fetch is retried once when the first ping is due.
 *  - Sessions also start from onIsPlayingChanged, covering a player
 *    restored after a service restart and signing in mid-playback.
 *  - The end of a video sends a final "ended" ping immediately.
 *  - Repeat-one loops get a fresh session per cycle.
 */
internal class WatchTimeReporter(private val player: Player) : Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private var videoId: String? = null
    private var sessionFuture: Future<InnerTube.WatchSession?>? = null
    private var startedAt = 0L
    private var retriedSession = false

    private val starts = ArrayList<Double>()
    private val ends = ArrayList<Double>()
    private var stretchFrom: Long? = null
    private var pings = 0
    private val tick = Runnable { onTick() }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val id = mediaItem?.mediaId?.takeIf { VIDEO_ID.matches(it) }
        if (id == videoId && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) return
        finish()
        videoId = id ?: return
        begin()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!Account.signedIn) return
        if (isPlaying) {
            // Covers restore-after-restart and sign-in mid-playback, where no
            // media-item transition fires for the item already playing.
            val id = player.currentMediaItem?.mediaId?.takeIf { VIDEO_ID.matches(it) } ?: return
            if (id != videoId) {
                finish()
                videoId = id
                begin()
            } else if (sessionFuture == null) {
                ensureSession(id)
            }
            if (stretchFrom == null) startStretch()
        } else {
            if (videoId == null) return
            endStretch(player.currentPosition)
            send(state = "paused", final = false)
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState != Player.STATE_ENDED || videoId == null) return
        endStretch(player.currentPosition)
        send(state = "ended", final = true)
        // The next item (or a repeat) starts a fresh session via transition.
        videoId = null
        sessionFuture = null
        starts.clear(); ends.clear()
        pings = 0
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (stretchFrom == null) return
        endStretch(oldPosition.positionMs)
        if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex && player.isPlaying) {
            stretchFrom = newPosition.positionMs
            schedule()
        }
    }

    /** Flush a final ping for the current item, if any. Safe to call twice. */
    fun finish() {
        main.removeCallbacks(tick)
        val id = videoId ?: return
        if (stretchFrom != null && player.currentMediaItem?.mediaId == id) {
            endStretch(player.currentPosition)
        }
        stretchFrom = null
        send(state = "paused", final = true)
        videoId = null
        sessionFuture = null
        starts.clear(); ends.clear()
        pings = 0
    }

    @Volatile private var released = false

    /** Flush final ping and terminate the background executor. */
    fun release() {
        if (released) return
        // finish() first: it queues the final ping on io, and shutdown()
        // still runs already-queued tasks. Flag set after so that final
        // ping is not suppressed; later sends are dropped instead of
        // hitting a shut-down executor.
        finish()
        released = true
        io.shutdown()
    }

    private fun begin() {
        val id = videoId ?: return
        if (!Account.signedIn) return
        startedAt = android.os.SystemClock.elapsedRealtime()
        retriedSession = false
        ensureSession(id)
        if (player.isPlaying && stretchFrom == null) startStretch()
    }

    private fun ensureSession(id: String) {
        if (released || sessionFuture != null || !Account.signedIn) return
        val startSec = player.currentPosition.coerceAtLeast(0L) / 1000.0
        sessionFuture = io.submit<InnerTube.WatchSession?> {
            runCatching { InnerTube.startWatch(id, startSec) }
                .onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "watch session start failed for $id", it) }
                .getOrNull()
        }
    }

    private fun startStretch() {
        stretchFrom = player.currentPosition
        schedule()
    }

    private fun endStretch(atMs: Long) {
        val from = stretchFrom ?: return
        stretchFrom = null
        main.removeCallbacks(tick)
        if (atMs > from + 250) {
            starts += from / 1000.0
            ends += atMs / 1000.0
        }
    }

    private fun schedule() {
        main.removeCallbacks(tick)
        val idx = pings.coerceAtMost(PING_DELAYS_MS.lastIndex)
        main.postDelayed(tick, PING_DELAYS_MS[idx])
    }

    private fun onTick() {
        if (!player.isPlaying || videoId == null) return
        val now = player.currentPosition
        endStretch(now)
        stretchFrom = now
        send(state = "playing", final = false)
        schedule()
    }

    private fun send(state: String, final: Boolean) {
        if (released) return
        val id = videoId ?: return
        if (!Account.signedIn) return
        if (starts.isEmpty() && !final) return
        // A session fetch that already failed gets one retry at ping time.
        val existing = sessionFuture
        if ((existing == null || (existing.isDone && runCatching { existing.get() }.getOrNull() == null)) &&
            !retriedSession
        ) {
            retriedSession = true
            sessionFuture = null
            ensureSession(id)
        }
        val future = sessionFuture ?: return
        pings++
        val position = player.currentPosition.coerceAtLeast(0L) / 1000.0
        val durationSec = (player.duration.takeIf { it > 0 } ?: 0L) / 1000.0
        val elapsed = (android.os.SystemClock.elapsedRealtime() - startedAt) / 1000.0
        val st = starts.toList()
        val et = ends.toList()
        starts.clear(); ends.clear()
        // Queue behind the session fetch: a final ping sent before the
        // session is ready must wait for it, not be dropped (#54).
        io.execute {
            val session = runCatching { future.get() }.getOrNull()
            if (session == null) {
                if (BuildConfig.DEBUG) Log.w(TAG, "no watch session for $id; history ping skipped")
                return@execute
            }
            runCatching { InnerTube.pingWatchtime(session, position, st, et, state, elapsed, final, durationSec) }
                .onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "watchtime ping failed for $id", it) }
        }
    }

    private companion object {
        const val TAG = "TuboHistory"
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        // First ping early (5s) so even a short watch is recorded online.
        val PING_DELAYS_MS = longArrayOf(5_000, 10_000, 15_000, 40_000)
    }
}
