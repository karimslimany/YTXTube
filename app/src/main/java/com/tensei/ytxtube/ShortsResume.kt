package com.tensei.ytxtube

import android.content.Context

/**
 * Resume a Short from where it stopped (user request 2027-01-01):
 * swiping away and back, or reopening the same Short later, continues
 * from the saved position instead of restarting at 0.
 *
 * Bounded LRU store (200 entries, position + timestamp) persisted in
 * SharedPreferences. A position near the end (within 1s of duration
 * or past 95%) is treated as finished and cleared, so a completed
 * Short restarts. Live streams never resume. Looping while staying
 * on the same Short is untouched — this only applies on (re)entry.
 */
object ShortsResume {
    private const val PREFS_NAME = "shorts_resume_prefs"
    private const val KEY_ENTRIES = "entries"
    internal const val MAX_ENTRIES = 200
    private const val MIN_RESUME_MS = 1_000L
    private const val END_MARGIN_MS = 1_000L

    /** id -> (positionMs, savedAtMs), insertion-ordered for LRU. */
    private val entries = LinkedHashMap<String, Pair<Long, Long>>()
    private var initialized = false
    private var lastPersistAt = 0L

    /**
     * The position to resume from, or null to start at 0 / clear.
     * Pure so the decision is unit-testable.
     */
    internal fun resumeDecision(positionMs: Long, durationMs: Long, isLive: Boolean): Long? {
        if (isLive) return null
        if (positionMs < MIN_RESUME_MS) return null
        if (durationMs > 0) {
            if (positionMs >= durationMs - END_MARGIN_MS) return null
            if (positionMs * 100 >= durationMs * 95) return null
        }
        return positionMs
    }

    /** Encode entries as "id:pos:at,id:pos:at" (ids contain no , or :). */
    internal fun encode(map: Map<String, Pair<Long, Long>>): String =
        map.entries.joinToString(",") { (id, v) -> "$id:${v.first}:${v.second}" }

    internal fun decode(raw: String): LinkedHashMap<String, Pair<Long, Long>> {
        val out = LinkedHashMap<String, Pair<Long, Long>>()
        if (raw.isBlank()) return out
        for (part in raw.split(",")) {
            val fields = part.split(":")
            if (fields.size != 3) continue
            val pos = fields[1].toLongOrNull() ?: continue
            val at = fields[2].toLongOrNull() ?: continue
            if (fields[0].isBlank() || pos <= 0) continue
            out.remove(fields[0])
            out[fields[0]] = pos to at
        }
        trim(out)
        return out
    }

    internal fun trim(map: LinkedHashMap<String, Pair<Long, Long>>) {
        while (map.size > MAX_ENTRIES) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
    }

    private fun init(context: Context) {
        if (initialized) return
        initialized = true
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            synchronized(entries) {
                entries.putAll(decode(prefs.getString(KEY_ENTRIES, "") ?: ""))
            }
        }
    }

    private fun persist(context: Context, force: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastPersistAt < 2_000L) return
        lastPersistAt = now
        val snapshot = synchronized(entries) { encode(entries) }
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_ENTRIES, snapshot).apply()
        }
    }

    /** Save (or clear, when finished/live/too early) a Short's position. */
    fun save(
        context: Context,
        videoId: String,
        positionMs: Long,
        durationMs: Long,
        isLive: Boolean,
        force: Boolean = false,
    ) {
        if (videoId.isBlank()) return
        init(context)
        val resume = resumeDecision(positionMs, durationMs, isLive)
        synchronized(entries) {
            entries.remove(videoId)
            if (resume != null) {
                entries[videoId] = resume to System.currentTimeMillis()
                trim(entries)
            }
        }
        // Clearing (finished/live/too early) always persists at once:
        // a throttled write lost to process death would resurrect a
        // finished Short's near-end position on the next launch.
        persist(context, force || resume == null)
    }

    /**
     * Saved resume position for a Short, or null to start at 0.
     * The stored value is re-checked against [resumeDecision] with
     * the duration/live state known now: at save time the duration
     * may have been unknown (0), so a near-end position could slip
     * in, and a stale entry must not resume a live stream. An entry
     * the decision now rejects is cleared (and persisted) here.
     */
    fun positionFor(
        context: Context,
        videoId: String,
        durationMs: Long = 0L,
        isLive: Boolean = false,
    ): Long? {
        if (videoId.isBlank()) return null
        init(context)
        val stored = synchronized(entries) { entries[videoId]?.first } ?: return null
        val decision = resumeDecision(stored, durationMs, isLive)
        if (decision == null) {
            synchronized(entries) { entries.remove(videoId) }
            persist(context, force = true)
        }
        return decision
    }
}

/**
 * Seek target when rebuilding a Short after a playback error: resume at
 * the pre-error position, unless it is unknown/negative or so close to
 * the end that resuming there would instantly end (or loop) — then 0.
 * Lives here (pure file) so unit tests don't initialise ShortsScreenKt,
 * whose top-level Brush scrims touch Android graphics stubs.
 */
internal fun shortsRecoverySeekMs(positionMs: Long, durationMs: Long): Long = when {
    positionMs <= 0L -> 0L
    durationMs > 0L && positionMs >= durationMs - 1_000L -> 0L
    else -> positionMs
}

