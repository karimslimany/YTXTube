package com.tensei.ytxtube

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import androidx.media3.common.C
import androidx.media3.common.Player






object ResumeStore {
    private const val MAX_ENTRIES = 500

    private const val EDGE_MS = 10_000L

    /** Sanity cap for a duration (30 days); longer is corrupt state. */
    private const val MAX_DURATION_MS = 30L * 24 * 3600 * 1000

    @Volatile
    private var prefs: SharedPreferences? = null

    val positions = mutableStateMapOf<String, Pair<Long, Long>>()

    fun init(context: Context) {
        val p = context.getSharedPreferences("resume", Context.MODE_PRIVATE).also { prefs = it }
        // Cap and clamp on load, not just on save: restored/imported
        // state may hold far more than MAX_ENTRIES, absurd durations or
        // positions past the end, none of which may reach progress math
        // or grow prefs without bound. Dropped keys are removed so the
        // store shrinks back instead of re-reading junk every launch.
        val dropped = ArrayList<String>()
        p.all.forEach { (id, value) ->
            val parts = (value as? String)?.split(',')
            val pos = parts?.getOrNull(0)?.toLongOrNull()
            val dur = parts?.getOrNull(1)?.toLongOrNull() ?: 0L
            if (id.isBlank() || id.length > 64 || pos == null || pos < 0L ||
                dur <= 0L || dur > MAX_DURATION_MS || positions.size >= MAX_ENTRIES
            ) {
                dropped += id
                return@forEach
            }
            positions[id] = pos.coerceAtMost(dur) to dur
        }
        if (dropped.isNotEmpty()) {
            val edit = p.edit()
            dropped.forEach { edit.remove(it) }
            edit.apply()
        }
    }


    fun startPosition(id: String): Long = positions[id]?.first ?: 0L


    fun progress(id: String): Float? {
        val (pos, dur) = positions[id] ?: return null
        return if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else null
    }

    fun save(id: String, positionMs: Long, durationMs: Long) {
        if (id.isBlank() || id.length > 64 || durationMs <= 0 || durationMs == C.TIME_UNSET) return
        // Removal first: the ended/auto-transition path saves
        // (MAX_VALUE, MAX_VALUE) to clear the entry, which the duration
        // cap below must not swallow.
        if (positionMs < EDGE_MS || positionMs > durationMs - EDGE_MS) {

            if (positions.remove(id) != null) prefs?.edit()?.remove(id)?.apply()
            return
        }
        if (durationMs > MAX_DURATION_MS) return
        positions[id] = positionMs to durationMs
        prefs?.edit()?.putString(id, "$positionMs,$durationMs")?.apply()
        if (positions.size > MAX_ENTRIES) trim()
    }

    private fun trim() {
        val excess = positions.size - MAX_ENTRIES
        if (excess <= 0) return
        val extra = positions.keys.toList().take(excess)
        val edit = prefs?.edit()
        extra.forEach { positions.remove(it); edit?.remove(it) }
        edit?.apply()
    }
}





class ResumeSaver(private val player: Player) : Player.Listener {
    private val handler = Handler(Looper.getMainLooper())
    private var lastId: String? = null
    private var lastDurationMs: Long = 0L
    @Volatile private var released = false

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            saveNow()
            if (player.isPlaying) handler.postDelayed(this, 20_000L)
        }
    }

    fun release() {
        released = true
        handler.removeCallbacks(tick)
    }

    fun saveNow() {
        if (released) return
        val id = player.currentMediaItem?.mediaId ?: return
        lastId = id
        val dur = player.duration
        if (dur > 0L) lastDurationMs = dur
        ResumeStore.save(id, player.currentPosition, dur)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        handler.removeCallbacks(tick)
        if (released) return
        if (isPlaying) handler.postDelayed(tick, 20_000L) else saveNow()
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (released) return
        val oldId = oldPosition.mediaItem?.mediaId
        if (oldId != null && oldId != newPosition.mediaItem?.mediaId) {
            val duration = if (lastId == oldId) lastDurationMs else 0L
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                ResumeStore.save(oldId, Long.MAX_VALUE, Long.MAX_VALUE)
            } else if (duration > 0L) {
                ResumeStore.save(oldId, oldPosition.positionMs, duration)
            }
            lastId = newPosition.mediaItem?.mediaId
            lastDurationMs = 0L
        } else {
            saveNow()
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (released) return
        if (state == Player.STATE_ENDED) {
            player.currentMediaItem?.mediaId?.let { ResumeStore.save(it, Long.MAX_VALUE, Long.MAX_VALUE) }
        }
    }
}
