package com.tensei.ytxtube

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.util.concurrent.TimeUnit


/** See [Net.mediaClient]. Top-level so the derivation is unit-testable. */
internal fun deriveMediaClient(base: OkHttpClient): OkHttpClient =
    base.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .cache(null)
        .build()

object Net {

    val HL_REGEX = Regex("\"hl\"\\s*:\\s*\"[^\"]*\"")
    val GL_REGEX = Regex("\"gl\"\\s*:\\s*\"[^\"]*\"")
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    // Latest official YouTube Android build known (Dec 2026), used for
    // InnerTube ANDROID contexts only.
    const val YOUTUBE_ANDROID_VERSION = "21.51.370"
    const val YOUTUBE_ANDROID_UA =
        "com.google.android.youtube/$YOUTUBE_ANDROID_VERSION (Linux; U; Android 15) gzip"

    /** UA for googlevideo segment/media requests (player, Shorts, downloads). */
    const val MEDIA_USER_AGENT = USER_AGENT

    val client: OkHttpClient by lazy {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 48
            maxRequestsPerHost = 16
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            // Bound a whole call so a wedged request can never spin forever (#49/#52/#43).
            .callTimeout(45, TimeUnit.SECONDS)
            .connectionPool(okhttp3.ConnectionPool(16, 5, TimeUnit.MINUTES))
            // 32 MB HTTP cache: repeat metadata/thumbnail-adjacent requests
            // stop re-downloading on mobile data.
            .cache(okhttp3.Cache(java.io.File(YTXTubeApplication.appContext.cacheDir, "http"), 32L * 1024 * 1024))
            // Retry idempotent requests on transient network errors / 5xx with
            // backoff, so a single dropped packet no longer fails a whole load.
            // 429 is left alone: NewPipeDownloader maps it to ReCaptchaException.
            .addInterceptor { chain ->
                val request = chain.request()
                val idempotent = request.method == "GET" || request.method == "HEAD"
                var lastError: java.io.IOException? = null
                var attempt = 0
                var response: okhttp3.Response? = null
                while (attempt < 3) {
                    try {
                        response = chain.proceed(request)
                        if (!idempotent || response.code < 500 || attempt == 2) return@addInterceptor response
                        response.close()
                        response = null
                    } catch (e: java.io.IOException) {
                        lastError = e
                        if (!idempotent || attempt == 2) throw e
                    }
                    attempt++
                    try {
                        // NewPipe's Downloader interface is synchronous, so
                        // this interceptor cannot suspend with delay().
                        // Never block the main thread though: if a caller
                        // ever reaches here from the UI thread, skip the
                        // backoff instead of risking an ANR.
                        val onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                        if (!onMain) Thread.sleep(if (attempt == 1) 500L else 1500L)
                    } catch (ie: InterruptedException) {
                        // Never fall through to returning the closed response.
                        Thread.currentThread().interrupt()
                        throw java.io.InterruptedIOException("Request interrupted during retry").apply { initCause(ie) }
                    }
                }
                response ?: throw lastError ?: java.io.IOException("request failed")
            }
            .build()
    }

    /**
     * Streaming/download client for ExoPlayer data sources. [client]'s
     * 45 s call timeout bounds a WHOLE call, so a media range request
     * that legitimately streams for longer (slow link, large segment,
     * paused-then-resumed read) was killed mid-body. Derived via
     * newBuilder: shares the dispatcher, connection pool and retry
     * interceptor, keeps connect/read timeouts (a stalled socket still
     * fails), but has no call timeout and no HTTP cache — media bytes
     * must not evict the metadata cache (ExoPlayer has its own media
     * cache). Use this for OkHttpDataSource.Factory, never [client].
     */
    val mediaClient: OkHttpClient by lazy { deriveMediaClient(client) }

    val imageClient: OkHttpClient by lazy {
        // Thumbnails mostly share one host (i.ytimg.com): 24 parallel
        // fetches meant 24 simultaneous decodes competing for CPU/memory
        // during a fast scroll. 16 per host still saturates the feed.
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 48
            maxRequestsPerHost = 16
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .connectionPool(okhttp3.ConnectionPool(20, 5, TimeUnit.MINUTES))
            .build()
    }

    @Volatile private var mediaHost: String? = null

    fun noteMediaHost(url: String?) {
        url?.toHttpUrlOrNull()?.host?.let { mediaHost = it }
    }

    




    fun prewarmMediaConnection() {
        val host = mediaHost ?: return
        prewarmMediaHosts(listOf("https://$host/"))
    }

    // Hosts already warmed recently: extraction prefetches complete
    // in bursts, and one HEAD per host per minute is plenty to keep
    // DNS + TLS + the pooled connection ready for the first segment.
    private val prewarmedHosts = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Warms DNS/TLS/connection-pool for the exact googlevideo hosts a
     * just-extracted stream will fetch segments from. First-Short
     * diag (360x640, buf 0ms, pos 0s, preload 0): extraction was
     * already prefetched and the lowest rendition selected, yet
     * nothing buffered for over two seconds — the cold connection
     * to that stream's host was on the critical path. A HEAD to
     * generate_204 costs no media bandwidth and does not compete
     * with playback; mediaClient shares the pool segment fetches use.
     */
    fun prewarmMediaHosts(urls: Iterable<String?>) {
        val now = System.currentTimeMillis()
        for (url in urls) {
            val host = url?.toHttpUrlOrNull()?.host ?: continue
            val last = prewarmedHosts[host]
            if (last != null && now - last < 60_000) continue
            prewarmedHosts[host] = now
            val request = okhttp3.Request.Builder()
                .url("https://$host/generate_204")
                .head()
                .header("User-Agent", MEDIA_USER_AGENT)
                .build()
            mediaClient.newCall(request).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) =
                    response.close()
            })
        }
    }
}


class NewPipeDownloader private constructor(private val client: OkHttpClient) : Downloader() {

    override fun execute(request: Request): Response {
        val langCode = runCatching { LanguageSettings.effectiveLanguageCode() }.getOrNull() ?: "en"
        val countryCode = runCatching { LanguageSettings.effectiveCountryCode() }.getOrNull() ?: "US"
        // Account cookies/auth must only ever go to YouTube hosts: parse the
        // host instead of substring-matching the URL (youtube.com.evil.example
        // or evil.example/youtube.com must not receive them).
        val host = request.url().toHttpUrlOrNull()?.host.orEmpty()
        val isYouTube = host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtu.be" || host == "youtubei.googleapis.com"

        var sendData = request.dataToSend()
        if (sendData != null && isYouTube && langCode.isNotEmpty()) {
            val raw = String(sendData, Charsets.UTF_8)
            if (raw.contains("\"context\"") || raw.contains("\"client\"")) {
                var modified = raw
                if (modified.contains("\"hl\":")) {
                    modified = modified.replace(Net.HL_REGEX, "\"hl\":\"$langCode\"")
                } else if (modified.contains("\"client\":{")) {
                    modified = modified.replace("\"client\":{", "\"client\":{\"hl\":\"$langCode\",\"gl\":\"$countryCode\",")
                }
                if (modified.contains("\"gl\":")) {
                    modified = modified.replace(Net.GL_REGEX, "\"gl\":\"$countryCode\"")
                }
                sendData = modified.toByteArray(Charsets.UTF_8)
            }
        }
        val body = sendData?.toRequestBody()

        var targetUrl = request.url()
        if (isYouTube && langCode.isNotEmpty()) {
            val httpUrl = targetUrl.toHttpUrlOrNull()
            if (httpUrl != null) {
                targetUrl = httpUrl.newBuilder()
                    .removeAllQueryParameters("hl")
                    .addQueryParameter("hl", langCode)
                    .removeAllQueryParameters("gl")
                    .addQueryParameter("gl", countryCode)
                    .build().toString()
            }
        }

        val builder = okhttp3.Request.Builder()
            .method(request.httpMethod(), body)
            .url(targetUrl)
            .addHeader("User-Agent", Net.USER_AGENT)
        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }

        builder.removeHeader("Accept-Language")
        builder.addHeader("Accept-Language", "$langCode-$countryCode,$langCode;q=0.9,en-US;q=0.8,en;q=0.7")

        val existingCookie = request.headers()["Cookie"]?.firstOrNull() ?: ""
        val prefCookie = "PREF=hl=$langCode&gl=$countryCode"
        val mergedCookie = buildString {
            if (isYouTube && Account.signedIn) {
                val acctCookies = Account.cookieHeader()
                if (acctCookies.isNotEmpty()) append(acctCookies).append("; ")
            }
            if (existingCookie.isNotEmpty()) append(existingCookie).append("; ")
            if (isYouTube && !contains("PREF=")) append(prefCookie)
        }.trim().removeSuffix(";")

        if (mergedCookie.isNotEmpty()) {
            builder.removeHeader("Cookie")
            builder.addHeader("Cookie", mergedCookie)
        }

        if (isYouTube && Account.signedIn) {
            val auth = Account.authorization()
            if (auth != null && !request.headers().containsKey("Authorization")) {
                builder.addHeader("Authorization", auth)
            }
        }
        client.newCall(builder.build()).execute().use { response ->

            if (response.code == 429) throw ReCaptchaException("reCaptcha challenge requested", request.url())
            val text = response.body?.string()
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                if (PlayerFallback.handles(request.url())) PlayerFallback.substitute(request.url(), request.dataToSend(), text) else text,
                response.request.url.toString(),
            )
        }
    }

    companion object {
        val instance: NewPipeDownloader by lazy { NewPipeDownloader(Net.client) }
    }
}
