package com.tensei.ytxtube

// YTX Music (tab, screens, feeds) was removed on 2027-01-02 at the
// user's request. Only this heuristic remains: autoplay-next and the
// liked-videos filter use it to prefer song-like related videos.

fun isMusicTrack(video: VideoItem): Boolean {
    val t = video.title.lowercase()
    val ch = video.channel.lowercase()
    return t.contains("music") || t.contains("song") || t.contains("audio") ||
        t.contains("official") || t.contains("lyrics") || t.contains("feat") ||
        t.contains("ft.") || t.contains("remix") || t.contains("album") ||
        t.contains("track") || ch.contains("vevo") || ch.contains("records") ||
        ch.contains("music") || ch.contains("topic") || video.durationSec in 60..720
}
