package com.tensei.ytxtube

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Small, dependency-free bandwidth estimate for the "Auto" quality mode.
 *
 * [ConnectivityManager] exposes the downstream link speed of the active network
 * (Wi-Fi, cellular, Ethernet). That is a good enough ceiling for choosing the
 * first rendition: slow links start low instead of stalling on a 4K stream,
 * while fast links still get the highest available quality.
 */
object NetworkSpeed {
    @Volatile
    private var manager: ConnectivityManager? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var cachedKbps: Int = 0

    @Volatile
    private var cachedAt: Long = 0L

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        refresh(force = true)
        runCatching {
            manager?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refresh(force = true).let { }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    refresh(force = true).let { }
                override fun onLost(network: Network) = refresh(force = true).let { }
            })
        }
    }

    fun refresh(force: Boolean = false): Int {
        val now = System.currentTimeMillis()
        if (!force && now - cachedAt < 15_000L) return cachedKbps

        val cm = manager ?: return cachedKbps
        val kbps = runCatching {
            val network = cm.activeNetwork ?: return@runCatching 0
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching 0
            caps.linkDownstreamBandwidthKbps
        }.getOrDefault(0)

        cachedKbps = kbps
        cachedAt = now
        return cachedKbps
    }

    /**
     * Downstream bitrate the player may spend while leaving room for audio, caption
     * requests and normal network jitter. Measured throughput wins; the link speed is
     * only used as a ceiling (and as a fallback before the player has sampled anything).
     */
    fun sustainableKbps(): Int {
        val link = refresh()
        val measured = PlaybackBandwidth.measuredKbps()
        // Measured throughput wins outright. The link-layer figure is NOT a ceiling:
        // on cellular it routinely reports 1-3 Mbps on connections that actually
        // sustain far more, and capping by it pinned playback at 360p/480p while
        // the original app used the real throughput. Link speed is only a fallback
        // before anything has been measured.
        val raw = when {
            measured > 0 -> measured
            link > 0 -> minOf(link, LINK_ONLY_CAP_KBPS)
            else -> UNKNOWN_KBPS
        }
        return (raw * HEADROOM).toInt().coerceAtLeast(MIN_BUDGET_KBPS)
    }

    /**
     * Highest rendition whose typical bitrate fits the sustainable budget. When even the
     * lowest rung does not fit, the caller should fall back to the lowest available
     * rendition rather than the highest: starting on a stream the connection cannot feed
     * is exactly the buffering this estimate exists to prevent.
     */
    fun sustainableHeight(): Int {
        val budget = sustainableKbps()
        val base = TIER_KBPS.entries.lastOrNull { it.value <= budget }?.key ?: 144
        val cap = if (isOnMobileData()) {
            SmartQualitySettings.mobileMaxHeight
        } else {
            SmartQualitySettings.wifiMaxHeight
        }
        return minOf(base, cap)
    }

    /** Typical YouTube bitrate for a rendition, used when the extractor exposes none. */
    fun typicalKbps(height: Int): Int {
        val nearest = TIER_KBPS.keys.minByOrNull { kotlin.math.abs(it - height) } ?: 720
        return TIER_KBPS[nearest] ?: 3_000
    }

    fun recommendedHeight(): Int = sustainableHeight()

    /**
     * True only when traffic actually rides mobile data right now.
     *
     * This must NOT use [ConnectivityManager.isActiveNetworkMetered]: that flag
     * reflects a user/system "metered" marking, not the transport. Karim's
     * Wi-Fi is marked metered while his mobile data is not, so the 480p cap
     * applied on Wi-Fi and lifted on data — exactly inverted. What matters is
     * the transport of the active/default network (the one carrying traffic),
     * so Wi-Fi + data both switched on still counts as Wi-Fi.
     */
    fun isOnMobileData(): Boolean = runCatching {
        val cm = manager ?: return@runCatching false
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        isCellular(cm, caps)
    }.getOrDefault(false)

    private fun isCellular(cm: ConnectivityManager, caps: NetworkCapabilities): Boolean {
        // Judge a VPN by the network underneath it, not by the tunnel.
        // getUnderlyingNetworks() is a system API, so instead look at the
        // other internet networks: Wi-Fi/Ethernet underneath means the
        // tunnel rides Wi-Fi even if mobile data is also switched on.
        val underneath = if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
                .filter {
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                }
        } else {
            emptyList()
        }
        return isCellularTransport(
            hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            hasEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            underneathWifiOrEthernet = underneath.any {
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            },
            underneathCellular = underneath.any {
                it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            },
            meteredFallback = cm.isActiveNetworkMetered,
        )
    }

    /** Pure transport decision behind [isOnMobileData]; unit-tested. */
    internal fun isCellularTransport(
        hasWifi: Boolean,
        hasEthernet: Boolean,
        hasCellular: Boolean,
        hasVpn: Boolean,
        underneathWifiOrEthernet: Boolean,
        underneathCellular: Boolean,
        meteredFallback: Boolean,
    ): Boolean = when {
        // Wi-Fi/Ethernet carrying traffic wins even if data is also on.
        hasWifi || hasEthernet -> false
        hasCellular -> true
        hasVpn -> when {
            underneathWifiOrEthernet -> false
            underneathCellular -> true
            else -> meteredFallback
        }
        else -> false
    }

    /**
     * The user's max-quality cap for the current network. Defaults keep
     * the confirmed behaviour: Wi-Fi full quality (2160), mobile data
     * 480 while the mobile-cap toggle is on; the Smart Quality values
     * now actually bound playback instead of only feeding diagnostics.
     */
    fun currentCapHeight(): Int = when {
        !isOnMobileData() -> SmartQualitySettings.wifiMaxHeight
        QualityPreference.mobileCapEnabled -> SmartQualitySettings.mobileMaxHeight
        else -> 2160
    }

    /**
     * Shorts only: the mobile 480p cap lifts when the measured sustainable
     * estimate proves the cellular link can feed a higher ladder. The
     * threshold sits above the bandwidth meter's initial estimate
     * (3.5 Mbps, ~3,150 kbps sustainable), so an unknown/unmeasured link
     * keeps the cap; only a genuinely measured fast link lifts it.
     * Long videos keep the cap regardless.
     */
    fun shortsMobileCapLifted(): Boolean =
        shortsCapLifted(isOnMobileData(), sustainableKbps())

    /** Pure decision behind [shortsMobileCapLifted]; unit-testable. */
    internal fun shortsCapLifted(onMobileData: Boolean, sustainableKbps: Int): Boolean =
        onMobileData && sustainableKbps > SHORTS_CAP_LIFT_KBPS

    /** 480p ceiling applied only on mobile data when the user enabled it. */
    internal fun cappedHeight(maxHeight: Int, mobileCapEnabled: Boolean, onMobileData: Boolean): Int =
        if (mobileCapEnabled && onMobileData) minOf(maxHeight, 480) else maxHeight

    fun labelFor(height: Int): String = when {
        height >= 2160 -> "4K"
        height >= 1440 -> "QHD"
        height >= 1080 -> "Full HD"
        height >= 720 -> "HD"
        height <= 240 -> "Data saver"
        else -> "${height}p"
    }

    private const val HEADROOM = 0.9f
    private const val UNKNOWN_KBPS = 8_000
    private const val LINK_ONLY_CAP_KBPS = 20_000
    private const val MIN_BUDGET_KBPS = 300
    private const val SHORTS_CAP_LIFT_KBPS = 4_000

    private val TIER_KBPS = linkedMapOf(
        144 to 120,
        240 to 300,
        360 to 700,
        480 to 1_400,
        720 to 2_800,
        1080 to 5_000,
        1440 to 10_000,
        2160 to 20_000,
        4320 to 45_000,
    )
}
