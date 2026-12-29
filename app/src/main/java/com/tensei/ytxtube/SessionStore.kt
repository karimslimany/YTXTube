package com.tensei.ytxtube

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** One saved playback session, restored paused after close/crash/update. */
data class SavedSession(
    val current: VideoItem,
    val queue: List<VideoItem>,
    val queueIndex: Int,
    val positionMs: Long,
    val wasPlaying: Boolean,
    val expanded: Boolean,
    val isMusicMode: Boolean,
    val savedAtMs: Long,
)

/**
 * Persists the selected tab plus the current video, upcoming queue,
 * position and playing intent so reopening the app (or recovering from a
 * crash/update) lands back where the viewer left off. Restore is always
 * paused: no surprise autoplay or sound.
 */
object SessionStore {
    private const val PREFS = "session"
    private const val KEY_TAB = "tab"
    private const val KEY_PLAYER = "player"
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun saveTab(tabName: String) {
        prefs?.edit()?.putString(KEY_TAB, tabName)?.apply()
    }

    fun loadTab(): String? = prefs?.getString(KEY_TAB, null)

    fun savePlayer(
        current: VideoItem,
        queue: List<VideoItem>,
        queueIndex: Int,
        positionMs: Long,
        wasPlaying: Boolean,
        expanded: Boolean,
        isMusicMode: Boolean,
    ) {
        runCatching {
            val json = JSONObject()
                .put("current", current.toSessionJson())
                .put("queue", JSONArray().also { arr -> queue.take(100).forEach { arr.put(it.toSessionJson()) } })
                .put("queueIndex", queueIndex)
                .put("positionMs", positionMs.coerceAtLeast(0L))
                .put("wasPlaying", wasPlaying)
                .put("expanded", expanded)
                .put("music", isMusicMode)
                .put("savedAt", System.currentTimeMillis())
            prefs?.edit()?.putString(KEY_PLAYER, json.toString())?.apply()
        }
    }

    fun loadPlayer(): SavedSession? {
        val raw = prefs?.getString(KEY_PLAYER, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val savedAt = json.optLong("savedAt")
            val now = System.currentTimeMillis()
            if (savedAt <= 0 || savedAt > now || now - savedAt > MAX_AGE_MS) return null
            val current = json.optJSONObject("current")?.let(::videoItemFromSessionJson) ?: return null
            val queueArr = json.optJSONArray("queue")
            val queue = if (queueArr == null) emptyList() else
                (0 until queueArr.length()).mapNotNull { i ->
                    queueArr.optJSONObject(i)?.let(::videoItemFromSessionJson)
                }.filter { it.id != current.id }
            SavedSession(
                current = current,
                queue = queue,
                queueIndex = if (queue.isEmpty()) 0 else json.optInt("queueIndex", 0).coerceIn(0, queue.lastIndex),
                positionMs = json.optLong("positionMs", 0L).coerceAtLeast(0L),
                wasPlaying = json.optBoolean("wasPlaying"),
                expanded = json.optBoolean("expanded"),
                isMusicMode = json.optBoolean("music"),
                savedAtMs = savedAt,
            )
        }.getOrNull()
    }

    fun clearPlayer() {
        prefs?.edit()?.remove(KEY_PLAYER)?.apply()
    }
}

internal fun VideoItem.toSessionJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("title", title)
    .put("channel", channel)
    .put("channelUrl", channelUrl ?: "")
    .put("thumb", thumbnail ?: "")
    .put("avatar", avatar ?: "")
    .put("duration", durationSec)
    .put("views", views)
    .put("uploaded", uploaded ?: "")
    .put("localUri", localUri ?: "")
    .put("live", isLive)
    .put("short", isShort)

internal fun videoItemFromSessionJson(json: JSONObject): VideoItem? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return VideoItem(
        id = id,
        title = json.optString("title"),
        channel = json.optString("channel"),
        channelUrl = json.optString("channelUrl").takeIf { it.startsWith("https://") },
        thumbnail = json.optString("thumb").takeIf { it.startsWith("https://") },
        avatar = json.optString("avatar").takeIf { it.startsWith("https://") },
        durationSec = json.optLong("duration"),
        views = json.optLong("views", -1),
        uploaded = json.optString("uploaded").takeIf { it.isNotBlank() && it != "null" },
        localUri = json.optString("localUri").takeIf { it.isNotBlank() && it != "null" },
        isLive = json.optBoolean("live"),
        isShort = json.optBoolean("short"),
    )
}
