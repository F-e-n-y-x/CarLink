package com.carlink.app.update

import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState

/** What the updater remembers (stored with CarLink's screen preferences, ui/UiPreferences). */
interface UpdatePrefs {
    /** "Automatically check for updates"; on by default. */
    var autoCheckUpdates: Boolean
    /** The tag the driver chose "Ignore this version" for, or null. */
    var ignoredUpdateTag: String?
    /** Wall-clock time of the last check GitHub answered, 0 for never. */
    var lastUpdateCheckMillis: Long
    /** The Beta channel (Settings › About): GitHub pre-releases are offered too; off by default. */
    var testVersions: Boolean
}

/** When the updater may check and when it may interrupt. Pure rules, unit-tested. */
object UpdatePolicy {
    const val CHECK_INTERVAL_MILLIS: Long = 6 * 60 * 60 * 1000L
    /** After a check that got no answer: a stereo is often on minutes before it has internet. */
    const val RETRY_MILLIS: Long = 5 * 60 * 1000L
    /** The same while Android reports no network. */
    const val OFFLINE_RETRY_MILLIS: Long = 60 * 60 * 1000L
    /** After "too many requests"; GitHub counts per hour and address, and a mobile network shares one. */
    const val RATE_LIMITED_RETRY_MILLIS: Long = 60 * 60 * 1000L

    /**
     * An automatic check is due when the build can update, the driver left automatic checks on,
     * and the last answer is at least [CHECK_INTERVAL_MILLIS] old. A clock that went backwards
     * (head units without a real-time clock boot in the past) counts as due.
     */
    fun autoCheckDue(now: Long, lastCheck: Long, enabled: Boolean, supported: Boolean): Boolean =
        supported && enabled && (lastCheck <= 0L || now < lastCheck || now - lastCheck >= CHECK_INTERVAL_MILLIS)

    /** After an unanswered check at [failedAt] (0 for none), has [wait] passed? A clock that went backwards counts as yes. */
    fun retryDue(now: Long, failedAt: Long, wait: Long): Boolean = failedAt <= 0L || now < failedAt || now - failedAt >= wait

    /**
     * No projection session is starting, running or waiting for the driver: CarLink never checks
     * for or offers an update while the driver may be using CarPlay or Android Auto.
     */
    fun sessionQuiet(state: SessionState, pendingSwitch: SessionRequest?): Boolean =
        pendingSwitch == null && (state is SessionState.Idle || state is SessionState.Failed)

    /**
     * May the offer open by itself now? Only when nothing else asks something: no session or phone
     * switch, no failure on Home ([onHome]; the driver is busy with that), and no other question
     * ([otherQuestion]: which phone, or "Wi-Fi Direct restarted this stereo").
     */
    fun offerNow(state: SessionState, pendingSwitch: SessionRequest?, otherQuestion: Boolean, onHome: Boolean): Boolean =
        sessionQuiet(state, pendingSwitch) && !otherQuestion && !(onHome && state is SessionState.Failed)

    /** Offer [release]: newer than [current], and not the version the driver ignored (unless they asked). */
    fun shouldOffer(release: ReleaseInfo, current: AppVersion, ignoredTag: String?, manual: Boolean): Boolean =
        release.version > current && (manual || !release.tag.equals(ignoredTag, ignoreCase = true))
}
