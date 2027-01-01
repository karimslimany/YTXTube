package com.tensei.ytxtube

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Shorts streaming resilience (user report 2027-01-01: Shorts stall
 * with a spinner on Wi-Fi and mobile data alike, unlike the official
 * app). A Short is short: one failed segment load with the default
 * policy's long backoff is a visible freeze, and giving up after the
 * default retry count turns a transient dip into an error. Retry
 * quickly a few times instead — the bytes are small and the cache
 * keeps whatever already landed.
 */

/** Backoff before retrying a failed Shorts segment load; TIME_UNSET gives up. */
internal fun shortsRetryDelayMs(errorCount: Int): Long = when (errorCount) {
    1 -> 300L
    2 -> 700L
    3 -> 1_200L
    4 -> 2_000L
    5 -> 3_000L
    else -> C.TIME_UNSET
}

@OptIn(UnstableApi::class)
internal object ShortsLoadErrorPolicy : DefaultLoadErrorHandlingPolicy(6) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        shortsRetryDelayMs(loadErrorInfo.errorCount)
}

/**
 * Stable media-cache key for a googlevideo stream URL. The signed URL
 * rotates on every extraction (expire/signature/ip params), so the
 * default URI key made the 320MB media cache miss on replay, on
 * swipe-back after re-extraction, and across sessions. The `id` +
 * `itag` query pair identifies the exact rendition bytes regardless
 * of signature, so key on that; anything else keeps its full URI.
 */
internal fun mediaCacheKey(uri: String): String {
    val query = uri.substringAfter('?', "")
    if (query.isEmpty()) return uri
    var id: String? = null
    var itag: String? = null
    for (pair in query.split('&')) {
        val eq = pair.indexOf('=')
        if (eq <= 0) continue
        when (pair.substring(0, eq)) {
            "id" -> id = pair.substring(eq + 1)
            "itag" -> itag = pair.substring(eq + 1)
        }
    }
    return if (!id.isNullOrEmpty() && !itag.isNullOrEmpty()) {
        "gv:$id:$itag"
    } else {
        uri
    }
}
