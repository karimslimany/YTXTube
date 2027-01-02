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
 * every swipe. Preload now waits for a real runway: 10s ahead, fully
 * buffered, or well into the Short with 5s ahead.
 */
internal fun shortsPreloadGate(
    aheadMs: Long,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
): Boolean {
    if (durationMs > 0 && bufferedMs >= durationMs - 500) return true
    if (aheadMs >= 10_000) return true
    return positionMs >= 10_000 && aheadMs >= 5_000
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
): String {
    val size = if (width > 0 && height > 0) "${width}x$height" else "?x?"
    val codecLabel = codec?.substringBefore('.')?.ifBlank { null } ?: "?"
    return "diag $size $codecLabel ${bitrateKbps}kbps " +
        "buf ${aheadMs.coerceAtLeast(0) / 100 * 100}ms est ${estimateKbps}kbps " +
        "pos ${positionMs.coerceAtLeast(0) / 1000}s preload $preloadCount"
}
