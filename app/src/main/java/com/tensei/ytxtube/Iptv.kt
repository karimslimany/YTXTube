package com.tensei.ytxtube

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * IPTV section (user request 2027-01-02, replacing the removed YTX Music):
 * user-supplied M3U playlists played as live streams, mpvRx-style.
 * Playlists and favourite channels persist locally; parsed channel lists
 * are cached on disk per playlist with ETag revalidation so a ~10k-channel
 * index does not re-download on every open.
 */

data class IptvPlaylist(val id: String, val name: String, val url: String)

data class IptvChannel(
    val name: String,
    val url: String,
    val logo: String? = null,
    /** Primary group (first `;` segment of group-title), for chips. */
    val group: String = "",
    /** All group segments; filtering matches any of them. */
    val groups: List<String> = emptyList(),
    val tvgId: String? = null,
    val userAgent: String? = null,
    val referrer: String? = null,
) {
    val host: String get() = iptvHost(url)
}

fun iptvHost(url: String): String =
    url.substringAfter("://", url).substringBefore('/').substringBefore('?')

/** True for a playlist/stream URL the app will fetch or play. */
fun iptvUrlValid(url: String): Boolean {
    val u = url.trim()
    if (!u.startsWith("http://") && !u.startsWith("https://")) return false
    return iptvHost(u).contains('.') || iptvHost(u).substringBefore(':') == "localhost"
}

private val IPTV_ATTR = Regex("""([\w-]+)="([^"]*)"""")

/**
 * Parse an M3U playlist. Handles #EXTINF attributes (tvg-id, tvg-logo,
 * group-title), #EXTGRP, and #EXTVLCOPT http-user-agent / http-referrer
 * (passed to the player as request headers). Malformed entries, non-http(s)
 * URLs and duplicate stream URLs are skipped; a bare URL line without a
 * preceding #EXTINF still becomes a channel named after its host.
 */
fun parseM3u(text: String, maxChannels: Int = 30_000): List<IptvChannel> {
    val out = ArrayList<IptvChannel>()
    val seenUrls = HashSet<String>()
    var pendingName: String? = null
    var pendingLogo: String? = null
    var pendingGroup: String? = null
    var pendingTvgId: String? = null
    var pendingUa: String? = null
    var pendingReferrer: String? = null
    var extGrp: String? = null

    fun resetPending() {
        pendingName = null; pendingLogo = null; pendingGroup = null
        pendingTvgId = null; pendingUa = null; pendingReferrer = null
    }

    for (rawLine in text.lineSequence()) {
        if (out.size >= maxChannels) break
        val line = rawLine.trim().trimStart('﻿')
        if (line.isEmpty()) continue
        when {
            line.startsWith("#EXTINF", ignoreCase = true) -> {
                resetPending()
                // The display name follows the first comma outside quotes.
                var inQuotes = false
                var comma = -1
                for (i in line.indices) {
                    when (line[i]) {
                        '"' -> inQuotes = !inQuotes
                        ',' -> if (!inQuotes) { comma = i; break }
                    }
                }
                val head = if (comma >= 0) line.substring(0, comma) else line
                pendingName = if (comma >= 0) line.substring(comma + 1).trim() else null
                for (m in IPTV_ATTR.findAll(head)) {
                    val value = m.groupValues[2].trim()
                    when (m.groupValues[1].lowercase()) {
                        "tvg-id" -> pendingTvgId = value.ifBlank { null }
                        "tvg-logo" -> pendingLogo = value.ifBlank { null }
                        "group-title" -> pendingGroup = value.ifBlank { null }
                    }
                }
            }
            line.startsWith("#EXTGRP:", ignoreCase = true) ->
                extGrp = line.substringAfter(':').trim().ifBlank { null }
            line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                val opt = line.substringAfter(':')
                val key = opt.substringBefore('=').trim().lowercase()
                val value = opt.substringAfter('=', "").trim().ifBlank { null }
                when (key) {
                    "http-user-agent" -> pendingUa = value
                    "http-referrer", "http-referer" -> pendingReferrer = value
                }
            }
            line.startsWith("#") -> Unit // #EXTM3U and anything else: ignore
            else -> {
                val url = line
                if (!iptvUrlValid(url) || !seenUrls.add(url)) {
                    resetPending()
                    continue
                }
                val groupRaw = pendingGroup ?: extGrp ?: ""
                val groups = groupRaw.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                out += IptvChannel(
                    name = pendingName?.ifBlank { null } ?: iptvHost(url),
                    url = url,
                    logo = pendingLogo,
                    group = groups.firstOrNull() ?: "",
                    groups = groups,
                    tvgId = pendingTvgId,
                    userAgent = pendingUa,
                    referrer = pendingReferrer,
                )
                resetPending()
            }
        }
    }
    return out
}

/** Distinct groups in first-appearance order, for filter chips. */
fun iptvGroups(channels: List<IptvChannel>): List<String> {
    val seen = LinkedHashSet<String>()
    for (c in channels) seen.addAll(c.groups)
    return seen.toList()
}

/** Search + group filter + optional A-Z sort. Pure, unit-tested. */
fun iptvFilter(
    channels: List<IptvChannel>,
    query: String,
    group: String?,
    sortAz: Boolean,
): List<IptvChannel> {
    val q = query.trim().lowercase()
    val filtered = channels.filter { c ->
        (group == null || group in c.groups) &&
            (q.isEmpty() || c.name.lowercase().contains(q) || c.group.lowercase().contains(q))
    }
    return if (sortAz) filtered.sortedBy { it.name.lowercase() } else filtered
}

/** Stable player id for a channel (never an 11-char YouTube id). */
fun iptvChannelId(channel: IptvChannel): String {
    var hash = -3750763034362895579L // FNV-1a 64 offset basis
    for (ch in channel.url + "|" + channel.name) {
        hash = hash xor ch.code.toLong()
        hash *= 1099511628211L
    }
    return "iptv:" + java.lang.Long.toHexString(hash)
}

fun IptvChannel.toVideoItem(): VideoItem = VideoItem(
    id = iptvChannelId(this),
    title = name,
    channel = group.ifBlank { host },
    channelUrl = null,
    thumbnail = logo,
    avatar = null,
    durationSec = 0,
    views = -1,
    uploaded = "Live",
    localUri = url,
    isLive = true,
    iptvUserAgent = userAgent,
    iptvReferrer = referrer,
)

object IptvStore {
    private const val PREFS = "iptv"
    private const val KEY_PLAYLISTS = "playlists"
    private const val KEY_FAVOURITES = "favourites"
    private const val KEY_SEEDED = "seeded"
    private const val MAX_PLAYLISTS = 100
    private const val MAX_FAVOURITES = 2000
    private const val MAX_PLAYLIST_BYTES = 32L * 1024 * 1024

    const val DEFAULT_PLAYLIST_NAME = "Index"
    const val DEFAULT_PLAYLIST_URL = "https://iptv-org.github.io/iptv/index.m3u"
    const val FAVOURITES_ID = "iptv-favourites"

    private val prefs by lazy {
        YTXTubeApplication.appContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
    }

    var playlists by mutableStateOf<List<IptvPlaylist>>(emptyList())
        private set
    var favourites by mutableStateOf<List<IptvChannel>>(emptyList())
        private set

    @Volatile
    private var loaded = false
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()

    @Synchronized
    fun load() {
        if (loaded) return
        playlists = readPlaylists()
        favourites = readFavourites()
        if (playlists.isEmpty() && !prefs.getBoolean(KEY_SEEDED, false)) {
            // The example the user asked for, seeded once and deletable;
            // the seeded flag keeps a deletion deleted.
            playlists = listOf(
                IptvPlaylist(id = "iptv-org-index", name = DEFAULT_PLAYLIST_NAME, url = DEFAULT_PLAYLIST_URL),
            )
            prefs.edit().putBoolean(KEY_SEEDED, true).apply()
            persistPlaylists()
        }
        loaded = true
    }

    private fun readPlaylists(): List<IptvPlaylist> {
        val raw = runCatching { prefs.getString(KEY_PLAYLISTS, null) }.getOrNull() ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<IptvPlaylist>()
            for (i in 0 until array.length()) {
                if (out.size >= MAX_PLAYLISTS) break
                val json = array.optJSONObject(i) ?: continue
                val url = json.optString("url")
                if (!iptvUrlValid(url) || out.any { it.url == url }) continue
                out += IptvPlaylist(
                    id = json.optString("id").ifBlank { "pl-${url.hashCode()}" },
                    name = json.optString("name").ifBlank { iptvHost(url) }.take(80),
                    url = url,
                )
            }
            out
        }.getOrElse {
            runCatching { prefs.edit().putString("$KEY_PLAYLISTS.corrupt", raw).apply() }
            emptyList()
        }
    }

    private fun readFavourites(): List<IptvChannel> {
        val raw = runCatching { prefs.getString(KEY_FAVOURITES, null) }.getOrNull() ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<IptvChannel>()
            for (i in 0 until array.length()) {
                if (out.size >= MAX_FAVOURITES) break
                val json = array.optJSONObject(i) ?: continue
                val url = json.optString("url")
                if (!iptvUrlValid(url) || out.any { it.url == url }) continue
                val groups = json.optString("groups").split(';').map { it.trim() }.filter { it.isNotEmpty() }
                out += IptvChannel(
                    name = json.optString("name").ifBlank { iptvHost(url) },
                    url = url,
                    logo = json.optString("logo").ifBlank { null },
                    group = groups.firstOrNull() ?: "",
                    groups = groups,
                    tvgId = json.optString("tvgId").ifBlank { null },
                    userAgent = json.optString("ua").ifBlank { null },
                    referrer = json.optString("referrer").ifBlank { null },
                )
            }
            out
        }.getOrElse {
            runCatching { prefs.edit().putString("$KEY_FAVOURITES.corrupt", raw).apply() }
            emptyList()
        }
    }

    /** Adds a playlist; returns an error message, or null on success. */
    @Synchronized
    fun addPlaylist(name: String, url: String): String? {
        load()
        val cleanUrl = url.trim()
        if (!iptvUrlValid(cleanUrl)) return "Enter a valid http(s) playlist URL."
        if (playlists.any { it.url == cleanUrl }) return "This playlist is already added."
        if (playlists.size >= MAX_PLAYLISTS) return "Too many playlists."
        val cleanName = name.trim().take(80).ifBlank { iptvHost(cleanUrl) }
        playlists = playlists + IptvPlaylist(
            id = "pl-${System.currentTimeMillis()}-${cleanUrl.hashCode()}",
            name = cleanName,
            url = cleanUrl,
        )
        persistPlaylists()
        return null
    }

    @Synchronized
    fun renamePlaylist(id: String, name: String) {
        load()
        val clean = name.trim().take(80)
        if (clean.isBlank()) return
        playlists = playlists.map { if (it.id == id) it.copy(name = clean) else it }
        persistPlaylists()
    }

    @Synchronized
    fun deletePlaylist(id: String) {
        load()
        playlists = playlists.filter { it.id != id }
        persistPlaylists()
        io.execute { runCatching { cacheFile(id).delete(); metaFile(id).delete() } }
    }

    fun isFavourite(channel: IptvChannel): Boolean = favourites.any { it.url == channel.url }

    /** Toggles favourite; returns true when now favourited. */
    @Synchronized
    fun toggleFavourite(channel: IptvChannel): Boolean {
        load()
        val exists = favourites.any { it.url == channel.url }
        favourites = if (exists) {
            favourites.filter { it.url != channel.url }
        } else {
            if (favourites.size >= MAX_FAVOURITES) return false
            favourites + channel
        }
        persistFavourites()
        return !exists
    }

    private fun persistPlaylists() {
        val snapshot = playlists
        io.execute {
            runCatching {
                val array = JSONArray()
                snapshot.forEach { p ->
                    array.put(JSONObject().put("id", p.id).put("name", p.name).put("url", p.url))
                }
                prefs.edit().putString(KEY_PLAYLISTS, array.toString()).apply()
            }
        }
    }

    private fun persistFavourites() {
        val snapshot = favourites
        io.execute {
            runCatching {
                val array = JSONArray()
                snapshot.forEach { c ->
                    array.put(
                        JSONObject()
                            .put("name", c.name).put("url", c.url).put("logo", c.logo ?: "")
                            .put("groups", c.groups.joinToString(";")).put("tvgId", c.tvgId ?: "")
                            .put("ua", c.userAgent ?: "").put("referrer", c.referrer ?: ""),
                    )
                }
                prefs.edit().putString(KEY_FAVOURITES, array.toString()).apply()
            }
        }
    }

    private fun cacheDir(): File =
        File(YTXTubeApplication.appContext.cacheDir, "iptv").apply { mkdirs() }

    private fun cacheFile(playlistId: String): File =
        File(cacheDir(), playlistId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".m3u")

    private fun metaFile(playlistId: String): File =
        File(cacheDir(), playlistId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".meta")

    /**
     * Channels for [playlist]: disk cache first (parsed off the main
     * thread), refreshed over the network when [force] or when there is
     * no cache. Refresh sends If-None-Match; a 304 reuses the cache.
     * Throws with a readable message when neither cache nor network works.
     */
    suspend fun loadChannels(playlist: IptvPlaylist, force: Boolean = false): List<IptvChannel> =
        withContext(Dispatchers.IO) {
            val cache = cacheFile(playlist.id)
            if (!force && cache.isFile && cache.length() > 0) {
                val cached = runCatching { parseM3u(cache.readText()) }.getOrNull()
                if (!cached.isNullOrEmpty()) return@withContext cached
            }
            try {
                val meta = runCatching { metaFile(playlist.id).readText() }.getOrNull()
                val request = Request.Builder()
                    .url(playlist.url)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) YTXTube")
                    .apply { if (!meta.isNullOrBlank() && cache.isFile) header("If-None-Match", meta) }
                    .build()
                Net.client.newCall(request).execute().use { response ->
                    if (response.code == 304 && cache.isFile) {
                        return@withContext parseM3u(cache.readText())
                    }
                    if (!response.isSuccessful) {
                        throw java.io.IOException("Playlist server returned HTTP ${response.code}.")
                    }
                    val body = response.body ?: throw java.io.IOException("Playlist was empty.")
                    if (body.contentLength() > MAX_PLAYLIST_BYTES) {
                        throw java.io.IOException("Playlist is too large.")
                    }
                    val bytes = body.bytes()
                    if (bytes.size > MAX_PLAYLIST_BYTES) throw java.io.IOException("Playlist is too large.")
                    val text = String(bytes, Charsets.UTF_8)
                    val channels = parseM3u(text)
                    if (channels.isEmpty()) {
                        throw java.io.IOException("No channels found — is this an M3U playlist?")
                    }
                    runCatching {
                        val tmp = File(cacheDir(), cache.name + ".tmp")
                        tmp.writeText(text)
                        if (!tmp.renameTo(cache)) { cache.writeText(text); tmp.delete() }
                        response.header("ETag")?.let { metaFile(playlist.id).writeText(it) }
                    }
                    channels
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Network failed but a cache exists: stale channels beat none.
                if (cache.isFile && cache.length() > 0) {
                    val cached = runCatching { parseM3u(cache.readText()) }.getOrNull()
                    if (!cached.isNullOrEmpty()) return@withContext cached
                }
                throw java.io.IOException(e.message ?: "Couldn't load this playlist.", e)
            }
        }
}
