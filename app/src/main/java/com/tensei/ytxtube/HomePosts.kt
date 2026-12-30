package com.tensei.ytxtube

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private const val BATCH = 4
private const val MAX_BATCHES = 3
private const val CACHE_MS = 10 * 60 * 1000L
private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")
private val cache = ConcurrentHashMap<String, Pair<Long, List<CommunityPost>>>()

private suspend fun latestPosts(channelId: String): List<CommunityPost> {
    cache[channelId]?.let { (at, posts) ->
        if (System.currentTimeMillis() - at < CACHE_MS) return posts
    }
    return try {
        InnerTube.channelCommunity(channelId).posts.take(2)
            .also { cache[channelId] = System.currentTimeMillis() to it }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }
}

/**
 * Posts for the Home tab: from local subscriptions first, then from the
 * channels whose videos are already in the feed.
 */
@Composable
fun rememberHomePosts(generation: Int, videos: List<VideoItem>): List<CommunityPost> {
    var posts by remember(generation) { mutableStateOf<List<CommunityPost>>(emptyList()) }
    val tried = remember(generation) { HashSet<String>() }

    LaunchedEffect(generation, videos.size) {
        if (videos.isEmpty()) return@LaunchedEffect
        val wanted = (videos.size / 6).coerceAtLeast(1)
        val candidates = withContext(Dispatchers.IO) {
            LocalSubscriptions.load()
            val subscribed = LocalSubscriptions.channels.map { it.id }.shuffled().take(8)
            val fromFeed = videos.mapNotNull { v -> v.channelUrl?.let { CHANNEL_ID.find(it)?.value } }
            (subscribed + fromFeed).distinct()
        }
        repeat(MAX_BATCHES) {
            if (posts.size >= wanted) return@LaunchedEffect
            val ids = candidates.filter { it !in tried }.take(BATCH)
            if (ids.isEmpty()) return@LaunchedEffect
            val found = coroutineScope {
                ids.map { async(Dispatchers.IO) { latestPosts(it) } }.awaitAll()
            }
            tried.addAll(ids)
            // One per channel first, so a single channel does not dominate.
            val ordered = found.mapNotNull { it.firstOrNull() } + found.flatMap { it.drop(1) }
            posts = (posts + ordered).distinctBy { it.id }
        }
    }
    return posts
}
