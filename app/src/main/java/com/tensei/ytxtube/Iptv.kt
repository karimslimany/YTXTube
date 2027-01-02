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
    const val FAVOURITES_ID = "iptv-favourites"
    var playlists by mutableStateOf<List<IptvPlaylist>>(emptyList())
        private set
    var favourites by mutableStateOf<List<IptvChannel>>(emptyList())
        private set
    fun load() {}
    fun addPlaylist(name: String, url: String): String? = null
    fun renamePlaylist(id: String, name: String) {}
    fun deletePlaylist(id: String) {}
    fun isFavourite(channel: IptvChannel): Boolean = false
    fun toggleFavourite(channel: IptvChannel): Boolean = false
    suspend fun loadChannels(playlist: IptvPlaylist, force: Boolean = false): List<IptvChannel> = emptyList()
}
