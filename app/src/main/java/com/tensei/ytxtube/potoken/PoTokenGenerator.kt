package com.tensei.ytxtube.potoken

import android.util.Log
import android.webkit.CookieManager
import com.tensei.ytxtube.YTXTubeApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class PoTokenGenerator {
  private val TAG = "PoTokenGenerator"

  private val webViewSupported by lazy { runCatching { CookieManager.getInstance() }.isSuccess }
  private var webViewBadImpl = false

  private val webPoTokenGenLock = Mutex()
  private var webPoTokenSessionId: String? = null
  private var webPoTokenStreamingPot: String? = null
  private var webPoTokenGenerator: PoTokenWebView? = null

  private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

  fun initialize() {
    if (!webViewSupported || webViewBadImpl) return
    initScope.launch {
      try {
        webPoTokenGenLock.withLock {
          if (webPoTokenGenerator == null) {
            if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Pre-initializing PoTokenWebView in background...")
            webPoTokenSessionId = "init-" + System.currentTimeMillis()
            webPoTokenGenerator =
              PoTokenWebView.getNewPoTokenGenerator(YTXTubeApplication.appContext)
            webPoTokenStreamingPot = webPoTokenGenerator!!.generatePoToken(webPoTokenSessionId!!)
          }
        }
      } catch (e: Exception) {
        Log.e(TAG, "Failed to pre-initialize PoTokenWebView", e)
      }
    }
  }

  fun getWebClientPoToken(videoId: String, sessionId: String): PoTokenResult? {
    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "getWebClientPoToken called")
    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "WebView state: supported=$webViewSupported, badImpl=$webViewBadImpl")
    if (!webViewSupported || webViewBadImpl) {
      if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "WebView not available: supported=$webViewSupported, badImpl=$webViewBadImpl")
      return null
    }

    return try {
      if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Calling runBlocking to generate poToken (timeout=${POTOKEN_TIMEOUT_MS}ms)...")
      runBlocking {
        withTimeout(POTOKEN_TIMEOUT_MS) {
          getWebClientPoToken(videoId, sessionId, forceRecreate = false)
        }
      }
    } catch (e: TimeoutCancellationException) {
      Log.w(TAG, "poToken generation timed out after ${POTOKEN_TIMEOUT_MS}ms; proceeding without PoToken")
      runBlocking {
        webPoTokenGenLock.withLock {
          try {
            withContext(Dispatchers.Main) { webPoTokenGenerator?.close() }
          } catch (closeEx: Exception) {
            Log.e(TAG, "Exception closing PoTokenWebView during timeout cleanup", closeEx)
          }
          webPoTokenGenerator = null
          webPoTokenStreamingPot = null
          webPoTokenSessionId = null
        }
      }
      null
    } catch (e: Exception) {
      Log.e(TAG, "poToken generation exception: ${e.javaClass.simpleName}: ${e.message}", e)
      when (e) {
        is BadWebViewException -> {
          Log.e(TAG, "Could not obtain poToken because WebView is broken", e)
          webViewBadImpl = true
          null
        }
        else -> throw e
      }
    }
  }

  private companion object {
    const val POTOKEN_TIMEOUT_MS = 8_000L
  }

  private suspend fun getWebClientPoToken(
    videoId: String,
    sessionId: String,
    forceRecreate: Boolean
  ): PoTokenResult {
    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Web poToken requested")

    val (poTokenGenerator, streamingPot, hasBeenRecreated) =
      webPoTokenGenLock.withLock {
        // The background prewarm (initialize) runs under a throwaway
        // "init-…" session because the real session id is not known yet.
        // Adopt that WebView on first real use — only the streaming token
        // is session-bound, so re-mint it instead of destroying and
        // rebuilding the whole WebView/BotGuard setup the prewarm paid for.
        val adoptPrewarmed =
          !forceRecreate &&
            webPoTokenGenerator != null &&
            !webPoTokenGenerator!!.isExpired &&
            webPoTokenSessionId != sessionId &&
            webPoTokenSessionId?.startsWith("init-") == true
        val shouldRecreate =
          forceRecreate ||
            webPoTokenGenerator == null ||
            webPoTokenGenerator!!.isExpired ||
            (webPoTokenSessionId != sessionId && !adoptPrewarmed)

        if (adoptPrewarmed) {
          webPoTokenSessionId = sessionId
          webPoTokenStreamingPot = webPoTokenGenerator!!.generatePoToken(sessionId)
        } else if (shouldRecreate) {
          if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Creating new PoTokenWebView (forceRecreate=$forceRecreate)")
          webPoTokenSessionId = sessionId

          withContext(Dispatchers.Main) { webPoTokenGenerator?.close() }


          webPoTokenGenerator = PoTokenWebView.getNewPoTokenGenerator(YTXTubeApplication.appContext)



          webPoTokenStreamingPot = webPoTokenGenerator!!.generatePoToken(webPoTokenSessionId!!)
          if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Streaming poToken generated")
        }

        Triple(webPoTokenGenerator!!, webPoTokenStreamingPot!!, shouldRecreate)
      }

    val playerPot =
      try {
        poTokenGenerator.generatePoToken(videoId)
      } catch (throwable: Throwable) {
        if (hasBeenRecreated) {
          throw throwable
        } else {
          Log.e(TAG, "Failed to obtain poToken, retrying", throwable)
          return getWebClientPoToken(videoId = videoId, sessionId = sessionId, forceRecreate = true)
        }
      }

    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "poToken generated successfully")

    return PoTokenResult(
      playerRequestPoToken = playerPot,
      streamingDataPoToken = streamingPot,
    )
  }
}
