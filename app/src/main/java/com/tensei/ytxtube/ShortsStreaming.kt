package com.tensei.ytxtube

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

/**
 * When the next Short may start preloading without starving the one on
 * screen. The old gate (READY with 3s buffered ahead) opened almost
 * immediately — the initial burst fills 3s fast — and the preload then
 * pulled up to two more Shorts (8s + 4s at up to 1080p) over the same
 * link, draining the playing Short into a stall at ~3-5s on nearly
 * every swipe. Preload now waits for a real runway: 10s ahead or
 * fully buffered. The 2.3.6.126 "well into the Short with 5s ahead"
 * branch is gone: the user's stall diag (pos 17s, buf 1700ms,
 * preload 1) showed a preload that started on that branch and then
 * kept competing while the runway drained under it.
 */
internal fun shortsPreloadGate(
    aheadMs: Long,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
): Boolean {
    if (durationMs > 0 && bufferedMs >= durationMs - 500) return true
    return aheadMs >= 10_000
}

/**
 * When a running preload must yield the link back to the playing
 * Short. The gate above is only checked before starting; without
 * this, a preload that started on a healthy runway kept downloading
 * through a mid-playback buffer decline and drained the Short into
 * the stall it was meant to avoid. Yield below 8s ahead (hysteresis
 * against the 10s start gate, so it does not flap) or as soon as
 * the player is buffering. A fully buffered Short has nothing left
 * to fetch, so its preload may run regardless of the runway left.
 */
internal fun shortsPreloadYield(
    aheadMs: Long,
    buffering: Boolean,
    durationMs: Long,
    bufferedMs: Long,
): Boolean {
    if (durationMs > 0 && bufferedMs >= durationMs - 500) return false
    return buffering || aheadMs < 8_000
}

/**
 * One-line stall diagnostic shown only while a Short has been buffering
 * for over two seconds, so a screenshot identifies the rendition, the
 * runway left, the measured estimate and whether a preload was
 * competing. Temporary: remove once the stall cause is confirmed.
 */
internal fun formatStallDiag(
    width: Int,
    height: Int,
    codec: String?,
    bitrateKbps: Int,
    aheadMs: Long,
    estimateKbps: Int,
    positionMs: Long,
    preloadCount: Int,
    waitMs: Long = 0,
    extractMs: Long = 0,
): String {
    val size = if (width > 0 && height > 0) "${width}x$height" else "?x?"
    val codecLabel = codec?.substringBefore('.')?.ifBlank { null } ?: "?"
    // wait/ext separate a startup stall's phases: ext is extraction
    // time for this Short, wait is total time since it became current.
    // pos 0 + small ext + large wait = first segment fetch is slow.
    return "diag $size $codecLabel ${bitrateKbps}kbps " +
        "buf ${aheadMs.coerceAtLeast(0) / 100 * 100}ms est ${estimateKbps}kbps " +
        "pos ${positionMs.coerceAtLeast(0) / 1000}s preload $preloadCount " +
        "wait ${waitMs.coerceAtLeast(0) / 1000}s ext ${extractMs.coerceAtLeast(0) / 1000}s"
}
