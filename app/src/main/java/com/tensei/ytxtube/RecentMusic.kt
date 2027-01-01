package com.tensei.ytxtube

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject





object RecentMusic {
    private const val PREFS = "recent_music"
    private const val KEY = "tracks"
    private const val MAX = 30

    private val prefs by lazy {
        YTXTubeApplication.appContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
    }

    var items by mutableStateOf<List<VideoItem>>(emptyList())
        private set

    @Volatile
    private var loaded = false

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        val raw = runCatching { prefs.getString(KEY, null) }.getOrNull() ?: return
        val parsed = runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<VideoItem>(array.length())
            for (i in 0 until array.length()) {
                if (out.size >= MAX) break
                val json = array.optJSONObject(i) ?: continue
                val id = json.optString("id")
                if (id.length != 11 || out.any { it.id == id }) continue
                out += VideoItem(
                    id = id,
                    title = json.optString("title"),
                    channel = json.optString("channel"),
                    channelUrl = null,
                    thumbnail = json.optString("thumb")
                        .takeIf { it.startsWith("https://") },
                    avatar = null,
                    durationSec = json.optLong("duration"),
                    views = -1,
                    uploaded = "YouTube Music",
                )
            }
            items = out
        }
        if (parsed.isFailure) {
            // Preserve the unreadable original before record() overwrites it.
            runCatching { prefs.edit().putString("$KEY.corrupt", raw).apply() }
        }
    }

    @Synchronized
    fun record(video: VideoItem) {
        if (video.id.isBlank() || video.id.length != 11) return
        load()
        val fresh = video.copy(localUri = null)
        items = (listOf(fresh) + items.filter { it.id != fresh.id }).take(MAX)
        runCatching {
            val array = JSONArray()
            items.forEach { item ->
                array.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("title", item.title)
                        .put("channel", item.channel)
                        .put("thumb", item.thumbnail?.takeIf { it.startsWith("https://") } ?: "")
                        .put("duration", item.durationSec),
                )
            }
            prefs.edit().putString(KEY, array.toString()).apply()
        }
    }
}
