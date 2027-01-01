package com.tensei.ytxtube.potoken

import android.content.Context
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.annotation.MainThread
import androidx.collection.ArrayMap
import com.tensei.ytxtube.BuildConfig
import com.tensei.ytxtube.Net
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Headers.Companion.toHeaders
import okhttp3.RequestBody.Companion.toRequestBody

class PoTokenWebView
private constructor(
  context: Context,

  private val continuation: Continuation<PoTokenWebView>,
) {
  private val webView = WebView(context)
  private val scope = MainScope()
  private val poTokenContinuations =
    Collections.synchronizedMap(ArrayMap<String, Continuation<String>>())
  private val exceptionHandler = CoroutineExceptionHandler { _, t ->
    onInitializationErrorCloseAndCancel(t)
  }
  // Null until BotGuard result arrives; isExpired must not throw before that.
  @Volatile private var expirationInstant: Instant? = null
  // close() can be reached from several paths (init error on the JS bridge
  // thread, timeout cleanup, recreation); it must run its WebView teardown
  // exactly once, on the main thread.
  private val closed = AtomicBoolean(false)
  // The initialization continuation must be resumed exactly once: a late JS
  // error after a successful minter creation must not resume it again.
  private val continuationResumed = AtomicBoolean(false)


  init {
    val webViewSettings = webView.settings

    webViewSettings.javaScriptEnabled = true
    webViewSettings.userAgentString = USER_AGENT
    webViewSettings.blockNetworkLoads = true
    webViewSettings.allowFileAccess = false
    webViewSettings.allowContentAccess = false


    webView.addJavascriptInterface(this, JS_INTERFACE)

    webView.webChromeClient =
      object : WebChromeClient() {
        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
          val msg = m.message()
          if (com.tensei.ytxtube.BuildConfig.DEBUG) {
            when (m.messageLevel()) {
              ConsoleMessage.MessageLevel.ERROR -> Log.e(TAG, "JS: $msg")
              ConsoleMessage.MessageLevel.WARNING -> Log.w(TAG, "JS: $msg")
              else -> Log.d(TAG, "JS: $msg")
            }
          }

          if (msg.contains("Uncaught")) {
            val fmt = "\"$msg\", source: ${m.sourceId()} (${m.lineNumber()})"
            val exception = BadWebViewException(fmt)
            Log.e(TAG, "This WebView implementation is broken: $fmt")

            onInitializationErrorCloseAndCancel(exception)
            popAllPoTokenContinuations().forEach { (_, cont) ->
              cont.resumeWithException(exception)
            }
          }
          return super.onConsoleMessage(m)
        }
      }
  }

  




  private fun loadHtmlAndObtainBotguard() {
    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "loadHtmlAndObtainBotguard() called")

    scope.launch(exceptionHandler) {
      val html =
        withContext(Dispatchers.IO) {
          webView.context.assets.open("po_token.html").bufferedReader().use { it.readText() }
        }


      val data = html.replaceFirst("</script>", "\n$JS_INTERFACE.downloadAndRunBotguard()</script>")
      webView.loadDataWithBaseURL("https://www.youtube.com", data, "text/html", "utf-8", null)
    }
  }

  



  @JavascriptInterface
  fun downloadAndRunBotguard() {
    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "downloadAndRunBotguard() called")

    makeBotguardServiceRequest(
      "https://www.youtube.com/api/jnn/v1/Create",
      "[ \"$REQUEST_KEY\" ]",
    ) { responseBody ->
      val parsedChallengeData = parseChallengeData(responseBody)
      webView.evaluateJavascript(
        """try {
                    data = $parsedChallengeData
                    runBotGuard(data).then(function (result) {
                        this.webPoSignalOutput = result.webPoSignalOutput
                        $JS_INTERFACE.onRunBotguardResult(result.botguardResponse)
                    }, function (error) {
                        $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                    })
                } catch (error) {
                    $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                }""",
        null
      )
    }
  }

  



  @JavascriptInterface
  fun onJsInitializationError(error: String) {
    if (BuildConfig.DEBUG) {
      Log.e(TAG, "Initialization error from JavaScript: $error")
    }
    onInitializationErrorCloseAndCancel(buildExceptionForJsError(error))
  }

  



  @JavascriptInterface
  fun onRunBotguardResult(botguardResponse: String) {
    makeBotguardServiceRequest(
      "https://www.youtube.com/api/jnn/v1/GenerateIT",
      "[ \"$REQUEST_KEY\", ${org.json.JSONObject.quote(botguardResponse)} ]",
    ) { responseBody ->
      try {
        val (integrityToken, expirationTimeInSeconds) = parseIntegrityTokenData(responseBody)
        if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Parsed integrity token, expires in $expirationTimeInSeconds sec")


        expirationInstant =
          Instant.now().plusSeconds(expirationTimeInSeconds).minus(10, ChronoUnit.MINUTES)


        if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Evaluating createPoTokenMinter JavaScript...")
        webView.evaluateJavascript(
          """try {
                        console.log('[JS] Setting integrityToken and calling createPoTokenMinter...');
                        this.integrityToken = $integrityToken
                        console.log('[JS] integrityToken set, now calling createPoTokenMinter...');
                        createPoTokenMinter(webPoSignalOutput, integrityToken).then(function() {
                            console.log('[JS] createPoTokenMinter .then() resolved!');
                            $JS_INTERFACE.onMinterCreated()
                        }).catch(function(error) {
                            console.log('[JS] createPoTokenMinter .catch() error: ' + error);
                            $JS_INTERFACE.onJsInitializationError(error + "\n" + (error.stack || ''))
                        })
                    } catch (error) {
                        console.log('[JS] createPoTokenMinter SYNC error: ' + error);
                        $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                    }""",
          null
        )
      } catch (e: Exception) {
        Log.e(TAG, "Failed to parse integrity token data: ${e.message}", e)
        onInitializationErrorCloseAndCancel(
          PoTokenException("parseIntegrityTokenData failed: ${e.message}")
        )
      }
    }
  }


  @JavascriptInterface
  fun onMinterCreated() {
    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "poToken minter created successfully, initialization complete")
    if (continuationResumed.compareAndSet(false, true)) {
      continuation.resume(this)
    }
  }



  suspend fun generatePoToken(identifier: String): String {
    return withContext(Dispatchers.Main) {
      suspendCancellableCoroutine { cont ->
        if (BuildConfig.DEBUG) Log.d(TAG, "generatePoToken() called")
        // Nonce key per mint: concurrent mints for the same identifier
        // (or different ones) must not overwrite each other's
        // continuation, and the JS closure captures the key locally
        // instead of reading a shared global at callback time, which
        // could resume the wrong mint with another identifier's token.
        val key = identifier + "\u0000" + java.util.UUID.randomUUID()
        addPoTokenEmitter(key, cont)
        cont.invokeOnCancellation { poTokenContinuations.remove(key, cont) }
        // Closed before/while registering: close() already popped every
        // continuation it could see, so one registered after that pop
        // would wait forever on a destroyed WebView. close() sets
        // `closed` before popping, so checking after registering closes
        // the race: either close() pops (and fails) this continuation,
        // or this check sees closed and fails it here. pop returns the
        // continuation only if close() did not already claim it.
        if (closed.get()) {
          popPoTokenContinuation(key)?.resumeWithException(
            PoTokenException("PoTokenWebView closed")
          )
          return@suspendCancellableCoroutine
        }
        val quotedKey = org.json.JSONObject.quote(key)
        webView.evaluateJavascript(
          """(function(key) {
                    try {
                        var u8Identifier = ${stringToU8(identifier)};
                        obtainPoToken(u8Identifier).then(function(poTokenU8) {
                            $JS_INTERFACE.onObtainPoTokenResult(key, poTokenU8.join(","));
                        }).catch(function(error) {
                            $JS_INTERFACE.onObtainPoTokenError(key, error + "\n" + (error.stack || ''));
                        });
                    } catch (error) {
                        $JS_INTERFACE.onObtainPoTokenError(key, error + "\n" + error.stack);
                    }
                  })($quotedKey)""",
          null
        )
      }
    }
  }

  



  @JavascriptInterface
  fun onObtainPoTokenError(identifier: String, error: String) {
    if (BuildConfig.DEBUG) {
      Log.e(TAG, "obtainPoToken error from JavaScript: $error")
    }
    popPoTokenContinuation(identifier)?.resumeWithException(buildExceptionForJsError(error))
  }

  



  @JavascriptInterface
  fun onObtainPoTokenResult(identifier: String, poTokenU8: String) {
    val poToken =
      try {
        u8ToBase64(poTokenU8)
      } catch (t: Throwable) {
        popPoTokenContinuation(identifier)?.resumeWithException(t)
        return
      }

    if (com.tensei.ytxtube.BuildConfig.DEBUG) Log.d(TAG, "Generated poToken")
    popPoTokenContinuation(identifier)?.resume(poToken)
  }

  val isExpired: Boolean
    get() = expirationInstant?.let { Instant.now().isAfter(it) } ?: true



  private fun addPoTokenEmitter(identifier: String, continuation: Continuation<String>) {
    poTokenContinuations[identifier] = continuation
  }

  private fun popPoTokenContinuation(identifier: String): Continuation<String>? {
    return poTokenContinuations.remove(identifier)
  }

  private fun popAllPoTokenContinuations(): Map<String, Continuation<String>> {
    // Collections.synchronizedMap only synchronizes single operations:
    // toMap() iterates the entry set, and a concurrent add/remove from
    // the JS bridge thread during that iteration can throw
    // ConcurrentModificationException or lose a continuation (its mint
    // would hang until the caller timeout). Snapshot + clear must be
    // atomic under the map's own mutex (the map itself).
    synchronized(poTokenContinuations) {
      val result = poTokenContinuations.toMap()
      poTokenContinuations.clear()
      return result
    }
  }



  private fun makeBotguardServiceRequest(
    url: String,
    data: String,
    handleResponseBody: (String) -> Unit,
  ) {
    scope.launch(exceptionHandler) {
      val requestBuilder =
        okhttp3.Request.Builder()
          .post(data.toRequestBody())
          .headers(
            mapOf(
                "User-Agent" to USER_AGENT,
                "Accept" to "application/json",
                "Content-Type" to "application/json+protobuf",
                "x-goog-api-key" to GOOGLE_API_KEY,
                "x-user-agent" to "grpc-web-javascript/0.1",
              )
              .toHeaders()
          )
          .url(url)
      val outcome =
        withContext(Dispatchers.IO) {
          httpClient.newCall(requestBuilder.build()).execute().use { response ->
            val httpCode = response.code
            if (httpCode != 200) {
              Result.failure(PoTokenException("Invalid response code: $httpCode"))
            } else {
              val source = response.body?.source()
              if (source == null) {
                Result.failure(PoTokenException("Empty BotGuard response"))
              } else {
                val maxBytes = 1024L * 1024L
                source.request(maxBytes + 1)
                if (source.buffer.size > maxBytes) {
                  Result.failure(PoTokenException("BotGuard response too large"))
                } else {
                  Result.success(source.buffer.readString(Charsets.UTF_8))
                }
              }
            }
          }
        }
      outcome
        .onSuccess { handleResponseBody(it) }
        .onFailure { onInitializationErrorCloseAndCancel(it) }
    }
  }

  private fun onInitializationErrorCloseAndCancel(error: Throwable) {
    close()
    if (continuationResumed.compareAndSet(false, true)) {
      continuation.resumeWithException(error)
    }
  }

  /**
   * Idempotent teardown, safe to call from any thread: JS-interface
   * callbacks arrive on the JavaBridge thread, but WebView methods must
   * run on the main thread, so the view teardown is posted there when
   * needed. Continuations are failed immediately so no caller hangs
   * waiting for a destroyed WebView.
   */
  fun close() {
    if (!closed.compareAndSet(false, true)) return
    scope.cancel()
    popAllPoTokenContinuations().values.forEach { cont ->
      runCatching { cont.resumeWithException(PoTokenException("PoTokenWebView closed")) }
    }
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
      destroyWebView()
    } else {
      webView.post { destroyWebView() }
    }
  }

  @MainThread
  private fun destroyWebView() {
    webView.clearHistory()
    webView.clearCache(true)
    webView.loadUrl("about:blank")
    webView.onPause()
    webView.removeAllViews()
    webView.destroy()
  }


  companion object {
    private const val TAG = "PoTokenWebView"
    private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
    private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
    private const val USER_AGENT =
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3"
    private const val JS_INTERFACE = "PoTokenWebView"

    private val httpClient by lazy { Net.client }

    suspend fun getNewPoTokenGenerator(context: Context): PoTokenWebView {
      return withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
          val potWv = PoTokenWebView(context, cont)
          // If creation is cancelled (e.g. the caller's timeout) before the
          // minter is ready, tear the half-built WebView down instead of
          // leaking it with nobody holding a reference.
          cont.invokeOnCancellation { potWv.close() }
          potWv.loadHtmlAndObtainBotguard()
        }
      }
    }
  }
}
