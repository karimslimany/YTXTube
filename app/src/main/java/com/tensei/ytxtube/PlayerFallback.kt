package com.tensei.ytxtube

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject










object PlayerFallback {
    private const val TAG = "PlayerFallback"
    private const val CACHE_MS = 3 * 60 * 1000L


    private class Cached(val at: Long, val answer: JSONObject)

    private const val MAX_CACHE_ENTRIES = 50
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024
    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val WATCH_V_REGEX = Regex("""[?&]v=([A-Za-z0-9_-]{11})""")
    private val WATCH_PATH_REGEX = Regex("""/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})""")

    private val cache = android.util.LruCache<String, Cached>(MAX_CACHE_ENTRIES)

    // Negative cache: a blocked/unplayable video otherwise re-runs up to
    // five sequential client requests on every blocked player request.
    private val failures = android.util.LruCache<String, Long>(MAX_CACHE_ENTRIES)
    private const val FAILURE_CACHE_MS = 60_000L

    // Bumped by clear(): a fetch already in flight for the previous
    // account must not re-populate the cache after an account switch.
    @Volatile private var generation = 0L

    /** Account/identity changed: rescued responses may carry the old
     *  account's entitlements, and negative entries its blocks. */
    fun clear() {
        generation++
        cache.evictAll()
        failures.evictAll()
    }

    fun handles(url: String) = "/youtubei/v1/reel/reel_item_watch" in url ||
        "/youtubei/v1/player" in url ||
        "/watch" in url

    /** The rescued player response, used for caption tracks when the extractor returns none. */
    internal fun playerResponse(videoId: String): JSONObject? {
        val cached = cache.get(videoId)
        if (cached != null && System.currentTimeMillis() - cached.at < CACHE_MS) return cached.answer
        if (cached != null) cache.remove(videoId)
        return fetchFallback(videoId)
    }

    



    fun substitute(url: String, requestBody: ByteArray?, responseText: String?): String? {
        if (responseText == null || !isBlocked(responseText)) return responseText

        val videoId = videoIdFrom(requestBody) ?: videoIdFromUrl(url) ?: return responseText

        val cached = cache.get(videoId)
        val answer = if (cached != null && System.currentTimeMillis() - cached.at < CACHE_MS) {
            cached.answer
        } else {
            if (cached != null) cache.remove(videoId)
            fetchFallback(videoId) ?: return responseText
        }

        return when {
            "/reel" in url -> JSONObject().put("playerResponse", answer).toString()
            "/watch" in url -> {
                val safeJson = answer.toString().replace("</", "<\\/")
                // Balanced-brace scan, not a non-greedy regex: the old
                // `\{.+?\});` stopped at the first `});` inside the nested
                // player response and left the rest of the object dangling.
                replaceInitialPlayerResponse(responseText, safeJson)
                    ?: if ("ytInitialPlayerResponse" in responseText) {
                        // Assignment present but its object could not be
                        // scanned; serve the page untouched rather than
                        // corrupting it with a partial replacement.
                        responseText
                    } else {
                        "<!DOCTYPE html><html><head><script>var ytInitialPlayerResponse = $safeJson;</script></head><body></body></html>"
                    }
            }
            else -> answer.toString()
        }
    }

    // One in-flight fetch per video: concurrent callers (player request,
    // caption rescue) for the same blocked video share the result instead
    // of each running the sequential client ladder.
    private val inFlightLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun fetchFallback(videoId: String): JSONObject? {
        val lock = inFlightLocks.computeIfAbsent(videoId) { Any() }
        try {
            synchronized(lock) {
                // The caller ahead of us may have just populated the cache.
                val cached = cache.get(videoId)
                if (cached != null && System.currentTimeMillis() - cached.at < CACHE_MS) return cached.answer
                return fetchFallbackLocked(videoId)
            }
        } finally {
            inFlightLocks.remove(videoId, lock)
        }
    }

    private fun fetchFallbackLocked(videoId: String): JSONObject? {
        val genAtStart = generation
        fun cacheIfCurrent(answer: JSONObject) {
            if (generation == genAtStart) {
                cache.put(videoId, Cached(System.currentTimeMillis(), answer))
            }
        }
        val failedAt = failures.get(videoId)
        if (failedAt != null && System.currentTimeMillis() - failedAt < FAILURE_CACHE_MS) return null


        if (Account.signedIn) {
            runCatching { InnerTube.playerResponse(videoId) }
                .onFailure { Log.w(TAG, "Signed-in WEB fallback failed for $videoId", it) }
                .getOrNull()
                ?.takeIf(::isPlayable)
                ?.let {
                    Log.i(TAG, "Rescued $videoId with signed-in WEB")
                    cacheIfCurrent(it)
                    return it
                }
        }




        val clients = listOf(
            ClientConfig(
                name = "ANDROID_VR",
                id = "28",
                version = "1.65.10",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                osName = "Android",
                osVersion = "12L",
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                platform = "MOBILE"
            ),
            ClientConfig(
                name = "TVHTML5",
                id = "7",
                version = "7.20260213.00.00",
                userAgent = "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 (KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15",
                osName = "Tizen",
                osVersion = "4.0.0.2",
                deviceMake = "Samsung",
                deviceModel = "SmartTV",
                platform = "TV"
            ),
            ClientConfig(
                name = "WEB_EMBEDDED_PLAYER",
                id = "56",
                version = "1.20260213.00.00",
                userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                osName = "Windows",
                osVersion = "10.0",
                deviceMake = "",
                deviceModel = "",
                platform = "DESKTOP"
            ),
            ClientConfig(
                name = "IOS",
                id = "5",
                version = "21.47.6",
                userAgent = "com.google.ios.youtube/21.47.6 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)",
                osName = "iPhone",
                osVersion = "18.3.1.22D72",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                platform = "MOBILE"
            ),
        )

        for (cfg in clients) {
            val answer = runCatching { ask(videoId, cfg) }
                .onFailure { Log.w(TAG, "Fallback ${cfg.name} request failed for $videoId", it) }
                .getOrNull() ?: continue
            if (isPlayable(answer)) {
                Log.i(TAG, "Rescued $videoId with ${cfg.name}")
                cacheIfCurrent(answer)
                return answer
            }
            Log.w(TAG, "Fallback ${cfg.name} had no streams for $videoId " +
                "(status=${answer.optJSONObject("playabilityStatus")?.optString("status")})")
        }
        if (generation == genAtStart) {
            failures.put(videoId, System.currentTimeMillis())
        }
        return null
    }

    private fun videoIdFrom(requestBody: ByteArray?): String? {
        if (requestBody == null) return null
        val root = runCatching { JSONObject(String(requestBody, Charsets.UTF_8)) }.getOrNull() ?: return null
        val player = root.optJSONObject("playerRequest") ?: root
        return player.optString("videoId").takeIf { VIDEO_ID_REGEX.matches(it) }
    }

    private fun videoIdFromUrl(url: String): String? {
        WATCH_V_REGEX.find(url)?.groupValues?.get(1)?.let { return it }
        WATCH_PATH_REGEX.find(url)?.groupValues?.get(1)?.let { return it }
        val raw = url.substringAfterLast('/', "").substringBefore("?").substringBefore("&").trim()
        return raw.takeIf { VIDEO_ID_REGEX.matches(it) }
    }

    private data class ClientConfig(
        val name: String,
        val id: String,
        val version: String,
        val userAgent: String,
        val osName: String,
        val osVersion: String,
        val deviceMake: String,
        val deviceModel: String,
        val platform: String
    )


    private fun isPlayable(player: JSONObject): Boolean {
        val status = player.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
        if (!status.equals("OK", ignoreCase = true)) return false
        val streaming = player.optJSONObject("streamingData") ?: return false
        if (streaming.optString("hlsManifestUrl").isNotBlank()) return true
        if ((streaming.optJSONArray("formats")?.length() ?: 0) > 0) return true
        return (streaming.optJSONArray("adaptiveFormats")?.length() ?: 0) > 0
    }

    private fun isBlocked(body: String): Boolean {
        val root = runCatching { JSONObject(body) }.getOrNull()
        if (root != null) {
            val player = root.optJSONObject("playerResponse") ?: root
            val status = player.optJSONObject("playabilityStatus")
            val code = status?.optString("status").orEmpty()
            val reason = status?.optString("reason").orEmpty().lowercase()
            if (code.equals("OK", ignoreCase = true)) return false
            if (code.equals("LOGIN_REQUIRED", true) ||
                code.equals("UNPLAYABLE", true) ||
                code.equals("ERROR", true) ||
                code.equals("AGE_VERIFICATION_REQUIRED", true)
            ) return true
            if ("a bot" in reason || "not a bot" in reason || "confirm you" in reason) return true

            return player.optJSONObject("streamingData") == null
        }
        val lower = body.lowercase()
        return ("login_required" in lower || "unplayable" in lower) &&
            ("a bot" in lower || "not a bot" in lower || "confirm you" in lower || "error" in lower)
    }

    private fun ask(videoId: String, cfg: ClientConfig): JSONObject {
        val client = JSONObject()
            .put("clientName", cfg.name)
            .put("clientVersion", cfg.version)
            .put("clientScreen", if (cfg.name == "WEB_EMBEDDED_PLAYER") "EMBED" else "WATCH")
            .put("platform", cfg.platform)
            .put("deviceMake", cfg.deviceMake)
            .put("deviceModel", cfg.deviceModel)
            .put("osName", cfg.osName)
            .put("osVersion", cfg.osVersion)
            .put("hl", "en")
            .put("gl", "US")
        Account.visitorData()?.takeIf { it.isNotBlank() }?.let { client.put("visitorData", it) }

        val body = JSONObject()
            .put("context", JSONObject().put("client", client))
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
            .apply {
                if (cfg.name == "WEB_EMBEDDED_PLAYER") {
                    put("thirdPartyEmbedUrl", "https://www.youtube.com/embed/$videoId")
                }
            }

        val request = okhttp3.Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", cfg.userAgent)
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-YouTube-Client-Name", cfg.id)
            .header("X-YouTube-Client-Version", cfg.version)
            .apply {
                if (cfg.name == "WEB_EMBEDDED_PLAYER") {
                    header("Origin", "https://www.youtube.com")
                    header("Referer", "https://www.youtube.com/embed/$videoId")
                }
            }
            .build()

        Net.client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val body = checkNotNull(response.body) { "Empty response body" }
            // Streaming cap: aborts once the cap is exceeded instead of
            // buffering an unbounded (e.g. chunked) body first.
            val text = Account.readBodyCapped(body, MAX_BODY_BYTES.toLong())
            return JSONObject(text)
        }
    }
}

private val PLAYER_RESP_ASSIGN_REGEX = Regex(
    """(var\s+ytInitialPlayerResponse\s*=\s*|window\["ytInitialPlayerResponse"]\s*=\s*|window\.ytInitialPlayerResponse\s*=\s*|(?<![\w$.])ytInitialPlayerResponse\s*=\s*)""",
)

/**
 * End index (exclusive) of the JSON object starting at [start] in [text],
 * scanning balanced braces while ignoring braces inside strings (and
 * escaped quotes inside them). -1 when [start] is not an opening brace or
 * the object never closes. Pure logic, unit-tested.
 */
internal fun balancedJsonObjectEnd(text: String, start: Int): Int {
    if (start !in text.indices || text[start] != '{') return -1
    var depth = 0
    var inString = false
    var escaped = false
    for (i in start until text.length) {
        val c = text[i]
        if (inString) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
            continue
        }
        when (c) {
            '"' -> inString = true
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return i + 1
            }
        }
    }
    return -1
}

/**
 * [html] with its ytInitialPlayerResponse object replaced by [json], or
 * null when there is no such assignment or its object cannot be scanned.
 * Everything outside the assignment is preserved verbatim. Pure logic,
 * unit-tested.
 */
internal fun replaceInitialPlayerResponse(html: String, json: String): String? {
    val match = PLAYER_RESP_ASSIGN_REGEX.find(html) ?: return null
    val objectStart = match.range.last + 1
    val objectEnd = balancedJsonObjectEnd(html, objectStart)
    if (objectEnd < 0) return null
    var end = objectEnd
    if (end < html.length && html[end] == ';') end++
    return html.substring(0, match.range.first) +
        "var ytInitialPlayerResponse = $json;" +
        html.substring(end)
}
