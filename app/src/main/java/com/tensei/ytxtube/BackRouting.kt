package com.tensei.ytxtube

/**
 * Back/restore routing for Shorts (user report 2027-01-01: back exited
 * the whole app instead of leaving Shorts, and reopening landed back on
 * the same Short with no escape short of force-closing).
 *
 * Two causes: the tab was `rememberSaveable` with the default saver, so
 * process-death restore resurrected Tab.Shorts despite the cold-start
 * guard (the initializer only runs when there is nothing to restore);
 * and the tab back handler entered PiP from Shorts, which looks like
 * leaving the app and returns to the same Short on reopen.
 */

/** Tab to land on after process-death restore / cold start. Shorts
 *  autoplays on entry, so it is never a restore target. */
internal fun restoredTab(savedName: String?): Tab = when (savedName) {
    // Removed tabs migrate instead of resurrecting: Music is gone,
    // Downloads/Library now live under You.
    "Music" -> Tab.Home
    "Downloads", "Library" -> Tab.You
    else -> Tab.entries.firstOrNull { it.name == savedName }
        ?.takeIf { it != Tab.Shorts }
        ?: Tab.Home
}

internal enum class ShortsBackAction { CloseEntry, GoHome, None }

/** What a back press means while Shorts is on screen. */
internal fun shortsBackAction(tab: Tab, shortsEntryOpen: Boolean): ShortsBackAction = when {
    shortsEntryOpen -> ShortsBackAction.CloseEntry
    tab == Tab.Shorts -> ShortsBackAction.GoHome
    else -> ShortsBackAction.None
}
