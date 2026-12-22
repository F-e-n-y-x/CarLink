package com.carlink.core.connection

/**
 * When CarLink takes an FYT stereo's audio source (com.syu.ms APPID 10, "third-party player") and
 * gives it back (#126: it was taken at every session start, even for one refused within
 * milliseconds, and never given back, so the radio stayed switched away).
 *
 * - Claimed when a session reaches its picture ([SessionManager.Environment.onConnected]): no
 *   projected audio plays before that, and while the projection is on top and plays, ms switches to
 *   APPID 10 by itself (fyt-system-apps.md §2, ms:f/f.java:440-447), so the claim only adds the
 *   background case and the wheel keys.
 * - Released when the session ends (any engagement end), and at the next process start if the
 *   process died while holding it ([Owed] is persisted).
 */
internal class FytAudioSource(private val owed: Owed) {
    /** Whether CarLink holds the source and owes its release; persisted across process restarts. */
    interface Owed { var value: Boolean }

    enum class Action { NONE, CLAIM, RELEASE }

    fun connected(): Action {
        if (owed.value) return Action.NONE
        owed.value = true
        return Action.CLAIM
    }

    fun ended(): Action {
        if (!owed.value) return Action.NONE
        owed.value = false
        return Action.RELEASE
    }

    /** No session survives this process's start (orphans are stopped), so a claim still owed is released. */
    fun processStarted(): Action = ended()

    companion object {
        const val THIRD_PARTY_PLAYER = 10

        /**
         * ms's own release: module 0 cmd 0 [-1] switches back to the previous APPID
         * (com.syu.ms p0/i.java:283-289 → p0/a.java:183-187 `a(p0.b.D)`), as ms does itself when a
         * projected call (APPID 15) or EasyConnect's A2DP (APPID 3) ends (p0/i.java:847-848,
         * app/Receiver.java:101-103), each only while that source is still current.
         */
        const val PREVIOUS = -1

        /**
         * The cmd 0 value to send for [action], or null for none. A release is sent only while the
         * source is still ours ([currentAppId] = `sys.app_id`, p0/d.java:3755): if the driver chose the
         * radio during the session, or a call holds it, -1 would switch back to the projection's 10.
         */
        fun command(action: Action, currentAppId: Int?): Int? = when (action) {
            Action.CLAIM -> THIRD_PARTY_PLAYER
            Action.RELEASE -> PREVIOUS.takeIf { currentAppId == THIRD_PARTY_PLAYER }
            Action.NONE -> null
        }
    }
}
