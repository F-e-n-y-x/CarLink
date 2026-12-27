package com.carlink.core.connection.aa

/**
 * Broadcasts between [com.carlink.core.connection.AndroidAutoAdapter] (main process) and
 * [AaCommandReceiver] / [AaEngineHooks] (the ":aa" process). Every broadcast is explicit
 * (setClass or setPackage) and every receiver is unexported, so no other app can drive or read the
 * engine.
 *
 * Broadcasts rather than a bound service: a bound connection from the main process would keep
 * ":aa" alive and raise its priority for the app's whole life, and v1's broadcasts are proven on the
 * user's tablet. Delivery order between two broadcasts from one process to one receiver is kept.
 *
 * The action strings keep their com.carlink.app values from before the library moved to
 * com.carlink.core: they are a wire format between the two processes, not a package reference.
 */
internal object AaProtocol {
    const val ENGINE_PROCESS_SUFFIX = ":aa"

    // ---- main → ":aa" (manifest receiver; starts the process) ----
    const val ACTION_COMMAND = "com.carlink.app.action.AA2_COMMAND"
    const val EXTRA_COMMAND = "command"
    /** Correlates a stop with its acknowledgement. */
    const val EXTRA_TOKEN = "token"
    /** The ":aa" stop epoch a self-sent command (the USB permission reply) was issued under; a later stop makes it stale. */
    const val EXTRA_EPOCH = "epoch"
    const val EXTRA_ADDRESS = "address"
    const val EXTRA_USB_DEVICE = "usb_device"
    /** [com.carlink.core.settings.VehicleProfile] name; gates BYD-only engine behaviour. */
    const val EXTRA_VEHICLE_PROFILE = "vehicle_profile"

    const val COMMAND_START_WIRELESS = "start_wireless"
    const val COMMAND_START_USB = "start_usb"
    /** Android Auto on this screen: DiAuto's Self Mode against Android Auto's head unit server (127.0.0.1:5277). */
    const val COMMAND_START_SELF = "start_self"
    const val COMMAND_STOP = "stop"
    /** Interface size now ([EXTRA_SIZE_PERCENT]); answered by [KIND_SIZE] `live=true|false`. */
    const val COMMAND_SET_SIZE = "set_size"
    const val EXTRA_SIZE_PERCENT = "size_percent"
    const val COMMAND_REPORT = "report"
    /** The stereo's voice key: open (or close) the phone's Google Assistant, as a wheel voice button does. */
    const val COMMAND_VOICE = "voice"
    /** A wheel media key ([EXTRA_KEY_CODE], a standard Android key code) pressed and released once, as the car hands it to CarLink. */
    const val COMMAND_KEY = "key"
    const val EXTRA_KEY_CODE = "key_code"
    /** Whether the main process is registered with the car's FCE key service ([EXTRA_LISTENING]); sent once a session is up. */
    const val COMMAND_CAR_KEYS = "car_keys"
    const val EXTRA_LISTENING = "listening"
    /** Wake the chosen phone again on an armed, idle engine (DiAuto's manual poke is a single 20 s hold). */
    const val COMMAND_POKE = "poke"
    /**
     * Send the accessory switch again to a phone stuck in accessory mode from an earlier session, so
     * it re-enumerates and the next handshake reads a clean stream (RELIABILITY_AUDIT K2).
     */
    const val COMMAND_RESWITCH_USB = "reswitch_usb"
    /** ":aa" → ":aa": the answer to CarLink's own USB permission request (PendingIntent). */
    const val COMMAND_USB_PERMISSION = "usb_permission"

    // ---- ":aa" → main (runtime receivers in the adapter) ----
    /** CommManager's connection state. */
    const val ACTION_STATE = "com.carlink.app.action.AA2_STATE"
    const val EXTRA_CONNECTION = "connection"
    const val EXTRA_MESSAGE = "message"
    const val EXTRA_SERVICE_RUNNING = "service_running"
    /** The ":aa" process that sent the report: another one under a session means the first died. */
    const val EXTRA_PID = "pid"
    /** True once the current session rendered a video frame. */
    const val EXTRA_FIRST_FRAME = "first_frame"

    /** An engine event (HostIntegration.EngineEvent name) or one of the receiver's own kinds below. */
    const val ACTION_EVENT = "com.carlink.app.action.AA2_EVENT"
    const val EXTRA_KIND = "kind"
    const val EXTRA_DETAIL = "detail"

    /** The receiver could not start AapService (background start refused, …). */
    const val KIND_START_REFUSED = "CARLINK_START_REFUSED"
    /** CarLink was not in front, so Home was opened before AapService started (while-in-use). */
    const val KIND_BROUGHT_TO_FRONT = "CARLINK_BROUGHT_TO_FRONT"
    /** The USB device was not given, or vanished before the switch. */
    const val KIND_USB_DEVICE_MISSING = "CARLINK_USB_DEVICE_MISSING"
    /** The phone did not take the Android Open Accessory switch. */
    const val KIND_AOA_SWITCH_FAILED = "CARLINK_AOA_SWITCH_FAILED"
    /** The phone was already in accessory mode at plug-in but never started Android Auto: it needs a re-plug. */
    const val KIND_AOA_STALE = "CARLINK_AOA_STALE"
    /** The result of [COMMAND_RESWITCH_USB] (`result=true|false|busy|no-accessory`). */
    const val KIND_AOA_RESWITCH = "CARLINK_AOA_RESWITCH"
    /** The answer to [COMMAND_SET_SIZE]: `live=true` when it applied without a reconnect. */
    const val KIND_SIZE = "CARLINK_SIZE"
    /** What the receiver did with a wireless start ([WirelessStartDecision] name in the detail). */
    const val KIND_START_DECISION = "CARLINK_START_DECISION"

    /**
     * The phone started ("true") or stopped ("false") playing, or its session ended ("false"). Sent only on
     * head units with the FCE source service, where the main process decides who gets the sound (FceWheelKeys).
     */
    const val KIND_PHONE_PLAYING = "CARLINK_PHONE_PLAYING"

    /** Something the driver should read; the detail is the host's name for it ([com.carlink.core.connection.EngineHints]). */
    const val KIND_HINT = "CARLINK_HINT"

    /** The stop finished: AapService is gone and the Wi-Fi Direct group was handled. */
    const val ACTION_STOPPED = "com.carlink.app.action.AA2_STOPPED"
    const val EXTRA_SERVICE_STOPPED = "service_stopped"
    /** True: no group of CarLink's is up; false: one is still up; absent: could not tell. */
    const val EXTRA_GROUP_RELEASED = "group_released"
    /** On [COMMAND_STOP]: leave Android Auto's own Wi-Fi Direct group up for the restart that follows. */
    const val EXTRA_KEEP_GROUP = "keep_group"
    /** With [EXTRA_KEEP_GROUP]: release the kept group after this many ms (a driver Disconnect's grace); absent or 0: until the next start or stop. */
    const val EXTRA_GRACE_MILLIS = "grace_millis"

    // ---- EV routing (issue #115, design/EV_ROUTING_ANDROID_AUTO.md) ----
    /**
     * A battery reading for the running session ([EXTRA_BATTERY_PERCENT] …). Handled at once in
     * `onReceive`, not on the command queue, which a USB start blocks for seconds.
     */
    const val COMMAND_BATTERY = "battery"
    /** On every start: the pack to announce (Wh). Absent: the car is not announced as an EV. */
    const val EXTRA_EV_CAPACITY_WH = "ev_capacity_wh"
    /** On every start: [com.carlink.core.ev.EvCarModel] name, for the energy model's body. */
    const val EXTRA_EV_MODEL = "ev_model"
    /** On every start: the charging inlets, Android Auto wire numbers. */
    const val EXTRA_EV_PLUGS = "ev_plugs"
    /** On every start: the % at and below which the phone is told the battery is low. */
    const val EXTRA_EV_LOW_PERCENT = "ev_low_percent"
    /** A reading (on [COMMAND_BATTERY], and on a start when one is at hand). */
    const val EXTRA_BATTERY_PERCENT = "battery_percent"
    const val EXTRA_BATTERY_RANGE_KM = "battery_range_km"
    const val EXTRA_BATTERY_CHARGING = "battery_charging"
    /** `SystemClock.elapsedRealtime()` of the reading: the same clock in both processes. */
    const val EXTRA_BATTERY_TAKEN_AT = "battery_taken_at"
    /** With a battery reading, when the car reports it: outside °C (int). */
    const val EXTRA_OUTSIDE_C = "outside_c"

    /** CommManager.ConnectionState names, in session order. */
    const val CONNECTION_DISCONNECTED = "Disconnected"
    const val CONNECTION_CONNECTING = "Connecting"
    const val CONNECTION_CONNECTED = "Connected"
    const val CONNECTION_STARTING_TRANSPORT = "StartingTransport"
    const val CONNECTION_HANDSHAKE_COMPLETE = "HandshakeComplete"
    const val CONNECTION_TRANSPORT_STARTED = "TransportStarted"
    const val CONNECTION_ERROR = "Error"

    /** Parses an engine event detail (`key=value;key=value`). */
    fun parseDetail(detail: String?): Map<String, String> =
        detail.orEmpty().split(';').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
        }.toMap()
}
