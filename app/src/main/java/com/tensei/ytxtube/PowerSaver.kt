package com.tensei.ytxtube

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
    private const val LOW_BATTERY_PERCENT = 20

    private var appContext: Context? = null
    private var batteryLow = false
    private var powerSaveMode = false
    private var thermalElevated = false

    // Always on (no settings switch): the saver simply reacts to
    // battery/thermal conditions whenever they hold.
    /** True while saver conditions hold. */
    var active by mutableStateOf(false)
        private set

    /** Severe+ thermal status: prefetch stops entirely (see Shorts). */
    var thermalSevere by mutableStateOf(false)
        private set

    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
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
            val initial = power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
            thermalElevated = initial >= PowerManager.THERMAL_STATUS_MODERATE
            thermalSevere = initial >= PowerManager.THERMAL_STATUS_SEVERE
            runCatching {
                power?.addThermalStatusListener(ContextCompat.getMainExecutor(ctx)) { status ->
                    thermalElevated = status >= PowerManager.THERMAL_STATUS_MODERATE
                    thermalSevere = status >= PowerManager.THERMAL_STATUS_SEVERE
                    recompute()
                }
            }
        }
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
        val next = batteryLow || powerSaveMode || thermalElevated
        if (next == active) return
        active = next
        GlassQuality.setSaverActive(next)
    }
}
