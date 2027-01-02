package com.tensei.ytxtube

import android.app.Application
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.ImageResult
import com.tensei.ytxtube.potoken.PoTokenGenerator
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor

/**
 * Device memory class, read once from ActivityManager. Shared by the playback
 * buffer ladder, Coil, StreamCache and storyboards so every cap agrees on
 * what "low-RAM" means. Falls back to a generous class if unavailable.
 */
internal object DeviceMemory {
    val memoryClassMb: Int by lazy {
        runCatching {
            val am = YTXTubeApplication.appContext
                .getSystemService(android.app.ActivityManager::class.java)
            am?.memoryClass ?: 512
        }.getOrDefault(512)
    }
    val isLowRam: Boolean by lazy {
        runCatching {
            val am = YTXTubeApplication.appContext
                .getSystemService(android.app.ActivityManager::class.java)
            am?.isLowRamDevice == true || (am?.memoryClass ?: 512) <= 192
        }.getOrDefault(false)
    }
}

class YTXTubeApplication : Application(), ImageLoaderFactory {

    companion object {
        lateinit var appContext: Context
            private set

        @Volatile
        private var poToken: PoTokenGenerator? = null
        @Volatile
        private var poTokenPrewarmed = false

        /** One-time background prewarm, deferred until first browse/play intent. */
        fun prewarmPoToken() {
            if (poTokenPrewarmed) return
            poTokenPrewarmed = true
            poToken?.initialize()
        }
    }

    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
        TvMode.init(this)
        LanguageSettings.init(this)
        GlassQuality.init(this)
        GlassSettings.init(this)
        NetworkSpeed.init(this)
        PlaybackBandwidth.init(this)
        NewPipe.init(NewPipeDownloader.instance)


        // Lazy PoToken: no WebView/BotGuard work at cold start. The
        // provider mints on first extraction; prewarmPoToken() is
        // called once browsing actually starts (StreamCache prefetch).
        val poTokenGenerator = PoTokenGenerator()
        poToken = poTokenGenerator
        YoutubeStreamExtractor.setPoTokenProvider(YtxPoTokenProvider(poTokenGenerator))


        // NewPipeExtractor 0.27 removed the iOS client (PoToken no longer
        // generatable for it); extraction uses WEB + PoToken provider.
        HdrItags.install()
        ThemeSettings.init(this)
        // HdrSupport.init enumerates every codec; it runs on the bg-init
        // thread below instead of blocking cold start here.
        QualityPreference.init(this)
        PlaybackSpeed.init(this)
        PlaybackPresets.init(this)
        AudioOnly.init(this)
        AudioTrackPreference.init(this)
        CaptionPreference.init(this)
        VideoGestureSettings.init(this)
        PlayerControlSettings.init(this)
        PipSettings.init(this)
        MiniPlayerSettings.init(this)
        ShortsSuggestionSettings.init(this)
        SmartQualitySettings.init(this)
        DownloadSettings.init(this)
        PowerSaver.init(this)
        SessionStore.init(this)
        ResumeStore.init(this)
        HiddenStore.init(this)
        QueueStore.init(this)
        Account.init(this)
        // Cold start: not needed for the first frame; init off the main
        // thread. Each is idempotent and first use happens well after start.
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runCatching {
                HdrSupport.init(this)
                // QualityPreference.init already ran on the main thread, where
                // its HDR default read HdrSupport.isSupported as false.
                // Re-reading it now picks up the detected support; every
                // QualityPreference setter persists to prefs first, so this
                // re-read cannot lose a change made in the meantime.
                QualityPreference.init(this)
            }
            runCatching { NewVideoAlerts.init(this) }
            runCatching { SponsorBlock.init(this) }
            runCatching { SearchHistory.init(this) }
            runCatching { Downloads.init(this) }
        }, "ytx-bg-init").start()

        getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : android.net.ConnectivityManager.NetworkCallback() {
                @Volatile private var last: android.net.Network? = null
                override fun onAvailable(network: android.net.Network) {
                    if (last != null && last != network) StreamCache.invalidateAll()
                    last = network
                    Downloads.onNetworkChanged()
                }

                override fun onCapabilitiesChanged(
                    network: android.net.Network,
                    caps: android.net.NetworkCapabilities,
                ) {
                    Downloads.onNetworkChanged()
                }
            },
        )
    }


    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Storyboard bitmaps are pure cache: drop them at the first sign of
        // pressure. Coil's memory cache goes too once pressure is critical
        // or the app is backgrounded; thumbnails simply re-decode from disk.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) ScrubStoryboards.trimMemory()
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
        }
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        // Crossfade is pure animation work per thumbnail; skip it when the
        // device is low-RAM or in a battery/thermal saver state. The loader
        // is built once, so a builder-level crossfade would freeze whatever
        // PowerSaver state held at first use; this interceptor re-reads the
        // state per request instead, so entering/leaving saver mode takes
        // effect on the next thumbnail without touching any call site.
        .components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    val durationMs = if (DeviceMemory.isLowRam || PowerSaver.active) 0 else 120
                    return chain.proceed(chain.request.newBuilder().crossfade(durationMs).build())
                }
            })
        }
        .respectCacheHeaders(false)
        .okHttpClient { Net.imageClient }
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(if (DeviceMemory.isLowRam) 0.11 else 0.19)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("image_cache"))
                .maxSizeBytes(if (DeviceMemory.isLowRam) 25L * 1024 * 1024 else 50L * 1024 * 1024)
                .build()
        }
        .build()
}
