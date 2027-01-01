package com.tensei.ytxtube.potoken

import android.util.Log
import android.webkit.CookieManager
import com.tensei.ytxtube.YTXTubeApplication
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Adoption decision for the background prewarm: adopt only a live,
 * unexpired generator that was warmed under a throwaway "init-…" session
 * different from the real one. A failed/expired prewarm (or a generator
 * already bound to another real session) must be recreated, never adopted.
 */
internal fun shouldAdoptPrewarmedPoToken(
  hasGenerator: Boolean,
  isExpired: Boolean,
  currentSessionId: String?,
  requestedSessionId: String,
  forceRecreate: Boolean,
): Boolean =
  !forceRecreate &&
    hasGenerator &&
    !isExpired &&
    currentSessionId != requestedSessionId &&
    currentSessionId?.startsWith("init-") == true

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
        // Bounded: a wedged prewarm must not hold the generator lock
        // forever and block every real mint behind it. Creation/mint
        // are cancellation-safe (half-built WebViews tear down).
        withTimeout(PREWARM_TIMEOUT_MS) {
          webPoTokenGenLock.withLock {
            if (webPoTokenGenerator == null) {
              if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Pre-initializing PoTokenWebView in background...")
              webPoTokenSessionId = "init-" + System.currentTimeMillis()
              webPoTokenGenerator =
                PoTokenWebView.getNewPoTokenGenerator(YTXTubeApplication.appContext)
              webPoTokenStreamingPot = webPoTokenGenerator!!.generatePoToken(webPoTokenSessionId!!)
            }
          }
        }
      } catch (e: Exception) {
        Log.e(TAG, "Failed to pre-initialize PoTokenWebView", e)
        // A failed prewarm must not be adopted later: drop whatever partial
        // state it left (a generator whose streaming mint failed, or a
        // dangling "init-…" session with no generator) so the first real
        // request recreates from scratch. initScope runs on Main, which is
        // where WebView.close() must happen.
        // Bounded cleanup lock too: if another mint legitimately holds
        // it, that mint owns the state and cleanup must not queue
        // behind it (or wedge) — skip and let it settle.
        withTimeoutOrNull(CLEANUP_LOCK_TIMEOUT_MS) {
          webPoTokenGenLock.withLock {
            runCatching { webPoTokenGenerator?.close() }
            webPoTokenGenerator = null
            webPoTokenStreamingPot = null
            webPoTokenSessionId = null
          }
        }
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
      // Bounded: cleanup after a timeout must not itself hang forever
      // on the lock (e.g. a prewarm still holding it).
      runBlocking {
        withTimeoutOrNull(CLEANUP_LOCK_TIMEOUT_MS) {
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
    const val PREWARM_TIMEOUT_MS = 20_000L
    const val CLEANUP_LOCK_TIMEOUT_MS = 5_000L
  }

  private suspend fun getWebClientPoToken(
    videoId: String,
    sessionId: String,
    forceRecreate: Boolean
  ): PoTokenResult {
    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Web poToken requested")

    // The player-token mint happens INSIDE the lock. It used to run
    // after withLock returned, so a concurrent call (force-recreate,
    // timeout cleanup, prewarm cleanup) could close the generator
    // mid-mint and fail this request. Minting under the lock cannot
    // deadlock: generatePoToken only posts JS to the main thread and
    // suspends; the JS-bridge callback that resumes it never takes
    // this lock (the adopt/recreate mints below already worked this
    // way). Cost: concurrent mints serialize instead of overlapping.
    var force = forceRecreate
    while (true) {
      var recreated = false
      try {
        return webPoTokenGenLock.withLock {
        // The background prewarm (initialize) runs under a throwaway
        // "init-…" session because the real session id is not known yet.
        // Adopt that WebView on first real use — only the streaming token
        // is session-bound, so re-mint it instead of destroying and
        // rebuilding the whole WebView/BotGuard setup the prewarm paid for.
        val adoptPrewarmed = shouldAdoptPrewarmedPoToken(
          hasGenerator = webPoTokenGenerator != null,
          isExpired = webPoTokenGenerator?.isExpired ?: true,
          currentSessionId = webPoTokenSessionId,
          requestedSessionId = sessionId,
          forceRecreate = force,
        )
        var shouldRecreate =
          force ||
            webPoTokenGenerator == null ||
            webPoTokenGenerator!!.isExpired ||
            (webPoTokenSessionId != sessionId && !adoptPrewarmed)

        if (adoptPrewarmed) {
          try {
            // Commit the new session only after the streaming token for it
            // has actually been minted. Committing first would leave a
            // stale init-session token bound to the real session id if the
            // mint failed, and every later call would reuse it.
            val streamingPot = webPoTokenGenerator!!.generatePoToken(sessionId)
            webPoTokenSessionId = sessionId
            webPoTokenStreamingPot = streamingPot
          } catch (e: CancellationException) {
            throw e
          } catch (t: Throwable) {
            // Prewarm looked alive but cannot mint: close it and fall
            // through to a fresh WebView instead of failing playback.
            Log.e(TAG, "Adopting prewarmed PoTokenWebView failed; recreating", t)
            withContext(Dispatchers.Main) { runCatching { webPoTokenGenerator?.close() } }
            webPoTokenGenerator = null
            webPoTokenStreamingPot = null
            webPoTokenSessionId = null
            shouldRecreate = true
          }
        }
        if (shouldRecreate) {
          recreated = true
          if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Creating new PoTokenWebView (forceRecreate=$force)")
          withContext(Dispatchers.Main) { runCatching { webPoTokenGenerator?.close() } }
          // Clear before creating: if creation or the first mint fails, no
          // closed generator or stale token may remain bound to this
          // session for the next call to trip over.
          webPoTokenGenerator = null
          webPoTokenStreamingPot = null
          webPoTokenSessionId = null
          var fresh: PoTokenWebView? = null
          try {
            fresh = PoTokenWebView.getNewPoTokenGenerator(YTXTubeApplication.appContext)
            val streamingPot = fresh.generatePoToken(sessionId)
            webPoTokenGenerator = fresh
            webPoTokenSessionId = sessionId
            webPoTokenStreamingPot = streamingPot
          } catch (t: Throwable) {
            withContext(Dispatchers.Main) { runCatching { fresh?.close() } }
            throw t
          }
          if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Streaming poToken generated")
        }

        val playerPot = webPoTokenGenerator!!.generatePoToken(videoId)
        if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "poToken generated successfully")
        PoTokenResult(
          playerRequestPoToken = playerPot,
          streamingDataPoToken = webPoTokenStreamingPot!!,
        )
        }
      } catch (e: CancellationException) {
        throw e
      } catch (t: Throwable) {
        // One retry on a fresh WebView, but only when this attempt did
        // not already recreate it — otherwise a broken WebView would
        // loop. The lock is released before retrying.
        if (force || recreated) throw t
        Log.e(TAG, "Failed to obtain poToken, retrying", t)
        force = true
      }
    }
  }
}
