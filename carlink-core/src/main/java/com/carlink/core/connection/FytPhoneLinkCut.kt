package com.carlink.core.connection

import com.carlink.core.core.Engine

/**
 * While CarPlay runs on an FYT unit, the stereo's own Bluetooth phone link (com.syu.ps: HFP hands-free
 * and A2DP to the same iPhone) is cut with toolkit module 2 cmd 13 [1] ("C_LINK_CUT") and restored with
 * cmd 13 [0] when the session ends, as FYT's MainServer does for zLink and FYT's Car Link does for its own
 * CarPlay (re-headunit-apps fyt-system-apps.md §4; ms plugins/ZLink.java CONNECTED/DISCONNECT).
 *
 * Why (#126, wipika's logs 2026-12-21): a call ran as CarPlay telephony, yet FYT's own call screen still
 * covered CarPlay, because FYT's hands-free link saw the same call. Announcing CarPlay as zLink cannot stop
 * that on a unit without zLink: MainServer registers its zLink receiver only when com.zjinnova.zlink is
 * installed, so CarLink cuts the link itself.
 *
 * Wired too: CarPlay carries calls and audio over the cable just as over Wi-Fi, FYT's link would show the
 * same call screen, and MainServer cuts for zLink's carplay_wired as well. Never for Android Auto: wireless
 * Android Auto needs the phone's hands-free link to this screen.
 *
 * Two facts, kept apart because com.syu.ps relinks the phone by itself at every ACC-on and after a link loss
 * (fyt-system-apps.md §4), so CarLink never knows whether the link is cut right now:
 * - [Flag.cut], persisted: a restore is owed. Set before [1] is sent, so a kill or crash still owes it; cleared
 *   only by a [0] the stereo took. While owed and no CarPlay session runs, [0] is sent, and a failed one is
 *   tried again on a backoff ([RETRY_MILLIS]) or at once on ACC on ([retryNow]).
 * - [sentThisConnection], in memory: [1] went out since the session last entered Connected. Every new entry
 *   into Connected (a new session, or a reconnect after a link loss) sends [1] again; repeating it is harmless.
 *
 * The link can come back during the session: in #126's log of 2026-12-29 the stereo reported it up again after four
 * of six cuts, 2-3 s after it went down, and in the last one a call then went to the stereo's own phone. Who links it again (the
 * stereo or the iPhone) is not known. [onPhoneState] cuts it again, at most as often as [RECUT_MILLIS] lists per connection.
 */
internal class FytPhoneLinkCut(
    private val flag: Flag,
    /** Sends cmd 13 [1] (cut = true) or [0]; calls back once with whether the stereo took it. */
    private val send: (cut: Boolean, done: (Boolean) -> Unit) -> Unit,
    private val log: (String) -> Unit,
    /** Runs the block after the delay on the main thread; returns a cancel. */
    private val schedule: (delayMillis: Long, block: () -> Unit) -> () -> Unit,
) {
    interface Flag {
        /** A restore is owed (not: the link is cut now). */
        var cut: Boolean
    }

    enum class Command { CUT, RESTORE }

    private var sending = false
    private var sentThisConnection = false
    private var latest: Pair<SessionState, Boolean>? = null
    private var retries = 0
    private var cancelRetry: (() -> Unit)? = null
    /** The stereo's last reported phone state (module 2 update 9); null until it reports one. */
    private var phoneState: Int? = null
    /** The link was seen down since the last cut, so a linked state now is a new link, not the one just cut. */
    private var downSinceCut = false
    private var recuts = 0
    private var gaveUp = false
    private var cancelRecut: (() -> Unit)? = null

    /** Every session state (main thread), and once at start-up; [enabled] is "Act as zLink for the stereo". */
    fun onState(state: SessionState, enabled: Boolean) {
        latest = state to enabled
        if (!enabled || !connectedCarPlay(state)) {
            sentThisConnection = false
            cancelRecut()
            recuts = 0
            gaveUp = false
        }
        if (sending) return
        when (decide(state, flag.cut, sentThisConnection, enabled)) {
            Command.CUT -> {
                cancelRetries()
                sentThisConnection = true
                sendCut()
            }
            Command.RESTORE -> {
                cancelRetries(keepCount = true)
                sending = true
                send(false) { ok ->
                    sending = false
                    if (ok) {
                        flag.cut = false
                        retries = 0
                        log("FYT: stereo phone link restored")
                        again()
                    } else if (latest?.let { (s, e) -> decide(s, true, sentThisConnection, e) } == Command.CUT) {
                        // CarPlay connected while the restore was on its way: cut now, not after the backoff.
                        log("FYT: stereo phone link restore failed; CarPlay connected meanwhile, cutting")
                        again()
                    } else {
                        val delay = RETRY_MILLIS[minOf(retries, RETRY_MILLIS.lastIndex)]
                        retries++
                        log("FYT: stereo phone link restore failed; trying again in ${delay / 1000} s")
                        cancelRetry = schedule(delay) { cancelRetry = null; again() }
                    }
                }
            }
            null -> Unit
        }
    }

    private fun sendCut() {
        val wasOwed = flag.cut
        flag.cut = true // first, so a kill between the send and its answer still owes a restore
        downSinceCut = phoneState == DISCONNECTED
        sending = true
        send(true) { ok ->
            sending = false
            // The stereo did not take it: nothing new is owed (an earlier cut still is).
            if (!ok && !wasOwed) flag.cut = false
            // Not cut, so a linked state is still a link to cut: the next try is due.
            if (!ok) downSinceCut = true
            log("FYT: stereo phone link cut: ${if (ok) "ok" else "failed"}")
            again()
            considerRecut()
        }
    }

    /** The stereo's phone state changed (main thread): a link that came back while CarPlay is connected is cut again. */
    fun onPhoneState(state: Int) {
        phoneState = state
        if (state == DISCONNECTED) downSinceCut = true
        if (state == LINKED) considerRecut() else cancelRecut() // dialling, ringing or talking: never cut a call
    }

    private fun relinked() = sentThisConnection && !sending && downSinceCut && phoneState == LINKED

    private fun considerRecut() {
        if (!relinked() || cancelRecut != null) return
        if (recuts >= RECUT_MILLIS.size) {
            if (!gaveUp) log("FYT: the stereo's phone link is up again, or still, after $recuts more cuts; leaving it, calls may use the stereo's own phone")
            gaveUp = true
            return
        }
        cancelRecut = schedule(RECUT_MILLIS[recuts]) {
            cancelRecut = null
            if (relinked()) {
                recuts++
                log("FYT: the stereo's phone link is up during CarPlay; cutting it again ($recuts of ${RECUT_MILLIS.size})")
                sendCut()
            }
        }
    }

    private fun cancelRecut() {
        cancelRecut?.invoke()
        cancelRecut = null
    }

    /** ACC on: an owed restore is tried at once instead of waiting for its timer. */
    fun retryNow() {
        if (cancelRetry == null) return
        cancelRetries(keepCount = true)
        again()
    }

    private fun cancelRetries(keepCount: Boolean = false) {
        cancelRetry?.invoke()
        cancelRetry = null
        if (!keepCount) retries = 0
    }

    /** The latest state again: one that came while a command was on its way, or a retry. */
    private fun again() {
        latest?.let { (state, enabled) -> onState(state, enabled) }
    }

    companion object {
        /** Backoff for a failed restore: 10 s, 30 s, then every 60 s while it is owed. */
        val RETRY_MILLIS = longArrayOf(10_000, 30_000, 60_000)

        /** How long a link that came back is left before each further cut; no more cuts after the last. */
        val RECUT_MILLIS = longArrayOf(1_000, 5_000, 15_000)

        /** com.syu.ps phone states (FinalBt PHONE_STATE_*): 0 not linked, 2 linked and idle; 3 dial, 4 ring, 5 talk. */
        private const val DISCONNECTED = 0
        private const val LINKED = 2

        private fun carPlay(state: SessionState) =
            (state as? SessionState.Active)?.takeIf { it.request.engine == Engine.CARPLAY }

        private fun connectedCarPlay(state: SessionState) = carPlay(state)?.phase == SessionState.Phase.Connected

        /**
         * Cut on each entry into Connected (not at Starting: attempts that fail would toggle the phone's
         * Bluetooth each time); leave it alone while that session reconnects; restore when owed and no CarPlay
         * session runs, or the driver turned the switch off.
         */
        fun decide(state: SessionState, owed: Boolean, sentThisConnection: Boolean, enabled: Boolean): Command? {
            val session = enabled && carPlay(state) != null
            return when {
                enabled && connectedCarPlay(state) && !sentThisConnection -> Command.CUT
                !session && owed -> Command.RESTORE
                else -> null
            }
        }
    }
}
