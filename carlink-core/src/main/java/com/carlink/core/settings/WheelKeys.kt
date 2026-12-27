package com.carlink.core.settings

import android.view.KeyEvent

/**
 * What a learned steering-wheel button does (Settings › Car › Steering-wheel buttons). Each action
 * is the standard Android key both engines already handle: DiPlay's CarPlay screen opens Siri on
 * VOICE_ASSIST, answers or ends a CarPlay call on CALL/ENDCALL and sends the media keys to CarPlay;
 * DiAuto sends them to the phone (VOICE_ASSIST as Android Auto's SEARCH).
 *
 * The navigation actions (LEFT to HOME) move CarPlay's focus through its knob HID (a turn per press,
 * select, back, home) and go to Android Auto as keys; [autoKeyCode] differs where Android Auto has a
 * better key: its rotary turn (SOFT_LEFT/RIGHT, a scroll step) for a knob's left and right.
 *
 * [CARLINK] is CarLink's own: it opens and closes the floating switcher's panel over the projection
 * and never reaches the phone (no standard key; left out of every engine mapping below).
 */
enum class WheelAction(val standardKeyCode: Int, val autoKeyCode: Int = standardKeyCode) {
    VOICE(KeyEvent.KEYCODE_VOICE_ASSIST),
    ANSWER(KeyEvent.KEYCODE_CALL),
    HANG_UP(KeyEvent.KEYCODE_ENDCALL),
    PLAY_PAUSE(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE),
    NEXT(KeyEvent.KEYCODE_MEDIA_NEXT),
    PREVIOUS(KeyEvent.KEYCODE_MEDIA_PREVIOUS),
    LEFT(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_SOFT_LEFT),
    RIGHT(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_SOFT_RIGHT),
    UP(KeyEvent.KEYCODE_DPAD_UP),
    DOWN(KeyEvent.KEYCODE_DPAD_DOWN),
    SELECT(KeyEvent.KEYCODE_DPAD_CENTER),
    BACK(KeyEvent.KEYCODE_BACK),
    HOME(KeyEvent.KEYCODE_HOME),
    CARLINK(KeyEvent.KEYCODE_UNKNOWN),
    ;

    /** Moves focus, selects, goes back or home, rather than a media, call or voice key. */
    val isNavigation: Boolean get() = ordinal in LEFT.ordinal..HOME.ordinal

    /** A key for the phone (CarPlay or Android Auto); [CARLINK] stays with CarLink. */
    val forPhone: Boolean get() = this != CARLINK
}

/**
 * The learned buttons, one key code per action, and their translation for each engine. Pure, so it
 * is unit tested; stored in [UnifiedSettings.wheelKeys] and written at each session start.
 */
object WheelKeys {
    /**
     * Keys a button cannot be learned as: volume must keep working (Android Auto never sees it
     * anyway), and Home and Power belong to the system. Back is the Back action's alone ([canLearn] with the action).
     */
    fun canLearn(keyCode: Int): Boolean = keyCode > KeyEvent.KEYCODE_UNKNOWN && keyCode !in reserved

    /** [canLearn], and the car's Back button (it acts as Android's Back key) for the Back action. */
    fun canLearn(action: WheelAction, keyCode: Int): Boolean =
        canLearn(keyCode) || (action == WheelAction.BACK && keyCode == KeyEvent.KEYCODE_BACK)

    private val reserved = setOf(
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
    )

    /** [keys] with [keyCode] for [action]; a key belongs to one action, so it leaves any other. */
    fun assign(keys: Map<WheelAction, Int>, action: WheelAction, keyCode: Int): Map<WheelAction, Int> =
        keys.filterValues { it != keyCode } + (action to keyCode)

    /**
     * Buttons CarLink swallows ([UnifiedSettings.ignoredWheelKeys]): a button without an action still does its
     * normal job, which doubles it where the car's own Bluetooth acts on it too (#245). A button is ignored
     * or has an action, never both.
     */
    fun ignore(settings: UnifiedSettings, keyCode: Int): UnifiedSettings = settings.copy(
        wheelKeys = settings.wheelKeys.filterValues { it != keyCode }, ignoredWheelKeys = settings.ignoredWheelKeys + keyCode)

    /** [keys] as the learned buttons; one that got an action is no longer ignored. */
    fun learned(settings: UnifiedSettings, keys: Map<WheelAction, Int>): UnifiedSettings =
        settings.copy(wheelKeys = keys, ignoredWheelKeys = settings.ignoredWheelKeys - keys.values.toSet())

    fun encodeIgnored(keys: Set<Int>): String = keys.sorted().joinToString(",")

    fun decodeIgnored(text: String?): Set<Int> =
        text.orEmpty().split(',').mapNotNull { it.trim().toIntOrNull()?.takeIf(::canLearn) }.toSet()

    /** Physical key code → the standard key code, for the CarPlay screen. A key that already is its action's key is left out. */
    fun remap(keys: Map<WheelAction, Int>): Map<Int, Int> =
        keys.entries.filter { it.key.forPhone && it.value != it.key.standardKeyCode }.associate { it.value to it.key.standardKeyCode }

    /**
     * DiAuto's `key-codes` set (Settings.keyCodes): "logical-physical", applied by CommManager.sendKey to every route.
     * Back is always listed, even as "4-4": that is what makes the projection send Back to the phone (ProjectionKeyPolicy).
     */
    fun diAutoKeyCodes(keys: Map<WheelAction, Int>): Set<String> =
        keys.filter { (action, physical) -> action.forPhone && (physical != action.autoKeyCode || action == WheelAction.BACK) }
            .map { (action, physical) -> "${action.autoKeyCode}-$physical" }.toSet()

    /** The learned keys CarPlay's knob handles (DiPlay's `CarPlayHostIntegration.knobKeys`), also on a touchscreen. */
    fun carPlayKnobKeys(keys: Map<WheelAction, Int>): Set<Int> =
        keys.filterKeys { it.isNavigation }.values.toSet()

    /** A learned answer or hang-up key needs DiPlay's call-key handling on (`BydOutputSettings.carPlayCallControls`). */
    fun needsCarPlayCallKeys(keys: Map<WheelAction, Int>): Boolean =
        WheelAction.ANSWER in keys || WheelAction.HANG_UP in keys

    fun encode(keys: Map<WheelAction, Int>): String = keys.entries.joinToString(",") { "${it.key.name}=${it.value}" }

    /** Unknown actions and broken entries (another version, a hand edit) are dropped. */
    fun decode(text: String?): Map<WheelAction, Int> = text.orEmpty().split(',').mapNotNull { entry ->
        val (name, code) = entry.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
        val action = WheelAction.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
        code.toIntOrNull()?.takeIf { canLearn(action, it) }?.let { action to it }
    }.toMap()
}
