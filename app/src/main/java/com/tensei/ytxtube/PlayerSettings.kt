package com.tensei.ytxtube

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

object PlayerControlSettings {
    private const val KEY_ENABLED = "show_quick_speed_quality"
    private var prefs: SharedPreferences? = null

    var showQuickControls by mutableStateOf(true)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        showQuickControls = prefs?.getBoolean(KEY_ENABLED, true) ?: true
    }

    fun set(on: Boolean) {
        showQuickControls = on
        prefs?.edit()?.putBoolean(KEY_ENABLED, on)?.apply()
    }
}

object PipSettings {
    private const val KEY_ENABLED = "app_pip_enabled"
    private var prefs: SharedPreferences? = null

    var enabled by mutableStateOf(true)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        enabled = prefs?.getBoolean(KEY_ENABLED, true) ?: true
    }

    fun set(on: Boolean) {
        enabled = on
        prefs?.edit()?.putBoolean(KEY_ENABLED, on)?.apply()
    }
}

object MiniPlayerSettings {
    private const val KEY_USE_LIQUID = "use_liquid_mini_player"
    private var prefs: SharedPreferences? = null

    var useLiquidMiniPlayer by mutableStateOf(false)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        useLiquidMiniPlayer = prefs?.getBoolean(KEY_USE_LIQUID, false) ?: false
    }

    fun set(on: Boolean) {
        useLiquidMiniPlayer = on
        prefs?.edit()?.putBoolean(KEY_USE_LIQUID, on)?.apply()
    }
}

/** #40: whether Shorts are suggested at all (Shorts tab in the bottom bar). */
object ShortsSuggestionSettings {
    private const val KEY_ENABLED = "shorts_suggestions"
    private var prefs: SharedPreferences? = null

    var enabled by mutableStateOf(true)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        enabled = prefs?.getBoolean(KEY_ENABLED, true) ?: true
    }

    fun set(on: Boolean) {
        enabled = on
        prefs?.edit()?.putBoolean(KEY_ENABLED, on)?.apply()
    }
}

object SmartQualitySettings {
    private const val KEY_WIFI_MAX = "wifi_max_height"
    private const val KEY_MOBILE_MAX = "mobile_max_height"
    private var prefs: SharedPreferences? = null

    var wifiMaxHeight by mutableStateOf(2160)
        private set
    var mobileMaxHeight by mutableStateOf(480)
        private set

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("playback", Context.MODE_PRIVATE)
        wifiMaxHeight = prefs?.getInt(KEY_WIFI_MAX, 2160) ?: 2160
        mobileMaxHeight = prefs?.getInt(KEY_MOBILE_MAX, 480) ?: 480
    }

    fun setWifiMax(height: Int) {
        wifiMaxHeight = height
        prefs?.edit()?.putInt(KEY_WIFI_MAX, height)?.apply()
    }

    fun setMobileMax(height: Int) {
        mobileMaxHeight = height
        prefs?.edit()?.putInt(KEY_MOBILE_MAX, height)?.apply()
    }
}

object DownloadSettings {
    private const val KEY_WIFI_ONLY = "downloads_wifi_only"
    private var prefs: SharedPreferences? = null

    private val wifiOnlyState = mutableStateOf(false)
    val wifiOnly: Boolean get() = wifiOnlyState.value

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        wifiOnlyState.value = prefs?.getBoolean(KEY_WIFI_ONLY, false) ?: false
    }

    fun setWifiOnly(on: Boolean) {
        wifiOnlyState.value = on
        prefs?.edit()?.putBoolean(KEY_WIFI_ONLY, on)?.apply()
    }
}
