package com.tensei.ytxtube

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.lang.ref.WeakReference

/**
 * Display refresh-rate management for battery (user report 2027-01-01:
 * the panel stayed at 90Hz through full-video playback while the
 * official app drops to 60Hz after a while).
 *
 * The window previously carried no refresh preference at all, so the
 * panel simply stayed at its high rate whenever anything kept frames
 * coming. Now, while video is actually playing and the user is not
 * interacting, the window asks for a content-matched rate (60Hz for
 * everything up to 60fps) through both `preferredRefreshRate` and a
 * same-resolution `preferredDisplayModeId`, plus a frame-rate hint on
 * the shared video surface (API 30+). Any touch restores the panel's
 * full rate immediately for smooth scrolling/gestures; the cap
 * re-applies only after a few idle seconds of continued playback.
 *
 * Nothing here fights the user's system setting: a preference of 0
 * (the restore state) is exactly "no preference", and on a 60Hz panel
 * the cap is a no-op.
 */

/** Who is asking for a playback cap; the strictest cap wins. */
enum class RefreshCapSource { VIDEO, SHORTS }

/**
 * Cap (Hz) for playing content at [fps], or 0 for "no cap".
 * Unknown fps and everything up to 60fps caps at 60 — 24/25/30fps
 * content is presented on a 60Hz cadence like the official app, and
 * 48/50/60fps needs no more. Higher-frame-rate content keeps the
 * panel free unless the battery saver is active.
 */
internal fun playbackCapHz(fps: Float, powerSaver: Boolean): Float {
    if (powerSaver) return 60f
    if (fps <= 0f || fps.isNaN()) return 60f
    return if (fps <= 60.5f) 60f else 0f
}

/** One display mode, flattened for the pure picker below. */
internal data class DisplayModeInfo(
    val id: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

/**
 * Mode id to request for [capHz]: the fastest same-resolution mode at
 * or under the cap, or 0 (no preference) when uncapped, when the
 * panel has nothing faster than the cap anyway, or when no
 * same-resolution mode fits (never trade resolution for refresh).
 */
internal fun pickDisplayModeId(
    modes: List<DisplayModeInfo>,
    currentWidth: Int,
    currentHeight: Int,
    capHz: Float,
): Int {
    if (capHz <= 0f) return 0
    val sameResolution = modes.filter { it.width == currentWidth && it.height == currentHeight }
    if (sameResolution.none { it.refreshRate > capHz + 0.5f }) return 0
    return sameResolution
        .filter { it.refreshRate <= capHz + 0.5f }
        .maxByOrNull { it.refreshRate }
        ?.id ?: 0
}

/**
 * Main-player position poll interval. The 500ms tick only has to feel
 * live while controls are up or captions are tracking; with controls
 * hidden and no captions the only readers are the thin progress line
 * and session saving, so 1s is indistinguishable and halves the
 * main-looper wakeups (and recompositions) through a long video.
 */
internal fun positionPollMs(
    powerSaver: Boolean,
    controlsVisible: Boolean,
    captionsOn: Boolean,
    scrubbing: Boolean,
): Long = when {
    scrubbing || controlsVisible || captionsOn -> if (powerSaver) 1_000L else 500L
    else -> if (powerSaver) 2_000L else 1_000L
}

/** Shorts stream resolutions warmed ahead; fewer under battery saver. */
internal fun shortsPrefetchCount(powerSaver: Boolean, thermalSevere: Boolean = false): Int =
    when {
        thermalSevere -> 0
        powerSaver -> 3
        else -> 8
    }

object RefreshRate {
    /** Idle time after a touch before the playback cap re-applies. */
    private const val REAPPLY_IDLE_MS = 2_500L

    private val handler = Handler(Looper.getMainLooper())
    private var activityRef: WeakReference<Activity>? = null
    private val caps = mutableMapOf<RefreshCapSource, Float>()
    private var appliedHz = -1f
    private var reapplyScheduled = false

    private val reapply = Runnable {
        reapplyScheduled = false
        apply(effectiveCap())
    }

    fun attach(activity: Activity) {
        activityRef = WeakReference(activity)
        appliedHz = -1f
        apply(0f)
    }

    fun detach(activity: Activity) {
        handler.removeCallbacks(reapply)
        reapplyScheduled = false
        caps.clear()
        if (activityRef?.get() === activity) {
            apply(0f)
            activityRef = null
        }
    }

    /** Back to the foreground: full rate now, cap again if still playing. */
    fun onResume() {
        apply(0f)
        scheduleReapply()
    }

    /**
     * [hz] > 0 caps the panel while this source plays uninterrupted;
     * 0 releases the source. Applying is immediate — callers only ask
     * once controls are hidden / the Short has settled.
     */
    fun setPlaybackCap(source: RefreshCapSource, hz: Float) {
        if (hz > 0f) caps[source] = hz else caps.remove(source)
        handler.removeCallbacks(reapply)
        reapplyScheduled = false
        apply(effectiveCap())
    }

    /**
     * Any touch: full refresh rate at once (scrolling and gestures
     * stay at 90/120Hz), then re-cap after an idle stretch if a
     * playback cap is still wanted.
     */
    fun onUserInteraction() {
        if (caps.isEmpty()) return
        apply(0f)
        scheduleReapply()
    }

    private fun effectiveCap(): Float =
        caps.values.filter { it > 0f }.minOrNull() ?: 0f

    private fun scheduleReapply() {
        if (caps.isEmpty() || reapplyScheduled) return
        reapplyScheduled = true
        handler.postDelayed(reapply, REAPPLY_IDLE_MS)
    }

    private fun apply(hz: Float) {
        if (hz == appliedHz) return
        val activity = activityRef?.get() ?: return
        appliedHz = hz
        runCatching {
            val window = activity.window
            val attrs = window.attributes
            attrs.preferredRefreshRate = hz
            attrs.preferredDisplayModeId = if (hz > 0f) {
                @Suppress("DEPRECATION")
                val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    activity.display
                } else {
                    activity.windowManager.defaultDisplay
                }
                val current = display?.mode
                if (display == null || current == null) {
                    0
                } else {
                    pickDisplayModeId(
                        modes = display.supportedModes.map {
                            DisplayModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
                        },
                        currentWidth = current.physicalWidth,
                        currentHeight = current.physicalHeight,
                        capHz = hz,
                    )
                }
            } else {
                0
            }
            window.attributes = attrs
        }
        // Frame-rate hint on the video surface itself (API 30+): tells
        // the compositor the content cadence so it can pick the panel
        // rate even where the window preference is advisory. 0 clears.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                SharedVideoTexture.surface?.setFrameRate(
                    hz,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                )
            }
        }
    }
}
