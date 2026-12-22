package com.carlink.core.connection

/**
 * When CarLink takes an FYT stereo's audio source (com.syu.ms APPID 10, "third-party player") and
 * gives it back, and to what (#126: it was taken at every session start, even for one refused within
 * milliseconds, and never given back, so the radio stayed switched away).
 *
 * - Claimed when a session reaches its picture ([SessionManager.Environment.onConnected]): no
 *   projected audio plays before that, and while the projection is on top and plays, ms switches to
 *   APPID 10 by itself (fyt-system-apps.md §2, ms:f/f.java:440-447), so the claim only adds the
 *   background case and the wheel keys.
 * - Given back when the session ends (not for a wireless recovery pause), or once no projection of a
 *   process that died holding it is left; [Store] is persisted.
 * - Given back to the source current before the claim, sent directly: ms moves its own "previous"
 *   only when the source changes (p0/d.java:3754-3757), so after a call during the session (2, then
 *   ms's -1 back to 10) its -1 would go to the BT phone, not the radio.
 */
internal class FytAudioSource(private val store: Store) {
    /** Whether CarLink owes a release, and the APPID to restore (null: unknown, use ms's previous). */
    interface Store { var owed: Boolean; var restore: Int? }

    sealed interface Step {
        data object None : Step
        data class Send(val value: Int, val note: String) : Step
        data class Skip(val note: String) : Step
    }

    /** [current] = `sys.app_id` before the claim (null: unreadable). */
    fun connected(current: Int?): Step {
        if (store.owed) return Step.None
        val restore = current?.takeIf { it in VALID_IDS && it !in NOT_RESTORED }
        store.restore = restore
        store.owed = true
        val note = when {
            restore != null -> "APPID $restore to restore"
            current == THIRD_PARTY_PLAYER -> "already 10 (ms switched itself): its previous will be restored"
            current in NOT_RESTORED -> "APPID $current is a call or a passing source: ms's previous will be restored"
            else -> "the current APPID is ${current ?: "unknown"}: ms's previous will be restored"
        }
        return Step.Send(THIRD_PARTY_PLAYER, note)
    }

    /**
     * The release, sent only while [current] is still 10: if the driver chose the radio during the
     * session, or a call holds it, switching away would cut what plays.
     */
    fun ended(current: Int?): Step {
        if (!store.owed) return Step.None
        val restore = store.restore
        store.owed = false
        store.restore = null
        if (current != THIRD_PARTY_PLAYER) return Step.Skip("the current APPID is ${current ?: "unknown"}, not CarLink's 10")
        return if (restore != null) Step.Send(restore, "the source from before the claim")
        else Step.Send(PREVIOUS, "ms's previous source")
    }

    companion object {
        const val THIRD_PARTY_PLAYER = 10

        /**
         * ms's own go-back: module 0 cmd 0 [-1] switches to its previous APPID (com.syu.ms
         * p0/i.java:283-289 → p0/a.java:183-187 `a(p0.b.D)`), as ms does when a projected call
         * (15) or EasyConnect's A2DP (3) ends (p0/i.java:847-848, app/Receiver.java:101-103).
         */
        const val PREVIOUS = -1

        /** The APPIDs ms switches to directly (p0/a.java: `i2 >= 0 && i2 < 20`). */
        private val VALID_IDS = 0 until 20

        /**
         * Never recorded as the source to restore: CarLink's own 10; the BT phone 2 and a projected
         * call 15, which ms leaves by itself when the call ends (p0/i.java:847-848), so restoring them
         * would silence the radio that was on before the call; 16, ms's special unmute source
         * (fyt-system-apps.md §2). ms's own previous (-1) is used instead.
         */
        private val NOT_RESTORED = setOf(THIRD_PARTY_PLAYER, 2, 15, 16)
    }
}
