package com.tensei.ytxtube

import android.util.Log
import com.tensei.ytxtube.potoken.PoTokenGenerator
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult

class YtxPoTokenProvider(private val generator: PoTokenGenerator) : PoTokenProvider {
    companion object {
        private const val TAG = "YtxPoTokenProvider"
        // Stable guest session ID per app process so PoTokenGenerator cache actually works.
        private val guestSessionId: String by lazy { "guest_${java.util.UUID.randomUUID()}" }
    }

    private fun resolvePoToken(videoId: String?): PoTokenResult? {
        if (videoId.isNullOrBlank()) return null
        return try {
            val sessionId = Account.visitorData()?.takeIf { it.isNotBlank() } ?: guestSessionId
            val res = generator.getWebClientPoToken(videoId, sessionId) ?: return null
            PoTokenResult(
                sessionId,
                res.playerRequestPoToken,
                res.streamingDataPoToken,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) Log.w(TAG, "Failed to generate PoToken for $videoId: ${e.message}")
            null
        }
    }

    override fun getWebClientPoToken(videoId: String?): PoTokenResult? = resolvePoToken(videoId)

    override fun getWebEmbedClientPoToken(videoId: String?): PoTokenResult? = resolvePoToken(videoId)

    override fun getAndroidClientPoToken(videoId: String?): PoTokenResult? = resolvePoToken(videoId)

    override fun getIosClientPoToken(videoId: String?): PoTokenResult? = resolvePoToken(videoId)
}
