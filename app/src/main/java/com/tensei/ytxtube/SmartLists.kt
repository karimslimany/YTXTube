package com.tensei.ytxtube

/**
 * Local smart lists for the Library, derived from data the app already
 * has: on-device/account history, resume positions, and the loaded
 * home/subscriptions feeds. No new persistence and no extra requests
 * beyond refreshing those feeds when the Library opens.
 */
data class SmartListsData(
    val continueWatching: List<VideoItem>,
    val unwatched: List<VideoItem>,
    val shortVideos: List<VideoItem>,
    val favoriteChannels: List<ChannelRef>,
) {
    val isEmpty: Boolean
        get() = continueWatching.isEmpty() && unwatched.isEmpty() &&
            shortVideos.isEmpty() && favoriteChannels.isEmpty()
}

object SmartLists {
    /** "Short videos" means up to ten minutes, excluding Shorts themselves. */
    private const val SHORT_MAX_SEC = 600L
    private const val MAX_ITEMS = 30
    private const val MAX_CHANNELS = 12

    fun build(
        pool: List<VideoItem>,
        history: List<VideoItem>,
        channels: List<ChannelRef>,
    ): SmartListsData {
        val visible = pool.filterNot(HiddenStore::isHidden)
        val watchedIds = history.mapTo(HashSet()) { it.id } + ResumeStore.positions.keys

        val continueWatching = history
            .filter { !it.looksShort() && ResumeStore.progress(it.id) != null }
            .take(MAX_ITEMS)

        val unwatched = visible
            .filter { it.id !in watchedIds && !it.isLive && !it.looksShort() }
            .take(MAX_ITEMS)

        val shortVideos = visible
            .filter { !it.isLive && it.durationSec in 62..SHORT_MAX_SEC }
            .take(MAX_ITEMS)

        // Favorite channels: most-watched first, resolved to a ChannelRef
        // (avatar + id) from subscriptions when possible.
        val counts = LinkedHashMap<String, Int>()
        val sample = HashMap<String, VideoItem>()
        history.filter { !it.looksShort() && it.channel.isNotBlank() }.forEach { video ->
            val key = video.channelId() ?: video.channel.lowercase()
            counts[key] = (counts[key] ?: 0) + 1
            if (key !in sample) sample[key] = video
        }
        val favoriteChannels = counts.entries
            .sortedByDescending { it.value }
            .take(MAX_CHANNELS)
            .mapNotNull { (key, _) ->
                val video = sample[key] ?: return@mapNotNull null
                if (HiddenStore.isHidden(video)) return@mapNotNull null
                channels.firstOrNull { video.fromChannel(it) }
                    ?: video.channelId()?.let { id -> ChannelRef(id, video.channel, video.avatar) }
            }
            .distinctBy { it.id }

        return SmartListsData(continueWatching, unwatched, shortVideos, favoriteChannels)
    }
}
