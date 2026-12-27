package com.tensei.ytxtube

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** "Not interested" videos and hidden channels, kept on-device. */
object HiddenStore {
    private var prefs: SharedPreferences? = null
    var version by mutableStateOf(0)
        private set
    private val videos = HashSet<String>()
    private val channels = HashSet<String>()

    fun init(context: Context) {
        val p = context.getSharedPreferences("hidden", Context.MODE_PRIVATE).also { prefs = it }
        videos += p.getStringSet("videos", emptySet()).orEmpty()
        channels += p.getStringSet("channels", emptySet()).orEmpty()
    }

    fun isHidden(video: VideoItem): Boolean =
        video.id in videos || video.channel.lowercase() in channels

    fun hideVideo(id: String) {
        videos += id
        prefs?.edit()?.putStringSet("videos", videos)?.apply()
        version++
    }

    fun hideChannel(channel: String) {
        if (channel.isBlank()) return
        channels += channel.lowercase()
        prefs?.edit()?.putStringSet("channels", channels)?.apply()
        version++
    }
}
