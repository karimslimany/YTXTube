package com.tensei.ytxtube

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device playlists (#40): save videos/music to playlists without a
 * Google account. Stored locally; shown in the Library alongside account
 * playlists (ids are prefixed "LP:" so the feed layer can tell them apart).
 */
object LocalPlaylists {
    private const val PREFS = "local_playlists"
    private const val KEY = "playlists"
    const val ID_PREFIX = "LP:"
    private const val MAX_PLAYLISTS = 100
    private const val MAX_VIDEOS_PER_PLAYLIST = 1000

    data class LocalPlaylist(val name: String, val videos: List<VideoItem>)

    private val prefs by lazy {
        YTXTubeApplication.appContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
    }

    var playlists by mutableStateOf<List<LocalPlaylist>>(emptyList())
        private set

    @Volatile
    private var loaded = false

    // JSON serialization of up to 100x1000 items must not run on the
    // caller's (main) thread; snapshots are immutable lists, queued in
    // order on one thread like WatchHistory's persist.
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()

    @Synchronized
    fun load() {
        if (loaded) return
        val raw = runCatching { prefs.getString(KEY, null) }.getOrNull()
        if (raw == null) {
            loaded = true
            return
        }
        val parsed = runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<LocalPlaylist>(array.length())
            for (i in 0 until array.length()) {
                if (out.size >= MAX_PLAYLISTS) break
                val json = array.optJSONObject(i) ?: continue
                val name = json.optString("name").take(60)
                if (name.isBlank() || out.any { it.name == name }) continue
                val vArray = json.optJSONArray("videos")
                val vids = ArrayList<VideoItem>(vArray?.length() ?: 0)
                if (vArray != null) {
                    for (j in 0 until vArray.length()) {
                        if (vids.size >= MAX_VIDEOS_PER_PLAYLIST) break
                        val v = vArray.optJSONObject(j) ?: continue
                        val id = v.optString("id")
                        if (id.isBlank() || vids.any { it.id == id }) continue
                        vids += VideoItem(
                            id = id,
                            title = v.optString("title"),
                            channel = v.optString("channel"),
                            channelUrl = v.optString("channelUrl").takeIf { it.startsWith("https://") },
                            thumbnail = v.optString("thumb").takeIf { it.startsWith("https://") },
                            avatar = null,
                            durationSec = v.optLong("duration"),
                            views = v.optLong("views", -1),
                            uploaded = v.optString("uploaded").takeIf { it.isNotBlank() && it != "null" },
                        )
                    }
                }
                out += LocalPlaylist(name, vids)
            }
            out
        }
        if (parsed.isSuccess) {
            playlists = parsed.getOrThrow()
        } else {
            // Back up the unreadable original, then allow writes: keeping
            // loaded=false forever meant the next create/add persisted an
            // empty list over the stored playlists anyway.
            runCatching { prefs.edit().putString("$KEY.corrupt", raw).apply() }
        }
        loaded = true
    }

    @Synchronized
    fun create(name: String): LocalPlaylist {
        load()
        // At the cap, hand back the newest existing playlist instead of
        // growing without bound; the caller's add() then still saves the
        // video somewhere visible rather than into a phantom playlist.
        if (playlists.size >= MAX_PLAYLISTS) return playlists.last()
        val clean = name.trim().take(60).ifBlank { "Playlist ${playlists.size + 1}" }
        var unique = clean
        var n = 2
        while (playlists.any { it.name == unique }) {
            unique = "$clean ($n)"
            n++
        }
        val created = LocalPlaylist(unique, emptyList())
        playlists = playlists + created
        persist()
        return created
    }

    /** Adds the video; returns true when it was newly added. */
    @Synchronized
    fun add(playlistName: String, video: VideoItem): Boolean {
        load()
        val index = playlists.indexOfFirst { it.name == playlistName }
        if (index < 0) return false
        val current = playlists[index]
        if (current.videos.size >= MAX_VIDEOS_PER_PLAYLIST) return false
        if (current.videos.any { it.id == video.id }) return false
        val updated = current.copy(videos = listOf(video.copy(localUri = null)) + current.videos)
        playlists = playlists.toMutableList().also { it[index] = updated }
        persist()
        return true
    }

    fun videosFor(id: String): List<VideoItem> {
        load()
        val name = id.removePrefix(ID_PREFIX)
        return playlists.firstOrNull { it.name == name }?.videos.orEmpty()
    }

    fun refs(): List<PlaylistRef> {
        load()
        return playlists.map { p ->
            PlaylistRef(
                id = ID_PREFIX + p.name,
                title = p.name,
                thumbnail = p.videos.firstOrNull()?.thumbnail,
                subtitle = "${p.videos.size} videos · On device",
            )
        }
    }

    private fun persist() {
        // Snapshot under the caller's lock; serialize off-thread.
        val snapshot = playlists
        io.execute {
        runCatching {
            val array = JSONArray()
            snapshot.forEach { p ->
                val vArray = JSONArray()
                p.videos.forEach { v ->
                    vArray.put(
                        JSONObject()
                            .put("id", v.id).put("title", v.title).put("channel", v.channel)
                            .put("channelUrl", v.channelUrl ?: "").put("thumb", v.thumbnail ?: "")
                            .put("duration", v.durationSec).put("views", v.views).put("uploaded", v.uploaded ?: "")
                    )
                }
                array.put(JSONObject().put("name", p.name).put("videos", vArray))
            }
            prefs.edit().putString(KEY, array.toString()).apply()
        }
        }
    }
}
