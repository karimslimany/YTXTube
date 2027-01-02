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
