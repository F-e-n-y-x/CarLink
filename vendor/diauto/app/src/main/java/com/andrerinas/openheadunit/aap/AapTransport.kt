package com.andrerinas.openheadunit.aap

import android.app.UiModeManager
import android.content.Context
import android.content.Context.UI_MODE_SERVICE
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.SparseIntArray
import android.view.KeyEvent
import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.aap.protocol.messages.KeyCodeEvent
import com.andrerinas.openheadunit.aap.protocol.messages.MediaAck
import com.andrerinas.openheadunit.aap.protocol.messages.Messages
import com.andrerinas.openheadunit.aap.protocol.messages.ScrollWheelEvent
import com.andrerinas.openheadunit.aap.protocol.messages.SensorEvent
import com.andrerinas.openheadunit.aap.protocol.messages.VideoFocusEvent
import com.andrerinas.openheadunit.utils.LegacyOptimizer
import com.andrerinas.openheadunit.connection.AccessoryConnection
import com.andrerinas.openheadunit.connection.SocketAccessoryConnection
import com.andrerinas.openheadunit.contract.ProjectionActivityRequest
import com.andrerinas.openheadunit.decoder.AudioDecoder
import com.andrerinas.openheadunit.decoder.MicRecorder
import com.andrerinas.openheadunit.decoder.VideoDecoder
import com.andrerinas.openheadunit.main.BackgroundNotification
import com.andrerinas.openheadunit.ssl.SingleKeyKeyManager
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.aap.protocol.proto.Control
import com.andrerinas.openheadunit.aap.protocol.proto.MediaPlayback
import javax.net.ssl.SSLEngineResult

/**
 * Core AAP message pump.
 *
 * Owns two [HandlerThread]s:
 * - **Send** (`AapTransport:Handler::Send`) — encrypts and delivers outbound messages.
 * - **Poll** (`AapTransport:Handler::Poll`) — reads, decrypts, and dispatches inbound messages.
 *
 * Lifecycle: [startHandshake] → [startReading] → message loop → [stop]/[quit].
 *
 * @param audioDecoder Decodes PCM audio received from the phone.
 * @param videoDecoder Decodes H.264/H.265 video received from the phone.
 * @param audioManager Used to request and release audio focus.
 * @param settings User preferences (SSL mode, key mappings, microphone sample rate, …).
 * @param notification Background notification handle; updated as connection state changes.
 * @param context Application context; used for broadcasts and system services.
 * @param onAaMediaMetadata Optional callback when the phone sends media metadata (now-playing).
 * @param onAaPlaybackStatus Optional callback when the phone sends playback status/position.
 * @param externalSsl Optional singleton [AapSslContext] whose internal [javax.net.ssl.SSLContext]
 *   (and its `ClientSessionContext` session cache) survives across [AapTransport] recreations.
 *   When provided, JSSE can resume the previous TLS session on reconnect, skipping 4–6
 *   round-trips and saving 1–3 s of handshake time. Pass `null` to create a fresh
 *   [AapSslContext] per transport (no session resumption).
 */
class AapTransport(
        audioDecoder: AudioDecoder,
        private val videoDecoder: VideoDecoder,
        audioManager: AudioManager,
        internal val settings: Settings,
        private val notification: BackgroundNotification,
        private val context: Context,
        private val onAaMediaMetadata: ((MediaPlayback.MediaMetaData) -> Unit)? = null,
        private val onAaPlaybackStatus: ((MediaPlayback.MediaPlaybackStatus) -> Unit)? = null,
        private val externalSsl: AapSslContext? = null)
    : MicRecorder.Listener {

    // CarLink (open-headunit ae83901e): each transport gets its own engine and control queue; only the
    // resumption cache is shared. A retiring session can no longer touch its replacement's TLS state.
    val ssl: AapSsl = externalSsl?.newSession() ?: AapSslContext(SingleKeyKeyManager(context))
    private val tlsWriter = AapTlsWriter(ssl) { bytes, size -> // CarLink (open-headunit ae83901e)
        connection?.sendBlocking(bytes, size, 250) ?: -1
    }

    internal val aapAudio: AapAudio
    internal val aapVideo: AapVideo

    /**
     * The dashboard stream. Lost or broken frames ask the phone for a fresh keyframe with an
     * unsolicited focus notification on that channel only, never the main screen's recovery.
     */
    internal val clusterVideo: AapVideo by lazy {
        AapVideo(
            com.andrerinas.openheadunit.App.provide(context).clusterVideoDecoder, settings,
            codecName = VideoDecoder.CodecType.H264.settingsValue, forceSoftware = false,
        ) {
            send(VideoFocusEvent(gain = true, unsolicited = true, channel = Channel.ID_CLUSTER_VID))
        }
    }
    private val clusterVideoUsed: Boolean get() = settings.clusterMapEnabled

    /**
     * Dashboard focus is held until the main screen is streaming. Granted during the handshake, the
     * phone can start the dashboard stream first and leave the main screen on "Android Auto is
     * starting" for good, so it is only released once main video data has been arriving for
     * [CLUSTER_FOCUS_DELAY_MS] (LIVI holds it the same way, until the first main frame).
     */
    private var clusterFocusPending = false
    private var mainVideoStreaming = false
    private val releaseClusterFocusRunnable = Runnable { releaseClusterFocus() }
    private var sendThread: HandlerThread? = null
    private var pollThread: HandlerThread? = null

    /**
     * CarLink: the head unit's own ping (BYD: interval 1000 ms, timeout 3000 ms). Wireless only, and
     * only when the host asks: the experiment `aa-ping-failfast` is on, or the build measures
     * ([com.andrerinas.openheadunit.HostIntegration.measureLinkPing]); otherwise no `PingRequest` is
     * ever sent. With the experiment a 3 s silence after the first answer ends the session as a lost
     * link ([com.andrerinas.openheadunit.HostIntegration.EngineEvent.PING_TIMEOUT]). Started by the
     * control channel when the phone's service discovery arrives. The 250 ms timer runs on its own
     * thread, not the send thread: a write blocked on a full buffer must not delay the check or the
     * teardown. Sending only queues the message on the send handler.
     */
    @Volatile private var linkPing: LinkPingDriver? = null
    private var linkPingThread: HandlerThread? = null
    private var linkPingHandler: Handler? = null
    private val linkPingLock = Any()
    /** CarLink: set by [closeLinkPing], cleared by [startHandshake]: a discovery that races quit() starts no timer. */
    private var linkPingClosed = false
    private val linkPingTick = object : Runnable {
        override fun run() {
            val driver = linkPing ?: return
            if (driver.tick()) linkPingHandler?.postDelayed(this, LINK_PING_TICK_MS)
        }
    }

    /** The control channel is up: begin pinging (once per session), if this session is to ping. */
    internal fun startLinkPing() {
        synchronized(linkPingLock) { startLinkPingLocked() }
    }

    private fun startLinkPingLocked() {
        if (linkPing != null || linkPingClosed) return
        val host = com.andrerinas.openheadunit.HostIntegration
        if (!LinkPing.pingWanted(isWireless, host.measureLinkPing, host.experiments)) return
        val failFast = LinkPing.failFastWanted(isWireless, host.experiments)
        val thread = HandlerThread("AapTransport:LinkPing")
        thread.start()
        linkPingThread = thread
        val handler = Handler(thread.looper)
        linkPingHandler = handler
        linkPing = LinkPingDriver(
            ping = LinkPing(failFast),
            clock = { SystemClock.elapsedRealtime() },
            sendPing = { ts ->
                send(AapMessage(Channel.ID_CTR, Control.ControlMsgType.MESSAGE_PING_REQUEST_VALUE,
                    Control.PingRequest.newBuilder().setTimestamp(ts).build()))
            },
            log = { AppLog.i("PERF $it") },
            onTimeout = {
                com.andrerinas.openheadunit.HostIntegration.engineEvent(context,
                    com.andrerinas.openheadunit.HostIntegration.EngineEvent.PING_TIMEOUT,
                    "millis=${LinkPing.DEFAULT_TIMING.timeoutMs}")
                quit(false, true)
            },
        )
        AppLog.i("PERF ping on interval=${LinkPing.DEFAULT_TIMING.intervalMs}ms timeout=${LinkPing.DEFAULT_TIMING.timeoutMs}ms failfast=${if (failFast) "on" else "off"}")
        handler.postDelayed(linkPingTick, LINK_PING_TICK_MS)
    }

    internal fun onPingResponse(timestamp: Long) {
        linkPing?.onResponse(timestamp)
    }

    /** Ends the ping timer and its thread; safe from any thread, including the timer's own. */
    private fun closeLinkPing() {
        val driver: LinkPingDriver?
        synchronized(linkPingLock) {
            linkPingClosed = true
            driver = linkPing
            linkPing = null
            linkPingHandler?.removeCallbacks(linkPingTick)
            linkPingThread?.quit()
            linkPingThread = null
            linkPingHandler = null
        }
        driver?.close()
    }
    private val micRecorder: MicRecorder = MicRecorder(settings.micSampleRate, context)
    private val sessionIds = SparseIntArray(4)
    private val startedSensors = HashSet<Int>(4)
    private val droppedSensorEvents = HashMap<Int, Int>(4)
    private var lastSensorDropLogMs = 0L
    private val keyCodes = mutableMapOf<Int, Int>()
    private val modeManager: UiModeManager =
        context.getSystemService(UI_MODE_SERVICE) as UiModeManager
    private var connection: AccessoryConnection? = null
    private var aapRead: AapRead? = null
    var isQuittingAllowed: Boolean = false

    val isWireless: Boolean
        get() = connection is com.andrerinas.openheadunit.connection.SocketAccessoryConnection
    var ignoreNextStopRequest: Boolean = false
    /** Why the last [startHandshake] failed, for callers that report it. */
    enum class HandshakeFailure {
        NONE,

        /**
         * The version exchange timed out on every attempt without the peer sending a single
         * byte, and without any transport error of our own. The link is fine and the peer is
         * simply not answering — on the WiFi head unit server path that means it is bound to
         * an earlier connection and will stay that way until it is restarted.
         */
        PEER_SILENT,

        OTHER
    }

    @Volatile var lastHandshakeFailure: HandshakeFailure = HandshakeFailure.NONE
        private set

    /** Set by [AapControl] when VIDEO_FOCUS_NATIVE triggers a stop (user tapped Exit). */
    @Volatile var wasUserExit: Boolean = false
    @Volatile var onQuit: ((Boolean) -> Unit)? = null
    var isAssistantActive = false
    var onAudioFocusStateChanged: ((Boolean) -> Unit)? = null
    var onUpdateUiConfigReplyReceived: (() -> Unit)? = null
    private var pollHandler: Handler? = null
    private val pollHandlerCallback = Handler.Callback {
        val readInstance = aapRead
        if (readInstance == null) {
            return@Callback false
        }

        val ret = readInstance.read()

        if (ret < 0) {
            AppLog.i("Quitting because ret < 0 ($ret)")
            this.quit(clean = (ret == -2))
            return@Callback true
        }

        pollHandler?.let {
            if (!it.hasMessages(MSG_POLL)) {
                it.sendEmptyMessage(MSG_POLL)
            }
        }

        return@Callback true
    }
    private var sendHandler: Handler? = null
    private val sendHandlerCallback = Handler.Callback {
        val result = this.sendEncryptedMessage(
            data = it.obj as ByteArray,
            length = it.arg2
        )
        // CarLink (open-headunit ae83901e): a record that was encrypted but not sent leaves the phone's
        // TLS stream one record behind for good, so the session ends here instead of failing on every
        // later write (#96: "SSL Encrypt failed: SSL_write" every 1.5 s until the stall deadline).
        if (result < 0) quit()
        return@Callback true
    }

    val isAlive: Boolean
        get() = pollThread?.isAlive ?: false

    /**
     * When the phone last said anything at all, on any channel. Zero until it has.
     *
     * The picture stopping and the link dying look identical if the only thing being measured is
     * frames: Android Auto sends no video while nothing on screen animates, so a paused full-screen
     * music player is indistinguishable from a dead socket to anything watching the decoder. This is
     * the signal that separates them - control, sensor, media-playback and audio traffic all keep
     * flowing while the picture is legitimately still.
     *
     * Written from the poll thread, read from the main thread by the projection watchdog.
     */
    @Volatile
    var lastMessageReceivedMs: Long = 0L
        private set

    /**
     * How long the link goes silent, and how often. Fed from the same funnel as
     * [lastMessageReceivedMs], because "the phone said something" is exactly the event it measures.
     */
    private val linkGapMonitor = LinkGapMonitor()

    /** Called for every decrypted inbound message, from [AapMessageHandlerType.handle]. */
    internal fun noteMessageReceived() {
        val now = SystemClock.elapsedRealtime()
        lastMessageReceivedMs = now
        linkGapMonitor.onMessage(now)?.let { AppLog.i("AapTransport: %s", it) }
    }

    // Escalation state for KeyframeCycleEscalationPolicy - see triggerFocusCycleRecovery().
    // unrepairedSinceMs is when the picture was last known good: set by a shed reference frame,
    // cleared when a keyframe reaches the codec. Zero means nothing is broken.
    private var unrepairedSinceMs = 0L
    private var focusCyclesUsedThisSession = 0
    private var lastFocusCycleMs = 0L

    /**
     * When an access unit last arrived broken on the wire, as opposed to when the decoder last had
     * no picture. Zero until the first one. Session state like the two fields above, and reset the
     * same way they are - by the transport being torn down and rebuilt.
     */
    private var lastWireCorruptionMs = 0L

    /**
     * Print budget for the held-cycle line, in the shape [AuditReportPolicy] already governs.
     *
     * A hold is re-checked every [KeyframeCycleEscalationPolicy.ESCALATE_AFTER_UNREPAIRED_MS], which
     * has to stay short so a reserved cycle lands promptly once the wire settles. The last cycle of
     * a session holds without a ceiling, so that check can repeat for minutes - a hundred identical
     * lines across the injection run that motivated the reserve. Reset when the unrepaired clock
     * arms, not when a cycle fires: one broken stretch is one story, and it can hold, cycle and hold
     * again inside itself. What the reset guarantees is that the *first* line of every new stretch
     * prints, which is the one a rig round reads.
     */
    private var quietHoldReports = 0
    private var quietHoldLastLogMs = 0L
    private var quietHoldSuppressed = 0

    /** The one claim on the release/regain cycle, shared with the projection activity's escalation. */
    private val focusCycleLever = FocusCycleLever()

    /** Takes the lever for one cycle. False when the other escalation already holds it. */
    internal fun beginFocusCycle(): Boolean = focusCycleLever.tryClaim()

    /**
     * Sends the first half of a keyframe cycle.
     *
     * Both escalations go through here, so the release and the [ignoreNextStopRequest] that marks
     * its answering sink stop as expected are written once rather than in two places that have to
     * stay in step.
     */
    internal fun sendKeyframeCycleRelease() {
        ignoreNextStopRequest = true
        send(VideoFocusEvent(gain = false, unsolicited = false))
    }

    /** Hands the lever back. Idempotent - see [FocusCycleLever.release]. */
    internal fun endFocusCycle() = focusCycleLever.release()

    /** Second half of an escalated focus cycle - see [WarmRelaunchKeyframePolicy.FOCUS_CYCLE_GAP_MS]. */
    private val focusCycleGainRunnable = Runnable {
        AppLog.w("AapTransport: retaking video focus to complete the keyframe cycle")
        send(VideoFocusEvent(gain = true, unsolicited = true))
        endFocusCycle()
    }

    /**
     * Armed by the first shed frame of an unrepaired stretch, cancelled by the keyframe that repairs
     * it. This is what makes the escalation reachable at all: recovery requests are throttled to one
     * a second, so a single dropped frame produces exactly one call into
     * [triggerFocusCycleRecovery] - anything that escalated on a *count* of calls could never fire
     * for the one-lost-frame case the fix exists for.
     */
    private val unrepairedCheckRunnable = Runnable { escalateIfStillUnrepaired() }

    /**
     * Asks the phone for a fresh keyframe with a gain-only nudge, and starts the clock that decides
     * whether the nudge was enough.
     *
     * The nudge is measured inert across three hardware rounds - see [KeyframeCycleEscalationPolicy]
     * for the numbers - but it costs one message, does not disturb the running stream the way a
     * release can, and has only ever been tested against one phone. It stays the first response.
     *
     * @param escalatable whether this caller's stream is live enough to earn a focus release if the
     *   nudge goes unanswered. True for the dropped-frame path, which is gated on the decoder having
     *   rendered, and for both decoder paths - a rebuilt or keyframe-starved codec is the case where
     *   the picture is most certainly gone and least able to come back on its own. That last pair
     *   used to pass false, on the grounds that a rebuild belongs to [WarmRelaunchKeyframePolicy]'s
     *   window and two deciders must not reach for the same lever. The lever now has one owner
     *   ([com.andrerinas.openheadunit.connection.CommManager.releaseVideoFocusForKeyframe]), so the
     *   overlap is refused rather than argued about, and the ordering still favours the surface path:
     *   it escalates at 850ms against this one's 2000ms.
     *   [AapVideo]'s corruption path stays false only because it has no rendered-frame signal to
     *   gate on.
     */
    @Synchronized
    private fun triggerFocusCycleRecovery(escalatable: Boolean) {
        AppLog.w("AapTransport: Requesting recovery keyframe (unsolicited focus gain).")
        send(VideoFocusEvent(gain = true, unsolicited = true))

        // Stamped before the returns below, and deliberately on the path that returns early: a
        // stream that is still losing frames is exactly the case where the clock is already running,
        // and that is the case the stamp exists to let the escalation see.
        if (!escalatable) lastWireCorruptionMs = SystemClock.elapsedRealtime()

        if (!escalatable || unrepairedSinceMs != 0L) return
        // Stamped only once the check is actually armed. Setting it without a handler to run the
        // check on would latch the clock with nothing able to clear it but a keyframe, and every
        // later drop would return early on it - the stuck-latch failure this design exists to avoid.
        val handler = sendHandler ?: return
        unrepairedSinceMs = SystemClock.elapsedRealtime()
        quietHoldReports = 0
        quietHoldLastLogMs = 0L
        quietHoldSuppressed = 0
        handler.removeCallbacks(unrepairedCheckRunnable)
        handler.postDelayed(
            unrepairedCheckRunnable,
            KeyframeCycleEscalationPolicy.ESCALATE_AFTER_UNREPAIRED_MS
        )
    }

    /**
     * The picture has been broken for [KeyframeCycleEscalationPolicy.ESCALATE_AFTER_UNREPAIRED_MS]
     * and no keyframe has arrived to repair it. Spend a cycle if the budget allows and the wire has
     * settled - a cycle spent while frames are still arriving broken buys a keyframe that arrives
     * broken too, and stamps the cooldown that then holds off the one that would have worked.
     */
    @Synchronized
    private fun escalateIfStillUnrepaired() {
        val since = unrepairedSinceMs
        if (since == 0L) return

        val now = SystemClock.elapsedRealtime()
        val spent = "$focusCyclesUsedThisSession/${KeyframeCycleEscalationPolicy.MAX_CYCLES_PER_SESSION}"

        val action = KeyframeCycleEscalationPolicy.decide(
            now, since, focusCyclesUsedThisSession, lastFocusCycleMs, lastWireCorruptionMs
        )
        when (action) {
            KeyframeCycleEscalationPolicy.Action.NUDGE -> AppLog.w(
                "AapTransport: picture unrepaired for ${now - since}ms, no cycle available now " +
                    "($spent spent) - waiting for the phone's own keyframe"
            )

            KeyframeCycleEscalationPolicy.Action.WAIT_FOR_QUIET -> {
                if (AuditReportPolicy.shouldReport(quietHoldReports, quietHoldLastLogMs, now)) {
                    val suppressed = quietHoldSuppressed
                    quietHoldSuppressed = 0
                    quietHoldReports++
                    quietHoldLastLogMs = now
                    val suffix =
                        if (suppressed > 0) " (and $suppressed more checks since the last report)" else ""
                    AppLog.w(
                        "AapTransport: picture unrepaired for ${now - since}ms but the stream is " +
                            "still losing frames (last ${now - lastWireCorruptionMs}ms ago) - " +
                            "holding the cycle until it settles ($spent spent)$suffix"
                    )
                } else {
                    quietHoldSuppressed++
                }
            }

            KeyframeCycleEscalationPolicy.Action.CYCLE_FOCUS -> {
                // Resolved before the claim, not after: a release whose regain can never be posted
                // is the one outcome worse than not cycling at all, and it would strand the lever.
                val handler = sendHandler ?: return
                if (!beginFocusCycle()) {
                    // The other escalation holds the lever. Its release will bring the keyframe this
                    // one wanted, so leave the clock running and let that keyframe clear it; spending
                    // the budget on a cycle we are not going to send would lose it for nothing.
                    AppLog.w("AapTransport: picture unrepaired for ${now - since}ms - a focus cycle is already in flight, waiting for it")
                    // Look again once that cycle has had its regain and the keyframe it brings has
                    // had time to land. Returning without re-arming would leave unrepairedSinceMs set
                    // with nothing pending to clear it but the phone's own keyframe a GOP away, and
                    // triggerFocusCycleRecovery() returns early on that latch - so every later drop
                    // would be ignored too. If the other cycle worked, the keyframe has already
                    // zeroed the clock and this check returns at its first line.
                    handler.removeCallbacks(unrepairedCheckRunnable)
                    handler.postDelayed(
                        unrepairedCheckRunnable,
                        KeyframeCycleEscalationPolicy.ESCALATE_AFTER_UNREPAIRED_MS
                    )
                    return
                }
                focusCyclesUsedThisSession++
                lastFocusCycleMs = now
                AppLog.w(
                    "AapTransport: picture unrepaired for ${now - since}ms - cycling video focus " +
                        "($focusCyclesUsedThisSession/${KeyframeCycleEscalationPolicy.MAX_CYCLES_PER_SESSION})"
                )
                sendKeyframeCycleRelease()
                // One shared regain runnable, replaced rather than tracked per cycle. Sound because
                // CYCLE_COOLDOWN_MS keeps two cycles sixty seconds apart against a 400ms regain gap,
                // so two can never be in flight together - see that constant before shortening it.
                handler.removeCallbacks(focusCycleGainRunnable)
                handler.postDelayed(focusCycleGainRunnable, WarmRelaunchKeyframePolicy.FOCUS_CYCLE_GAP_MS)
            }
        }

        // Look again after the cooldown while the picture is still broken and the budget still has
        // something in it. Without this, a cycle the cooldown refused - or one that fired and did not
        // work - would be the end of it for the session, because a drop arriving while the clock is
        // already running deliberately does not re-arm anything. Once the budget is gone nothing is
        // re-armed and the line above has said so.
        if (focusCyclesUsedThisSession < KeyframeCycleEscalationPolicy.MAX_CYCLES_PER_SESSION) {
            // A refused cycle and a held one clear on different clocks. The budget and the cooldown
            // are minute-scale, but a wire that has gone quiet does so in a couple of seconds, and
            // looking again in sixty would hand back everything holding the cycle was meant to save.
            val retryIn = if (action == KeyframeCycleEscalationPolicy.Action.WAIT_FOR_QUIET) {
                KeyframeCycleEscalationPolicy.ESCALATE_AFTER_UNREPAIRED_MS
            } else {
                KeyframeCycleEscalationPolicy.CYCLE_COOLDOWN_MS
            }
            sendHandler?.removeCallbacks(unrepairedCheckRunnable)
            sendHandler?.postDelayed(unrepairedCheckRunnable, retryIn)
        }
    }

    /**
     * A keyframe produced a picture, so whatever was broken is repaired. Stops the clock and
     * disarms the escalation.
     *
     * The signal is the decoder's output, not its input: an access unit that lost a fragment in the
     * middle still scans as a keyframe and is fed like one, and cancelling the escalation on that
     * left a sustained-loss stream with nothing able to ask for a keyframe it could actually decode.
     *
     * Runs on the decoder's output thread. Everything it touches is this object's own state and it
     * never waits on the decoder, which is what keeps it clear of [VideoDecoder.stop] - that holds
     * the decoder's monitor while joining the very thread this runs on.
     */
    @Synchronized
    private fun onKeyframeRepairedPicture() {
        if (unrepairedSinceMs == 0L) return
        unrepairedSinceMs = 0L
        sendHandler?.removeCallbacks(unrepairedCheckRunnable)
    }

    init {
        micRecorder.listener = this
        aapAudio = AapAudio(audioDecoder, audioManager, settings, context)
        aapVideo = AapVideo(videoDecoder, settings) {
            triggerFocusCycleRecovery(escalatable = false)
        }

        // A rebuilt codec resumes on a P-frame and can render nothing until an IDR arrives, which
        // the phone sends on its own ~69s cadence and which nothing in AAP can request. So this is
        // the moment the picture is most certainly broken, and it used to be the moment the only
        // lever that can repair it was switched off: the old wiring abandoned the escalation clock
        // and armed nothing, so a decoder restarting every ten seconds could never reach a cycle.
        videoDecoder.onDecoderError = { _ ->
            triggerFocusCycleRecovery(escalatable = true)
        }

        // Same ask, from a decoder that is deliberately *not* rebuilding while it waits.
        videoDecoder.onKeyframeStarved = {
            triggerFocusCycleRecovery(escalatable = true)
        }

        videoDecoder.onFrameDropped = {
            triggerFocusCycleRecovery(escalatable = true)
        }

        videoDecoder.onKeyframeObserved = {
            onKeyframeRepairedPicture()
        }
    }

    // Synchronized against noteDroppedSensorEvent, whose log line iterates startedSensors from the
    // main thread while this adds from the poll thread.
    @Synchronized
    internal fun startSensor(type: Int) {
        startedSensors.add(type)
    }

    private fun sendEncryptedMessage(data: ByteArray, length: Int): Int {
        // CarLink (open-headunit ae83901e): the writer sends the engine's own records first, in order,
        // then the message; a failed or short write latches, so no later message follows a gap.
        if (tlsWriter.send(data, length)) return 0
        AppLog.w("AapTransport: encrypted write failed or incomplete")
        return -1
    }

    internal fun stop() {
        AppLog.i("AapTransport stopping and sending byebye")
        val byebye = Control.ByeByeRequest.newBuilder()
            .setReason(Control.ByeByeReason.USER_SELECTION)
            .build()
        val msg =
            AapMessage(Channel.ID_CTR, Control.ControlMsgType.MESSAGE_BYEBYE_REQUEST_VALUE, byebye)
        send(msg)
        SystemClock.sleep(150)
        quit(closeLink = true) // CarLink: USB too, its poll thread sat in a bulk read for the 1 s join
    }

    // CarLink (open-headunit d9dabc8e): the phone's ByeBye or the Helper's close marker ends the session
    // by choice; a write that fails right after must not turn that into an error.
    private val quitLock = Any()
    private var peerRequestedClose = false
    internal fun notePeerClose() = synchronized(quitLock) { peerRequestedClose = true }

    internal fun quit(clean: Boolean = false, closeLink: Boolean = false) {
        // CarLink (open-headunit d9dabc8e): the poll and send threads can both call this when a link
        // drops; one claims the callback and its reason under a lock, the other returns.
        val (cb, cleanEnd) = synchronized(quitLock) {
            val callback = onQuit ?: return
            onQuit = null
            callback to (clean || peerRequestedClose)
        }
        AppLog.i("AapTransport quitting (clean=$cleanEnd)")
        cb.invoke(cleanEnd)
        micRecorder.stop()
        micRecorder.listener = null
        sendHandler?.removeCallbacks(focusCycleGainRunnable)
        sendHandler?.removeCallbacks(unrepairedCheckRunnable)
        sendHandler?.removeCallbacks(releaseClusterFocusRunnable)
        pollThread?.quit()
        closeLinkPing() // CarLink
        sendThread?.quit()
        aapAudio.releaseAllFocus()
        aapVideo.release()
        if (clusterVideoUsed) {
            clusterVideo.release()
            com.andrerinas.openheadunit.App.provide(context).clusterVideoDecoder.stop("session ended")
            // The dashboard window can outlive DiAuto's screen, so the session closes it.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    com.andrerinas.openheadunit.hud.ClusterMapScreen.dismiss()
                }
            }
        }

        // Never let a half-finished cycle outlive the transport that owed the regain: the claim is
        // session state, and a stuck one would refuse every cycle of the next session.
        endFocusCycle()

        videoDecoder.onDecoderError = null
        videoDecoder.onKeyframeStarved = null
        videoDecoder.onFrameDropped = null
        videoDecoder.onKeyframeObserved = null

        // CarLink: a stop closes the Wi-Fi socket here (onQuit is already taken, so the poll thread's
        // own quit() is a no-op), so the join below does not wait 1 s for a read that only ended
        // when CommManager closed the link afterwards (tablet 2026-11-03: ~1 s of every wireless stop).
        if (closeLink) connection?.disconnect()
        try {            // Don't join the poll thread from within itself — it would block for the full
            // timeout since the thread can't finish while it's waiting for itself to finish.
            if (Thread.currentThread() != pollThread) pollThread?.join(1000)
            if (Thread.currentThread() != sendThread) sendThread?.join(1000) // CarLink: quit() can now run on the send thread
        } catch (e: InterruptedException) {
            AppLog.e("Failed to join threads", e)
        }

        aapRead = null
        ssl.release()
        pollHandler = null
        sendHandler = null
        pollThread = null
        sendThread = null
    }

    /**
     * Phase 1 of startup: creates the send/poll threads and runs the SSL handshake.
     *
     * Returns `true` on success. On failure, threads are stopped via [quit] before returning.
     * Must be followed by [startReading] (called after the projection surface is ready)
     * to actually start the message loop.
     */
    internal fun startHandshake(connection: AccessoryConnection): Boolean {
        AppLog.i("Start Aap transport handshake for $connection")
        this.connection = connection
        wasUserExit = false
        synchronized(linkPingLock) { linkPingClosed = false } // CarLink: this session may ping again
        synchronized(quitLock) { peerRequestedClose = false } // CarLink (open-headunit d9dabc8e)
        // This object outlives a session and is re-armed for the next one, so a stamp left by the
        // previous phone would read as a live link for the first seconds of this one.
        lastMessageReceivedMs = 0L
        linkGapMonitor.reset()

        sendThread = HandlerThread("AapTransport:Handler::Send", Process.THREAD_PRIORITY_AUDIO)
        sendThread!!.start()
        sendHandler = Handler(sendThread!!.looper, sendHandlerCallback)
        sendHandler?.post { LegacyOptimizer.setHighPriority() }

        pollThread = HandlerThread("AapTransport:Handler::Poll", Process.THREAD_PRIORITY_AUDIO)
        pollThread!!.start()
        pollHandler = Handler(pollThread!!.looper, pollHandlerCallback)
        pollHandler?.post { LegacyOptimizer.setHighPriority() }

        // No sleep needed here: Handler(thread.looper, ...) already blocks internally until the
        // HandlerThread's Looper is ready (via HandlerThread.getLooper() → wait/notifyAll).

        if (!handshake(connection)) {
            quit()
            AppLog.e("Handshake failed")
            return false
        }

        return true
    }

    /**
     * Phase 2 of startup: creates [AapRead] and posts the first [MSG_POLL] to begin the
     * inbound message loop.
     *
     * Must only be called after [startHandshake] has returned `true` **and** after the
     * projection surface has been set on the [VideoDecoder]. This guarantees that no video
     * frame is ever decoded before a render target exists.
     */
    internal fun startReading() {
        AppLog.i("Start Aap transport read loop")
        aapRead = AapRead.Factory.create(
            connection!!,
            this,
            micRecorder,
            aapAudio,
            aapVideo,
            settings,
            context,
            onAaMediaMetadata,
            onAaPlaybackStatus
        )
        pollHandler?.sendEmptyMessage(MSG_POLL)
    }

    private fun handshake(connection: AccessoryConnection): Boolean {
        lastHandshakeFailure = HandshakeFailure.OTHER
        try {
            val isUsb = connection !is SocketAccessoryConnection && !connection.isSingleMessage
            // CarLink: no pre-handshake sleep (upstream: 500 ms "for AA 16.4+ stability"). The drain
            // below clears stale bytes, the version request is retried, and a phone left in an old
            // session is reset by CarLink before this runs (S25/AA 17.8 measured).

            val version = Messages.versionRequest
            var ret = -1
            var attempt = 0
            var received = false
            // Separates "the peer is not answering" from "our own link broke". Only the first
            // is worth reporting upwards: it is the one the user can do something about.
            var peerSentBytes = false
            var transportError = false
            var draining = isUsb
            var drained = 0
            // CarLink (open-headunit 67bcae27): read whole envelopes by their declared length.
            // Bounded reads leave the following TLS frame in the socket/USB receive buffer, and
            // one reader across retries keeps a partial response a timeout cut in two.
            // CarLink (open-headunit fbe128d0): a dongle or a phone left in an old session can still
            // send that session's encrypted envelopes after the drain goes quiet. Consume them by
            // their wire length here; TLS negotiation stays strict.
            // CarLink (open-headunit 754e257e): the same reader drains before the request, so an
            // idle gap cannot discard a partial header or body.
            val frames = HandshakeFrameReader(SystemClock::elapsedRealtime, if (isUsb) 100 else 1,
                skipEncryptedFrames = true) { bytes, length, timeout ->
                val count = connection.recvBlocking(bytes, length, timeout, false)
                if (draining) {
                    if (count > 0) drained += count
                } else {
                    if (count < 0) transportError = true   // EOF or IOException (or a USB timeout)
                    if (count > 0) peerSentBytes = true
                }
                ret = count
                count
            }
            if (isUsb) {
                // Drain stale data left in the USB pipe from a previous session. MUST ONLY be run
                // on USB; on TCP sockets, draining discards initial response bytes!
                // CarLink (open-headunit 754e257e): complete old frames are discarded until the
                // first idle read, within 500 ms; a partial one stays with the reader.
                val drainDeadline = SystemClock.elapsedRealtime() + 500
                try {
                    while (connection.isConnected && frames.readFrame(drainDeadline, stopOnIdle = true) != null) {
                        // Cleartext frames predate our request; encrypted ones are skipped inside.
                    }
                } catch (e: java.io.IOException) {
                    // The reopened link may start inside an old frame. No answer to our request
                    // exists yet, so discard unframed bytes until idle within the same budget.
                    // After the VersionRequest an unknown boundary still fails closed.
                    AppLog.i("Handshake: Discarding unframed USB data before version request")
                    frames.discardPendingFrame()
                    val discard = ByteArray(Messages.DEF_BUFFER_LENGTH)
                    while (connection.isConnected && drainDeadline - SystemClock.elapsedRealtime() >= 100) {
                        val n = try { connection.recvBlocking(discard, discard.size, 100, false) } catch (_: Exception) { -1 }
                        if (n <= 0) break
                        drained += n
                    }
                }
                frames.skipPendingFrame() // CarLink (open-headunit 7d6ebd35)
                if (drained > 0) {
                    AppLog.i("Handshake: Drained $drained bytes of stale USB data before version request")
                }
            }
            draining = false

            AppLog.d("Handshake: Starting version request. TS: ${SystemClock.elapsedRealtime()}")
            // Outer deadline prevents the loop from running for minutes on an unresponsive device.
            // CarLink (open-headunit 67bcae27): the first two receive windows allow 2 s each; the
            // last uses the remaining budget. Partial frames retain their bytes, but never extend
            // this deadline.
            val versionDeadline = SystemClock.elapsedRealtime() + HANDSHAKE_TIMEOUT_MS
            var versionFrameSize = 0
            val versionRequests = HandshakeMessagePolicy.versionRequests(isUsb) // CarLink (open-headunit 68c2bbb5)
            while (attempt < versionRequests && connection.isConnected) {
                if (SystemClock.elapsedRealtime() >= versionDeadline) {
                    AppLog.e("Handshake: Version exchange timed out after $attempt attempt(s).")
                    return false
                }
                attempt++
                ret = connection.sendBlocking(version, version.size,
                    minOf(2000L, versionDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(1).toInt())
                AppLog.d("Handshake: Version request sent. ret: $ret. attempt: $attempt. TS: ${SystemClock.elapsedRealtime()}")
                if (ret != version.size) {
                    AppLog.w("Handshake: Version request send failed (ret=$ret), attempt $attempt")
                    transportError = true
                    // CarLink (open-headunit 67bcae27): re-sending after a partial write would put
                    // a second header inside the first frame. Start a fresh connection instead.
                    // CarLink (open-headunit 754e257e): except on USB when the whole request fits
                    // one packet of the OUT endpoint: the phone got all of it or none, and a late
                    // duplicate answer is skipped by the TLS reader.
                    if (ret < 0 && isUsb && connection.isConnected && version.size <= connection.outMaxPacketSize &&
                        attempt < versionRequests && versionDeadline - SystemClock.elapsedRealtime() > 200) {
                        SystemClock.sleep(200)
                        continue
                    }
                    return false
                }

                AppLog.d("Handshake: Waiting for version response. TS: ${SystemClock.elapsedRealtime()}")
                // Inner loop: drain messages until we see channel=0 type=2 (VERSION_RESPONSE).
                // On first connection the phone may send a proactive message (e.g. a ping or a
                // status) before the version response arrives. Accepting any non-empty read as
                // "version response received" would hand a random payload to the SSL layer and
                // cause a 15 s timeout. Instead, discard unexpected messages and keep reading
                // until the deadline expires.
                // The last request waits out the whole budget: a USB dongle relaying over WiFi can
                // answer after 6 s, and giving up there leaves its answers for the next attempt.
                val recvDeadline = if (attempt < versionRequests) minOf(versionDeadline, SystemClock.elapsedRealtime() + 2000)
                    else versionDeadline
                while (SystemClock.elapsedRealtime() < recvDeadline) {
                    // Known encrypted envelopes are consumed by length. An unknown header has no safe
                    // skip boundary: its IOException ends the handshake through the catch below.
                    val frame = frames.readFrame(recvDeadline) ?: break
                    if (HandshakeMessagePolicy.isTerminalResponse(frame)) {
                        AppLog.e("Handshake: peer terminated version negotiation")
                        return false
                    }
                    if (HandshakeMessagePolicy.isLateVersionResponse(frame)) {
                        AppLog.i("Handshake: Version response received (len=${frame.size}, attempt=$attempt).")
                        received = true
                        versionFrameSize = frame.size
                        break
                    }
                    // Wrong message — log and keep draining.
                    val ch   = frame[0].toInt() and 0xFF
                    val type = ((frame[4].toInt() and 0xFF) shl 8) or (frame[5].toInt() and 0xFF)
                    AppLog.w("Handshake: Ignoring unexpected message " +
                             "(ch=$ch, type=0x${type.toString(16)}, len=${frame.size}). " +
                             "Waiting for VERSION_RESPONSE.")
                }
                if (received) break
                AppLog.w("Handshake: No VERSION_RESPONSE within ${if (attempt < versionRequests) "2s" else "the handshake budget"} (attempt $attempt), ret=$ret")
                SystemClock.sleep(200)
            }

            if (!received) {
                AppLog.e("Handshake: Version request/response failed after $attempt attempt(s). last ret: $ret")
                if (!peerSentBytes && !transportError) {
                    lastHandshakeFailure = HandshakeFailure.PEER_SILENT
                    AppLog.e(
                        "Handshake: the peer accepted the connection and then sent nothing at all. " +
                            "Our link is fine — every read timed out rather than failing. On the WiFi " +
                            "head unit server path this means Android Auto's server on the phone is " +
                            "still bound to an earlier connection; it does not recover on its own and " +
                            "has to be stopped and started again in Android Auto's developer settings."
                    )
                }
                return false
            }
            AppLog.i("Handshake: Version response recv ret: %d", versionFrameSize)

            AppLog.d("Handshake: Starting SSL handshake via performHandshake(). TS: ${SystemClock.elapsedRealtime()}")
            if (!ssl.performHandshake(connection)) {
                AppLog.e("Handshake: SSL performHandshake failed.")
                return false
            }

            ssl.postHandshakeReset()
            (ssl as? AapSslContext)?.onPeerClose = ::notePeerClose // CarLink (open-headunit d9dabc8e)
            ssl.setControlRecordListener { // CarLink (open-headunit ae83901e)
                sendHandler?.post {
                    if (!tlsWriter.flushControl()) quit()
                }
            }
            AppLog.d("Handshake: SSL buffers reset after handshake.")

            AppLog.d("Handshake: SSL handshake complete. TS: ${SystemClock.elapsedRealtime()}")
            // Status = OK
            val status = Messages.statusOk
            ret = connection.sendBlocking(status, status.size, 2000)
            AppLog.d("Handshake: Status OK sent. ret: $ret. TS: ${SystemClock.elapsedRealtime()}")
            if (ret < 0) {
                AppLog.e("Handshake: Status request sendEncrypted ret: $ret")
                return false
            }

            AppLog.i("Handshake: Status OK sent: %d", ret)
            AppLog.d("Handshake: Handshake successful. TS: ${SystemClock.elapsedRealtime()}")

            lastHandshakeFailure = HandshakeFailure.NONE
            return true
        } catch (e: Exception) {
            AppLog.e("Handshake failed with exception", e)
            return false
        }
    }

    fun send(keyCode: Int, isPress: Boolean) {
        val aapKeyCode = KeyCode.convert(keyCode)

        if (keyCode == KeyEvent.KEYCODE_N) {
            val intent = Intent(AapService.ACTION_REQUEST_NIGHT_MODE_UPDATE)
            intent.setPackage(context.packageName)
            context.sendBroadcast(intent)
            return
        }

        if (aapKeyCode == KeyEvent.KEYCODE_UNKNOWN) {
            AppLog.i("Unknown: $keyCode")
        }

        val ts = SystemClock.elapsedRealtime()
        if (aapKeyCode == KeyEvent.KEYCODE_SOFT_LEFT || aapKeyCode == KeyEvent.KEYCODE_SOFT_RIGHT) {
            if (isPress) {
                val delta = if (aapKeyCode == KeyEvent.KEYCODE_SOFT_LEFT) -1 else 1
                send(ScrollWheelEvent(ts, delta))
            }
            return
        }

        send(KeyCodeEvent(ts, aapKeyCode, isPress))
    }

    fun send(sensor: SensorEvent): Boolean {
        if (isAlive && startedSensors.contains(sensor.sensorType)) {
            send(sensor as AapMessage)
            return true
        }
        noteDroppedSensorEvent(sensor.sensorType)
        return false
    }

    /**
     * A dropped sensor event is worth knowing about once, not once per event. LOCATION resends on
     * a timer for the whole session, so logging every drop would bury everything else in a log a
     * reporter attaches to an issue. Report the first drop of a type straight away, then a running
     * count at most every [SENSOR_DROP_LOG_INTERVAL_MS] for as long as it keeps happening.
     */
    @Synchronized
    private fun noteDroppedSensorEvent(sensorType: Int) {
        val previous = droppedSensorEvents[sensorType] ?: 0
        droppedSensorEvents[sensorType] = previous + 1

        val now = SystemClock.elapsedRealtime()
        if (previous > 0 && now - lastSensorDropLogMs < SENSOR_DROP_LOG_INTERVAL_MS) {
            return
        }
        lastSensorDropLogMs = now
        AppLog.i("AapTransport: dropping sensor events, isAlive=$isAlive startedSensors=$startedSensors droppedByType=$droppedSensorEvents")
    }

    fun send(message: AapMessage) {
        val handler = sendHandler
        if (handler == null) {
            AppLog.i("Cannot send message, handler is null (quitting?)")
        } else {
            if (AppLog.LOG_VERBOSE) {
                AppLog.v(message.toString())
            }
            val msg = handler.obtainMessage(MSG_SEND, 0, message.size, message.data)
            handler.sendMessage(msg)
        }
    }

    /** Whether the main projection surface is up, so the phone may be told to project now. */
    internal fun hasVideoSurface(): Boolean = videoDecoder.hasValidSurface()

    internal fun gainVideoFocus() {
        context.sendBroadcast(ProjectionActivityRequest())
    }

    internal fun sendMediaAck(channel: Int) {
        send(MediaAck(channel, sessionIds.get(channel)))
    }

    internal fun setSessionId(channel: Int, sessionId: Int) {
        sessionIds.put(channel, sessionId)
    }

    /** Whether the phone has started a media session on [channel] in this connection. */
    internal fun isChannelStarted(channel: Int): Boolean = sessionIds.indexOfKey(channel) >= 0

    /** The phone set up the dashboard sink: grant it focus now, or once the main screen streams. */
    @Synchronized
    internal fun requestClusterFocus() {
        if (!mainVideoStreaming) {
            if (!clusterFocusPending) AppLog.i("Dashboard video focus held until the main screen streams")
            clusterFocusPending = true
            return
        }
        clusterFocusPending = true
        releaseClusterFocus()
    }

    /** Main-screen video arrived. The first time, schedules the held dashboard focus. */
    internal fun onMainVideoData() {
        if (mainVideoStreaming) return
        synchronized(this) {
            if (mainVideoStreaming) return
            mainVideoStreaming = true
            if (!clusterFocusPending) return
        }
        sendHandler?.postDelayed(releaseClusterFocusRunnable, CLUSTER_FOCUS_DELAY_MS)
    }

    @Synchronized
    private fun releaseClusterFocus() {
        if (!clusterFocusPending) return
        clusterFocusPending = false
        AppLog.i("Granting dashboard video focus")
        send(VideoFocusEvent(gain = true, unsolicited = true, channel = Channel.ID_CLUSTER_VID))
    }

    override fun onMicDataAvailable(mic_buf: ByteArray, mic_audio_len: Int) {
        if (mic_audio_len > 64) {  // If we read at least 64 bytes of audio data
            val length = mic_audio_len + 12  // 4 header + 8 timestamp + PCM
            val data = ByteArray(length)
            data[0] = Channel.ID_MIC.toByte()
            data[1] = 0x0b
            // Timestamp at byte 4 so the full 8 bytes are inside the encrypted payload (HEADER_SIZE=4)
            Utils.put_time(4, data, SystemClock.elapsedRealtime())
            System.arraycopy(mic_buf, 0, data, 12, mic_audio_len)
            send(AapMessage(Channel.ID_MIC, 0x0b.toByte(), -1, 2, length, data))
        }
    }

    companion object {
        private const val MSG_POLL = 1
        private const val MSG_SEND = 2
        // Maximum wall-clock time allowed for the version-exchange phase of the AAP handshake.
        // Prevents the retry loop from blocking for minutes on an unresponsive USB device.
        private const val HANDSHAKE_TIMEOUT_MS = 10_000L
        /** CarLink: resolution of the head unit's ping timer. */
        private const val LINK_PING_TICK_MS = 250L
        private const val SENSOR_DROP_LOG_INTERVAL_MS = 30_000L
        // How long main-screen video must have been arriving before the dashboard is given focus.
        private const val CLUSTER_FOCUS_DELAY_MS = 1_500L
    }
}
