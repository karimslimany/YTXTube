package com.tensei.ytxtube

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.schabi.newpipe.extractor.stream.Frameset
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min





object ScrubStoryboards {
    private const val TAG = "Tubo"
    private const val MAX_FRAMESETS = 40
    private const val MAX_SPRITE_BYTES = 4 * 1024 * 1024
    private val MAX_SPRITE_CACHE_KB = (if (DeviceMemory.isLowRam) 10 else 16) * 1024 // storyboard bitmap cap

    private val framesets = android.util.LruCache<String, Frameset>(MAX_FRAMESETS)
    private val sprites = object : android.util.LruCache<String, Bitmap>(MAX_SPRITE_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount / 1024
    }
    private val inFlight = ConcurrentHashMap<String, Any>()

    /** Drop every cached sprite/frameset under memory pressure. */
    fun trimMemory() {
        sprites.evictAll()
        framesets.evictAll()
    }

    suspend fun preload(videoId: String) {
        withContext(Dispatchers.IO) { resolveFrameset(videoId) }
    }

    suspend fun frameBitmap(
        @Suppress("UNUSED_PARAMETER") context: Context,
        videoId: String,
        positionMs: Long,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val set = resolveFrameset(videoId) ?: return@withContext null
        val b = set.getFrameBoundsAt(positionMs)
        val url = set.urls.getOrNull(b[0]) ?: return@withContext null
        val sprite = getOrFetchSprite(url) ?: return@withContext null
        if (sprite.width <= 0 || sprite.height <= 0) return@withContext null
        val left = b[1].coerceIn(0, sprite.width - 1)
        val top = b[2].coerceIn(0, sprite.height - 1)
        val right = b[3].coerceIn(left + 1, sprite.width)
        val bottom = b[4].coerceIn(top + 1, sprite.height)
        val w = min(right - left, set.frameWidth)
        val h = min(bottom - top, set.frameHeight)
        if (w <= 0 || h <= 0) return@withContext null
        Bitmap.createBitmap(sprite, left, top, w, h)
    }

    private fun getOrFetchSprite(url: String): Bitmap? {
        sprites.get(url)?.let { return it }
        val lock = inFlight.computeIfAbsent(url) { Any() }
        return synchronized(lock) {
            try {
                sprites.get(url) ?: fetchBitmap(url)?.also { sprites.put(url, it) }
            } finally {
                inFlight.remove(url, lock)
            }
        }
    }

    private fun resolveFrameset(videoId: String): Frameset? {
        framesets.get(videoId)?.let { return it }
        val info = runCatching {
            StreamCache.get(videoId) ?: StreamCache.getOrLoad(videoId)
        }.getOrNull()
        val sets = info?.previewFrames ?: emptyList()
        if (sets.isEmpty()) {
            Log.i(TAG, "scrub preview: no storyboard frames for $videoId")
            return null
        }
        val byArea = sets.sortedBy { it.frameWidth * it.frameHeight }
        val pick = byArea.getOrNull(1) ?: byArea.firstOrNull() ?: return null
        framesets.put(videoId, pick)
        Log.i(
            TAG,
            "scrub preview: ${pick.frameWidth}×${pick.frameHeight}, " +
                "${pick.totalCount} frames / ${pick.durationPerFrame}ms for $videoId",
        )
        return pick
    }

    private fun fetchBitmap(url: String): Bitmap? {
        val bytes = runCatching {
            Net.client.newCall(
                Request.Builder().url(url).header("User-Agent", Net.MEDIA_USER_AGENT).build(),
            ).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val body = r.body ?: return@use null
                if (body.contentLength() > MAX_SPRITE_BYTES) return@use null
                val data = body.bytes()
                if (data.size > MAX_SPRITE_BYTES) null else data
            }
        }.getOrNull() ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}

@Composable
fun ScrubVideoPreview(
    videoId: String?,
    positionMs: Long,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    // Bucket by 500ms so dragging doesn't relaunch decode/network for every millisecond.
    val bucketMs = (positionMs / 500L) * 500L
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    // The preview only composes while scrubbing; drop the frame bitmap the
    // moment scrubbing ends instead of holding it in remember state.
    DisposableEffect(Unit) { onDispose { bitmap = null } }
    LaunchedEffect(videoId, bucketMs) {
        bitmap = if (videoId == null) null else ScrubStoryboards.frameBitmap(context, videoId, bucketMs)
    }
    val frame = bitmap
    if (frame != null) {
        val imageBitmap = remember(frame) { frame.asImageBitmap() }
        Image(
            imageBitmap,
            contentDescription = null,
            modifier = modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    } else {

        Box(modifier.fillMaxSize())
    }
}
