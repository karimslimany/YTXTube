package com.tensei.ytxtube

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Weekly free-Hype allowance (3/week, resets Monday).
 *
 * YouTube keeps offering the Hype menu item after the weekly free
 * hypes are used up (user report 2027-01-01), so the server offer
 * alone cannot drive button visibility. The grant response itself
 * reports the remainder ("You can hype 2 more times this week" —
 * device-verified 2027-01-01), so record that remainder with the
 * current week key and hide the button once it reaches 0. Unknown
 * remainder (never granted in this install, or a new week) never
 * hides the button: no guessing.
 */

private val HYPE_MORE_TIMES = Regex("""(?i)(\d+)\s+more\s+times?\b""")
private val HYPE_LEFT = Regex("""(?i)(\d+)\s+(?:free\s+)?hypes?\s+(?:left|remaining)\b""")

/** Exhausted wording in a grant/error response. */
internal fun hypeIsExhaustedText(text: String): Boolean {
    val l = text.lowercase()
    if ("hype" !in l) return false
    return listOf(
        "no more hype", "no free hype", "used all", "out of hype",
        "hype limit", "no hypes left", "no hypes remaining",
        "reached the limit", "come back next week",
    ).any { it in l }
}

/**
 * Remaining free hypes named in a server message, or null when the
 * message says nothing about the remainder. Exhausted wording with
 * no number means 0.
 */
internal fun hypeRemainingFromText(text: String): Int? {
    HYPE_MORE_TIMES.find(text)?.groupValues?.get(1)?.toIntOrNull()
        ?.let { return it.coerceAtLeast(0) }
    HYPE_LEFT.find(text)?.groupValues?.get(1)?.toIntOrNull()
        ?.let { return it.coerceAtLeast(0) }
    if (hypeIsExhaustedText(text)) return 0
    return null
}

/** Monday of the week containing [epochMs], ISO date — the reset key. */
internal fun hypeWeekKey(epochMs: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
        .with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        .toString()

/** Pure exhausted decision so week rollover is unit-testable. */
internal fun hypeAllowanceExhausted(
    storedWeek: String?,
    remaining: Int?,
    currentWeek: String,
): Boolean = storedWeek == currentWeek && remaining == 0

object HypeAllowance {
    private const val PREFS_NAME = "hype_allowance"
    private const val KEY_WEEK = "week"
    private const val KEY_REMAINING = "remaining"

    /** Remaining this week; null = unknown (never hide on a guess).
     *  Compose state so the button disappears as soon as a grant or
     *  an exhausted response records 0. */
    var remaining by mutableStateOf<Int?>(null)
        private set

    private var storedWeek: String? = null
    private var loaded = false

    private fun currentWeek(): String =
        hypeWeekKey(System.currentTimeMillis(), ZoneId.systemDefault())

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            val prefs = YTXTubeApplication.appContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            storedWeek = prefs.getString(KEY_WEEK, null)
            remaining = if (prefs.contains(KEY_REMAINING)) {
                prefs.getInt(KEY_REMAINING, -1).takeIf { it >= 0 }
            } else {
                null
            }
        }
        if (storedWeek != currentWeek()) remaining = null
    }

    /** True only when this week's recorded remainder is exactly 0. */
    fun exhausted(): Boolean {
        ensureLoaded()
        return hypeAllowanceExhausted(storedWeek, remaining, currentWeek())
    }

    @Synchronized
    fun record(remainingNow: Int) {
        ensureLoaded()
        storedWeek = currentWeek()
        remaining = remainingNow.coerceAtLeast(0)
        runCatching {
            YTXTubeApplication.appContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_WEEK, storedWeek)
                .putInt(KEY_REMAINING, remaining ?: 0)
                .apply()
        }
    }

    /** Record the remainder named in a server message, if any. */
    fun recordFromMessage(message: String?) {
        val left = message?.let { hypeRemainingFromText(it) } ?: return
        record(left)
    }

    /** Account/identity changed: the allowance belongs to the old one. */
    @Synchronized
    fun clear() {
        loaded = true
        storedWeek = null
        remaining = null
        runCatching {
            YTXTubeApplication.appContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().clear().apply()
        }
    }
}
