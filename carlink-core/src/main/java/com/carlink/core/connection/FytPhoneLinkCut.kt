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
 * The cut is persisted ([Flag]) before it is sent, so a restore is still owed after a crash or a kill:
 * the next start (or the next session end) restores it while no CarPlay session runs. A restore that
 * fails keeps the flag and is tried again at the next session change or start.
 */
internal class FytPhoneLinkCut(
    private val flag: Flag,
    /** Sends cmd 13 [1] (cut = true) or [0]; calls back once with whether the stereo took it. */
    private val send: (cut: Boolean, done: (Boolean) -> Unit) -> Unit,
    private val log: (String) -> Unit,
) {
    interface Flag {
        var cut: Boolean
    }

    enum class Command { CUT, RESTORE }

    private var sending = false
    private var latest: Pair<SessionState, Boolean>? = null

    /** Every session state (main thread), and once at start-up; [enabled] is "Act as zLink for the stereo". */
    fun onState(state: SessionState, enabled: Boolean) {
        latest = state to enabled
        if (sending) return
        when (decide(state, flag.cut, enabled)) {
            Command.CUT -> {
                flag.cut = true // first, so a kill between the send and its answer still owes a restore
                sending = true
                send(true) { ok ->
                    sending = false
                    if (!ok) flag.cut = false
                    log("FYT: stereo phone link cut: ${if (ok) "ok" else "failed"}")
                    if (ok) again()
                }
            }
            Command.RESTORE -> {
                sending = true
                send(false) { ok ->
                    sending = false
                    if (ok) flag.cut = false
                    log("FYT: stereo phone link ${if (ok) "restored" else "restore failed; tried again later"}")
                    if (ok) again()
                }
            }
            null -> Unit
        }
    }

    /** A state that came while a command was on its way. */
    private fun again() {
        latest?.let { (state, enabled) -> onState(state, enabled) }
    }

    companion object {
        /**
         * Cut once a CarPlay session is connected (not at Starting: attempts that fail would toggle the phone's
         * Bluetooth each time); keep it through that session's reconnects; restore when no CarPlay session runs
         * or the driver turned the switch off.
         */
        fun decide(state: SessionState, cut: Boolean, enabled: Boolean): Command? {
            val carPlay = (state as? SessionState.Active)?.takeIf { it.request.engine == Engine.CARPLAY }
            val wanted = enabled && carPlay != null && (cut || carPlay.phase == SessionState.Phase.Connected)
            return when {
                wanted && !cut -> Command.CUT
                !wanted && cut -> Command.RESTORE
                else -> null
            }
        }
    }
}
