package com.tensei.ytxtube

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

/**
 * One bandwidth meter shared by the main player and the Shorts player.
 *
 * [DefaultBandwidthMeter] learns the real download throughput from the bytes ExoPlayer
 * actually fetches, which is the only trustworthy signal for "what can this connection
 * sustain right now". The [ConnectivityManager] link speed is just a link-layer ceiling:
 * on Wi-Fi it often reports hundreds of megabits while the internet connection behind it
 * is far slower.
 *
 * The last measured estimate is persisted and reused as the next session's starting
 * point, so a connection that proved it can feed 1080p does not restart every video
 * (and every Short) from a low guess and climb again. A wide sliding window keeps one
 * slow segment from poisoning the estimate.
 */
@OptIn(UnstableApi::class)
object PlaybackBandwidth {
    private const val DEFAULT_INITIAL_BPS = 3_500_000L
    private const val MIN_INITIAL_BPS = 1_000_000L
    private const val MAX_INITIAL_BPS = 16_000_000L
    private const val PREFS = "playback_bandwidth"
    private const val KEY_ESTIMATE_BPS = "estimate_bps"

    @Volatile
    private var meter: DefaultBandwidthMeter? = null

    @Volatile
    private var generation: Int = 0

    fun init(context: Context) {
        get(context.applicationContext)
    }

    fun get(): BandwidthMeter = get(YTXTubeApplication.appContext)

    private fun get(context: Context): DefaultBandwidthMeter {
        meter?.let { return it }
        synchronized(this) {
            meter?.let { return it }
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // Defensive: a backup imported by an older build may have
            // stored this Long as an Int; getLong would crash every launch.
            val rawStored = prefs.all[KEY_ESTIMATE_BPS]
            val stored = (rawStored as? Number)?.toLong() ?: 0L
            if (rawStored is Int) {
                prefs.edit().putLong(KEY_ESTIMATE_BPS, stored).apply()
            }
            val initial = if (stored > 0L) {
                stored.coerceIn(MIN_INITIAL_BPS, MAX_INITIAL_BPS)
            } else {
                DEFAULT_INITIAL_BPS
            }
            val built = DefaultBandwidthMeter.Builder(context)
                .setInitialBitrateEstimate(initial)
                .setSlidingWindowMaxWeight(4_000)
                .setResetOnNetworkTypeChange(true)
                .build()
            var lastSavedAt = 0L
            val listenerGen = generation
            built.addEventListener(
                Handler(Looper.getMainLooper()),
                BandwidthMeter.EventListener { _, _, bitrateEstimate ->
                    val now = System.currentTimeMillis()
                    if (listenerGen == generation && bitrateEstimate > 0L && now - lastSavedAt > 10_000L) {
                        lastSavedAt = now
                        prefs.edit().putLong(KEY_ESTIMATE_BPS, bitrateEstimate).apply()
                    }
                },
            )
            meter = built
            return built
        }
    }

    /** Current downstream estimate in kbps, including the initial estimate before any sample. */
    fun measuredKbps(): Int {
        val bps = meter?.bitrateEstimate ?: 0L
        return (bps / 1000L).toInt().coerceAtLeast(0)
    }

    fun reset(context: Context = YTXTubeApplication.appContext) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ESTIMATE_BPS)
            .apply()
        synchronized(this) {
            generation += 1
            meter = null
        }
    }
}
