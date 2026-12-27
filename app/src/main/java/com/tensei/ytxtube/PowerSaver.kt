package com.tensei.ytxtube

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/**
 * Battery/heat saver: when the battery is low and not charging, Android
 * Battery Saver is on, or the device reports an elevated thermal status,
 * the app stops feed autoplay previews and swaps the expensive glass /
 * animation work for the cheaper fallbacks. Main-player quality and
 * playback are never touched.
 */
object PowerSaver {
    private const val KEY_ENABLED = "battery_heat_saver"
    private const val LOW_BATTERY_PERCENT = 20

    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null
    private var batteryLow = false
    private var powerSaveMode = false
    private var thermalElevated = false

    /** User switch, on by default. */
    var enabled by mutableStateOf(true)
        private set

    /** True while saver conditions hold and the switch is on. */
    var active by mutableStateOf(false)
        private set

    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        prefs = ctx.getSharedPreferences("playback", Context.MODE_PRIVATE)
        enabled = prefs?.getBoolean(KEY_ENABLED, true) ?: true

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_BATTERY_CHANGED -> updateBattery(intent)
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> updatePowerSaveMode()
                }
                recompute()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        // Sticky battery intent comes back as the return value.
        val sticky = runCatching {
            ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.getOrNull()
        sticky?.let { updateBattery(it) }
        updatePowerSaveMode()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val power = ctx.getSystemService(PowerManager::class.java)
            thermalElevated = (power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) >=
                PowerManager.THERMAL_STATUS_MODERATE
            runCatching {
                power?.addThermalStatusListener(ContextCompat.getMainExecutor(ctx)) { status ->
                    thermalElevated = status >= PowerManager.THERMAL_STATUS_MODERATE
                    recompute()
                }
            }
        }
        recompute()
    }

    fun set(on: Boolean) {
        enabled = on
        prefs?.edit()?.putBoolean(KEY_ENABLED, on)?.apply()
        recompute()
    }

    private fun updateBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        batteryLow = percent in 0..LOW_BATTERY_PERCENT && !charging
    }

    private fun updatePowerSaveMode() {
        val power = appContext?.getSystemService(PowerManager::class.java)
        powerSaveMode = power?.isPowerSaveMode == true
    }

    private fun recompute() {
        val next = enabled && (batteryLow || powerSaveMode || thermalElevated)
        if (next == active) return
        active = next
        GlassQuality.setSaverActive(next)
    }
}
