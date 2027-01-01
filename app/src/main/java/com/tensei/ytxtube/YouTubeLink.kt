package com.tensei.ytxtube

import android.content.Intent

internal data class YouTubeLinkTarget(
    val videoId: String = "",
    val isShort: Boolean = false,
    val playlistId: String? = null,
    val channelUrl: String? = null,
)

// The (?![\w-]) boundary stops a 12+ char id from matching its first 11
// chars and silently opening a different video.
internal val YouTubeUrlRegex = Regex(
    """(?i)\b(?:https?://|vnd\.youtube:(?://)?)?(?:(?:www\.|m\.|music\.)?youtube\.com/(?:watch\?(?:.*&)?v=|shorts/|live/|embed/|v/)|youtu\.be/)([\w-]{11})(?![\w-])""",
)
internal val VideoIdRegex = Regex("""^[\w-]{11}$""")

// Bare protocol forms: vnd.youtube:<id> and vnd.youtube://<id>
// (the //www.youtube.com/watch?v=<id> form is covered by YouTubeUrlRegex).
private val VndYouTubeRegex = Regex(
    """(?i)\bvnd\.youtube:(?://)?(?:shorts/)?([\w-]{11})(?![\w-])""",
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
    val match = YouTubeUrlRegex.find(text)
    if (match != null) {
        val videoId = match.groupValues[1]
        val isShort = match.value.contains("/shorts/", ignoreCase = true)
        return YouTubeLinkTarget(videoId, isShort)
    }
    VndYouTubeRegex.find(text)?.let { vnd ->
        val isShort = vnd.value.contains("shorts/", ignoreCase = true)
        return YouTubeLinkTarget(vnd.groupValues[1], isShort)
    }
    if (text.matches(VideoIdRegex)) {
        return YouTubeLinkTarget(text, false)
    }
    // Playlist / channel / handle links (YouTube and YouTube Music).
    Regex("""(?i)(?:youtube\.com|music\.youtube\.com)/playlist\?(?:.*&)?list=([\w-]+)""")
        .find(text)?.let { return YouTubeLinkTarget(playlistId = it.groupValues[1]) }
    Regex("""(?i)(?:youtube\.com|music\.youtube\.com)/(channel/UC[\w-]+|@[\w.\-]+|user/[\w.\-]+|c/[\w.\-]+)""")
        .find(text)?.let { return YouTubeLinkTarget(channelUrl = "https://www.youtube.com/" + it.groupValues[1]) }
    return null
}
