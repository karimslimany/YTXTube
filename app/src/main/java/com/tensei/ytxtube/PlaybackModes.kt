package com.tensei.ytxtube

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt








object PlaybackSpeed {
    const val MIN = 0.25f
    const val MAX = 3f
    const val STEP = 0.05f

    val LAST_STEP = ((MAX - MIN) / STEP).roundToInt()

    private const val KEY_REMEMBER = "speed_remember"
    private const val KEY_SPEED = "speed_saved"
    private var prefs: SharedPreferences? = null

    var remember by mutableStateOf(false)
        private set

    var saved by mutableFloatStateOf(1f)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        remember = prefs?.getBoolean(KEY_REMEMBER, false) == true
        saved = snap(floatPref(KEY_SPEED, 1f))
    }


    val forNewVideo: Float get() = if (remember) saved else 1f

    fun forChannel(channel: String?): Float? =
        channel?.takeIf { it.isNotBlank() }
            ?.let { floatPref("channel_speed_" + it.lowercase(), 0f) }
            ?.takeIf { it > 0f }?.let { snap(it) }

    /** Reads a Float pref even if an old backup stored it as an Int. */
    private fun floatPref(key: String, fallback: Float): Float {
        val raw = prefs?.all?.get(key) ?: return fallback
        val value = (raw as? Number)?.toFloat() ?: return fallback
        if (raw is Int) prefs?.edit()?.putFloat(key, value)?.apply()
        return value
    }

    fun saveForChannel(channel: String?, speed: Float) {
        val key = channel?.takeIf { it.isNotBlank() }?.lowercase() ?: return
        prefs?.edit()?.putFloat("channel_speed_$key", snap(speed))?.apply()
    }

    fun setRemember(on: Boolean, current: Float) {
        remember = on
        saved = snap(current)
        persist()
    }

    fun save(speed: Float) {
        saved = snap(speed)
        persist()
    }

    private fun persist() {
        prefs?.edit()?.putBoolean(KEY_REMEMBER, remember)?.putFloat(KEY_SPEED, saved)?.apply()
    }

    fun step(speed: Float) = ((speed - MIN) / STEP).roundToInt().coerceIn(0, LAST_STEP)

    fun atStep(step: Int) = ((MIN + step * STEP) * 100f).roundToInt() / 100f
    fun snap(speed: Float) = atStep(step(speed))
    fun isNormal(speed: Float) = abs(speed - 1f) < STEP / 2


    fun label(speed: Float): String =
        String.format(Locale.US, "%.2f", snap(speed)).trimEnd('0').trimEnd('.')
}






/**
 * Player presets the viewer sets once and expects every later video — and
 * the next app launch — to honour: autoplay on/off (the autoplay "lock"),
 * loop, and the video aspect mode. These used to live only in PlayerState,
 * so turning autoplay off lasted until the app process died and the next
 * launch silently turned it back on.
 */
object PlaybackPresets {
    private const val KEY_AUTOPLAY = "autoplay_enabled"
    private const val KEY_LOOP = "loop_enabled"
    private const val KEY_ASPECT = "aspect_mode"
    private const val KEY_SHUFFLE = "shuffle_enabled"
    private var prefs: SharedPreferences? = null

    var autoPlayEnabled by mutableStateOf(true)
        private set
    var loopEnabled by mutableStateOf(false)
        private set
    var aspectMode by mutableStateOf(VideoAspectMode.FIT)
        private set
    var shuffleEnabled by mutableStateOf(false)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        autoPlayEnabled = prefs?.getBoolean(KEY_AUTOPLAY, true) ?: true
        loopEnabled = prefs?.getBoolean(KEY_LOOP, false) == true
        aspectMode = runCatching {
            VideoAspectMode.valueOf(prefs?.getString(KEY_ASPECT, null) ?: VideoAspectMode.FIT.name)
        }.getOrDefault(VideoAspectMode.FIT)
        shuffleEnabled = prefs?.getBoolean(KEY_SHUFFLE, false) == true
    }

    fun setAutoPlay(on: Boolean) {
        autoPlayEnabled = on
        prefs?.edit()?.putBoolean(KEY_AUTOPLAY, on)?.apply()
    }

    fun setLoop(on: Boolean) {
        loopEnabled = on
        prefs?.edit()?.putBoolean(KEY_LOOP, on)?.apply()
    }

    fun setShuffle(on: Boolean) {
        shuffleEnabled = on
        prefs?.edit()?.putBoolean(KEY_SHUFFLE, on)?.apply()
    }

    fun saveAspectMode(mode: VideoAspectMode) {
        aspectMode = mode
        prefs?.edit()?.putString(KEY_ASPECT, mode.name)?.apply()
    }
}

object AudioOnly {
    private const val KEY = "audio_only"
    private var prefs: SharedPreferences? = null

    var enabled by mutableStateOf(false)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        enabled = prefs?.getBoolean(KEY, false) == true
    }

    fun set(on: Boolean) {
        enabled = on
        prefs?.edit()?.putBoolean(KEY, on)?.apply()
    }

    fun toggle() = set(!enabled)
}
