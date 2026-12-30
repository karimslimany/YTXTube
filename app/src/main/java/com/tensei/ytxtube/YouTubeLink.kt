package com.tensei.ytxtube

import android.content.Intent

internal data class YouTubeLinkTarget(
    val videoId: String = "",
    val isShort: Boolean = false,
    val playlistId: String? = null,
    val channelUrl: String? = null,
)

internal fun parseIncomingIntent(intent: Intent?): YouTubeLinkTarget? {
    if (intent == null) return null
    val raw = when (intent.action) {
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
        Intent.ACTION_VIEW -> intent.dataString
        else -> intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT)
    } ?: return null
    return parseYouTubeLink(raw)
}

internal fun parseYouTubeLink(text: String): YouTubeLinkTarget? {
    if (text.isBlank()) return null
    val urlRegex = MainActivity.YOUTUBE_URL_REGEX
    val match = urlRegex.find(text)
    if (match != null) {
        val videoId = match.groupValues[1]
        val isShort = match.value.contains("/shorts/", ignoreCase = true)
        return YouTubeLinkTarget(videoId, isShort)
    }
    if (text.matches(MainActivity.VIDEO_ID_REGEX)) {
        return YouTubeLinkTarget(text, false)
    }
    // Playlist / channel / handle links (YouTube and YouTube Music).
    Regex("""(?i)(?:youtube\.com|music\.youtube\.com)/playlist\?(?:.*&)?list=([\w-]+)""")
        .find(text)?.let { return YouTubeLinkTarget(playlistId = it.groupValues[1]) }
    Regex("""(?i)(?:youtube\.com|music\.youtube\.com)/(channel/UC[\w-]+|@[\w.\-]+|user/[\w.\-]+|c/[\w.\-]+)""")
        .find(text)?.let { return YouTubeLinkTarget(channelUrl = "https://www.youtube.com/" + it.groupValues[1]) }
    return null
}
