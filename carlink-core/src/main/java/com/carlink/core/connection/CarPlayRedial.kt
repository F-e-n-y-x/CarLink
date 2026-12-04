package com.carlink.core.connection

/**
 * How long wireless CarPlay keeps re-dialling an iPhone after a drop the driver did not cause
 * (experiment `cp-reconnect-long`; pure, times in ms).
 *
 * Without it a dropped link gets four restarts 10 s apart, like Android Auto, then Try again. BYD's
 * own receiver re-dials Bluetooth every 3 s for up to 600 s. CarLink's attempts are whole sessions (the
 * engine stops, then starts and pages the iPhone again, 10 to 20 s each), so a 3 s pause would only
 * add churn on a weak SoC. Chosen instead:
 * - pause [PAUSE_MILLIS] (5 s) after a failed attempt for the first [SLOW_AFTER_MILLIS] (2 min), then
 *   [SLOW_PAUSE_MILLIS] (15 s): a tunnel or a bag is over within minutes, and a phone that has not
 *   come back after two minutes is rarely coming back soon, so the Bluetooth radio (shared with the
 *   car's music) is paged less often;
 * - a [WINDOW_MILLIS] (5 min) cap counted from the first drop. A drive past it is a parked car or a
 *   phone that went home; the iPhone's own Bluetooth reconnect then starts a fresh session.
 * The window never starts an attempt whose pause would end after it. Each attempt brings up a fresh
 * Wi-Fi Direct group next to the Bluetooth dial, so a 5 min window can create 20 to 45 groups.
 */
object CarPlayRedial {
    const val PAUSE_MILLIS = 5_000L
    const val SLOW_PAUSE_MILLIS = 15_000L
    const val SLOW_AFTER_MILLIS = 120_000L
    const val WINDOW_MILLIS = 300_000L

    /** The pause before the next attempt, [sinceDropMillis] after the first drop; null when the window is over. */
    fun pauseMillis(sinceDropMillis: Long): Long? {
        val pause = if (sinceDropMillis >= SLOW_AFTER_MILLIS) SLOW_PAUSE_MILLIS else PAUSE_MILLIS
        return pause.takeIf { sinceDropMillis + it <= WINDOW_MILLIS }
    }

    /** What Home says while it waits: why, and for how long it will keep trying. */
    fun detail(sinceDropMillis: Long): String {
        val left = (WINDOW_MILLIS - sinceDropMillis).coerceAtLeast(0)
        val minutes = ((left + 59_999) / 60_000).toInt().coerceAtLeast(1)
        return "the iPhone dropped; trying again for up to $minutes more ${if (minutes == 1) "minute" else "minutes"}"
    }
}
