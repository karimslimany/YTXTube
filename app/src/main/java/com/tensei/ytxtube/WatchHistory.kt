package com.tensei.ytxtube

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local watch history (#54).
 *
 * Until now the Library history came only from the signed-in YouTube account
 * (InnerTube FEhistory): signed-out users saw an empty Library no matter what
 * they played, and nothing on the device ever recorded a play. This store
 * records every video/Short actually opened, on-device, account or not. The
 * Library shows it when signed out, and it is also the fallback when the
 * account history comes back empty.
 */
object WatchHistory {
    private const val PREFS = "watch_history"
    private const val KEY = "videos"
    private const val MAX = 200

    private val prefs by lazy {
        YTXTubeApplication.appContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
    }

    // Same AES-256-GCM AndroidKeyStore store as account cookies.
    private val secure by lazy { SecureStore(YTXTubeApplication.appContext, PREFS) }

    var videos by mutableStateOf<List<VideoItem>>(emptyList())
        private set

    @Volatile private var loaded = false
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()

    @Synchronized
    fun load() {
        if (loaded) return
        val stored = runCatching { prefs.getString(KEY, null) }.getOrNull()
        if (stored == null) { loaded = true; return }
        // Legacy plaintext starts with '['; anything else is SecureStore
        // ciphertext. Read legacy first, then persist() rewrites it
        // encrypted below, so no history is lost in migration.
        val legacy = stored.trimStart().startsWith("[")
        val raw = if (legacy) stored else secure.get(KEY)
        if (raw == null) {
            // Ciphertext existed but could not be decrypted: back it up
            // (still ciphertext, capped) before any later persist
            // overwrites it.
            runCatching { prefs.edit().putString("$KEY.corrupt", stored.take(512 * 1024)).apply() }
            loaded = true; return
        }
        val parsed = runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<VideoItem>(array.length())
            for (i in 0 until array.length()) {
                if (out.size >= MAX) break
                val json = array.optJSONObject(i) ?: continue
                val id = json.optString("id")
                if (id.isBlank()) continue
                out += VideoItem(
                    id = id.take(64),
                    title = json.optString("title").take(500),
                    channel = json.optString("channel").take(200),
                    channelUrl = json.optString("channelUrl").take(2048).takeIf { it.isNotBlank() && it != "null" },
                    thumbnail = json.optString("thumb").take(2048).takeIf { it.isNotBlank() && it != "null" },
                    avatar = json.optString("avatar").take(2048).takeIf { it.isNotBlank() && it != "null" },
                    durationSec = json.optLong("duration"),
                    views = json.optLong("views", -1),
                    uploaded = json.optString("uploaded").takeIf { it.isNotBlank() && it != "null" },
                    isLive = json.optBoolean("live"),
                    isShort = json.optBoolean("short"),
                )
            }
            videos = out
        }
        if (parsed.isFailure) {
            // raw is decrypted plaintext history: the backup must stay
            // encrypted too, never a plaintext copy in prefs. Capped so
            // a pathological value cannot bloat prefs forever.
            runCatching { secure.put("$KEY.corrupt", raw.take(512 * 1024)) }
        }
        loaded = true
        if (legacy && videos.isNotEmpty()) persist()
    }

    @Synchronized
    fun record(video: VideoItem) {
        if (video.id.isBlank() || video.id.length != 11) return
        load()
        val fresh = video.copy(localUri = null)
        videos = (listOf(fresh) + videos.filter { it.id != fresh.id }).take(MAX)
        persist()
    }

    /** Shorts get their own Library history row, split from video history. */
    fun recordShort(video: VideoItem) = record(video.copy(isShort = true))

    @Synchronized
    fun clear() {
        load()
        videos = emptyList()
        // Through the same queue as persist(): a queued pre-clear snapshot
        // must not resurrect cleared history after the remove. The
        // .corrupt backup holds the same history (encrypted, or legacy
        // plaintext from older versions), so clearing deletes it too.
        io.execute {
            runCatching { secure.remove(KEY) }
            runCatching { prefs.edit().remove("$KEY.corrupt").apply() }
        }
    }

    private fun persist() {
        // Snapshot under the caller's lock; AES+JSON for up to 200 items
        // runs on a background thread, never the UI thread.
        val snapshot = videos
        io.execute {
        runCatching {
            val array = JSONArray()
            snapshot.forEach { item ->
                array.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("title", item.title)
                        .put("channel", item.channel)
                        .put("channelUrl", item.channelUrl ?: "")
                        .put("thumb", item.thumbnail ?: "")
                        .put("avatar", item.avatar ?: "")
                        .put("duration", item.durationSec)
                        .put("views", item.views)
                        .put("uploaded", item.uploaded ?: "")
                        .put("live", item.isLive)
                        .put("short", item.isShort),
                )
            }
            secure.put(KEY, array.toString())
        }
        }
    }
}
