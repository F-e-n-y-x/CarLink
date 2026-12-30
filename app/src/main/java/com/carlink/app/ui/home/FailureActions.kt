package com.carlink.app.ui.home

import com.carlink.core.core.LinkProblem
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.settings.WirelessPath

/** What a failure offers besides Back and the report. FailureScreen.kt words them. */
internal enum class FailureAction {
    /** [oneTapFix]: a switch, a permission, a system screen. Coming back checks again. */
    ONE_TAP_FIX,
    RETRY,
    /** Wi-Fi Direct for this attempt; the saved connection type stays. */
    DIRECT_ONCE,
    /** Wi-Fi Direct once made the stereo restart, so CarLink skips it: lift that and try it. Never leads. */
    TRY_DIRECT_AGAIN,
    /** After [DIRECT_ONCE] failed: the saved connection type again. */
    USUAL_WAY,
    /** The Wi-Fi password: missing, or perhaps wrong. */
    ENTER_WIFI,
    /** Same Wi-Fi for the network this screen is on now. */
    USE_CURRENT_WIFI,
    WIFI_SETTINGS,
    /** Closes the Wi-Fi Direct connection something else left open, then connects. It may be in use, so only on a tap. */
    FREE_WIFI_DIRECT,
    PAIR,
    BLUETOOTH_SETTINGS,
    /** This screen's own Bluetooth instead of the stereo's module (#129, #183). */
    SCREEN_BLUETOOTH,
    /** Forget the phone and pair again; asks first. */
    REPAIR,
    /** "Use Android Auto" / "Use CarPlay": sets this phone's type and connects with the right engine. */
    USE_OTHER_TYPE,
    /** "Wrong phone type?": opens the type question for this phone. */
    CHOOSE_TYPE,
    CABLE_HELP,
    /** From the cable to Bluetooth and Wi-Fi. */
    GO_WIRELESS,
    /** iPhone charging over USB, chosen right here (#97). */
    LESS_CHARGING,
    LIGHT_PICTURE,
    PICTURE_SETTINGS,
    /** Freeze an FYT stereo's own Car Link 2.0, which holds the Bluetooth module, and connect again. */
    CAR_LINK_APP,
    AA_SETTINGS,
    /** How to start Android Auto's head unit server, step by step. */
    SERVER_STEPS,
    /** Android's page of CarLink itself: a permission Android no longer asks for is given there. */
    APP_PAGE,
    OTHER_PHONE,
    DIAGNOSTICS,
}

/** What decides a failure's fixes. */
internal data class FailureFacts(
    val problem: LinkProblem?,
    val path: WirelessPath? = null,
    /** Null: Android Auto on this screen itself. */
    val transport: Transport? = Transport.WIRELESS,
    /** Wi-Fi Direct works here; false too where it restarts the stereo ([directBlocked]). */
    val wifiDirectHere: Boolean = true,
    val directBlocked: Boolean = false,
    /** The failed attempt was "Use Wi-Fi Direct once". */
    val directOnce: Boolean = false,
    /** The wireless paths tried before this failure: Automatic may have tried Wi-Fi Direct first. */
    val tried: List<WirelessPath> = emptyList(),
    val canRepair: Boolean = false,
    val otherWifiKnown: Boolean = false,
    val passwordUnsure: Boolean = false,
    val likelyKind: PhoneKind? = null,
    val bluetoothFailures: Int = 0,
    val overModule: Boolean = false,
    /** Wired CarPlay started and dropped, and the iPhone may still be charged more slowly. */
    val lessCharging: Boolean = false,
    /** Picture is set to Light already. */
    val lightPicture: Boolean = false,
    /** An FYT stereo's own Car Link app is installed and enabled. */
    val carLinkApp: Boolean = false,
    /** A phone on the cable that could connect wirelessly here. */
    val canGoWireless: Boolean = false,
)

/** From this many unanswered attempts in a row, a failure also asks whether the phone's type is right. */
private const val REPEATED_FAILURES = 2

/** The rows that fit beside the hero on a 7-inch stereo without scrolling. */
private const val MOST_WAYS = 4

/**
 * A failure's fixes, the most likely one first: that is the blue button, the others are "Other things to try".
 * Never empty, and never only a repeat of what just failed (docs/FAILURES.md lists them; FailureActionsTest checks).
 */
internal fun failureActions(f: FailureFacts): List<FailureAction> {
    val problem = f.problem
    val usb = f.transport == Transport.USB
    // This screen's own link, where the attempt was not on it. The head unit server needs no Bluetooth, Wi-Fi Direct does.
    val direct = when {
        f.transport != Transport.WIRELESS || f.directOnce || f.path == WirelessPath.WIFI_DIRECT || WirelessPath.WIFI_DIRECT in f.tried ||
            f.path == WirelessPath.HEADUNIT_SERVER -> null
        f.wifiDirectHere -> FailureAction.DIRECT_ONCE
        f.directBlocked -> FailureAction.TRY_DIRECT_AGAIN
        else -> null
    }
    val retry = listOfNotNull(FailureAction.RETRY, FailureAction.USUAL_WAY.takeIf { f.directOnce })
    // For a phone on the cable: tips for the cable itself.
    val cable = FailureAction.CABLE_HELP.takeIf { f.transport != null }
    val wireless = FailureAction.GO_WIRELESS.takeIf { usb && f.canGoWireless }
    val repair = FailureAction.REPAIR.takeIf { f.canRepair }
    val fix = FailureAction.ONE_TAP_FIX
    fun of(vararg actions: FailureAction?) = listOfNotNull(*actions)

    val actions = when (problem) {
        // Nothing here brings the files: Diagnostics names them, and an Android phone needs none.
        LinkProblem.CARPLAY_AUTH_MISSING -> of(FailureAction.DIAGNOSTICS, FailureAction.OTHER_PHONE)
        LinkProblem.CARPLAY_AUTH_FAILED -> retry + of(wireless, cable)
        // Every way to an iPhone needs the chip; an Android phone does not.
        LinkProblem.MFI_CHIP_SILENT -> retry + of(FailureAction.OTHER_PHONE, FailureAction.DIAGNOSTICS)
        LinkProblem.NO_IPHONE_SELECTED, LinkProblem.PHONE_NOT_PAIRED -> of(FailureAction.PAIR) + retry + of(cable)
        LinkProblem.PAIRING_LOST -> of(FailureAction.BLUETOOTH_SETTINGS, repair) + retry + of(cable)
        LinkProblem.BLUETOOTH_OFF, LinkProblem.WIFI_OFF, LinkProblem.LOCATION_OFF -> of(fix, cable) + retry
        LinkProblem.PERMISSIONS -> of(fix, FailureAction.APP_PAGE, wireless, cable) + retry
        LinkProblem.OVERLAY -> of(fix, FailureAction.APP_PAGE) + retry
        LinkProblem.VPN_CONSENT, LinkProblem.MIC_PRIVACY, LinkProblem.CAMERA_PRIVACY -> of(fix, wireless) + retry
        // Trying again cannot help before the details are there; saving them connects.
        LinkProblem.CAR_HOTSPOT_DETAILS_MISSING, LinkProblem.SAME_WIFI_DETAILS_MISSING -> of(FailureAction.ENTER_WIFI, direct, cable)
        LinkProblem.CAR_HOTSPOT_OFF -> of(fix, direct, cable) + retry
        // On another network whose name is known: set Same Wi-Fi up for it, or leave Same Wi-Fi this once.
        LinkProblem.SAME_WIFI_NOT_JOINED -> if (f.otherWifiKnown) of(FailureAction.USE_CURRENT_WIFI, direct, fix, cable)
            else of(fix, direct, cable) + retry
        LinkProblem.SAME_WIFI_PHONE_HOTSPOT -> of(direct, fix, cable)
        LinkProblem.PHONE_REFUSED_WIFI, LinkProblem.PHONE_NEVER_REACHED_CAR, LinkProblem.PHONE_DID_NOT_JOIN -> {
            // Wi-Fi Direct has no password.
            val password = FailureAction.ENTER_WIFI.takeIf { !f.directOnce && (f.path == WirelessPath.SAME_WIFI || f.path == WirelessPath.CAR_HOTSPOT) }
            if (passwordMayBeMissing(problem, f.path, f.passwordUnsure)) of(password, direct) + retry + of(cable)
            else of(direct) + retry + of(password, cable)
        }
        // No Wi-Fi Direct on this screen (#179): trying again goes on to the hotspot; its Wi-Fi settings cannot help.
        LinkProblem.CAR_WIFI_SETUP_FAILED -> if (f.path == WirelessPath.WIFI_DIRECT && !f.wifiDirectHere && !f.directBlocked && !f.directOnce) retry + of(cable)
            else of(direct, FailureAction.WIFI_SETTINGS) + retry + of(cable)
        LinkProblem.WIFI_DIRECT_TAKEN -> of(FailureAction.FREE_WIFI_DIRECT, FailureAction.WIFI_SETTINGS) + retry + of(cable)
        LinkProblem.LINK_TOO_WEAK -> of(FailureAction.LESS_CHARGING.takeIf { f.lessCharging }) + retry + of(wireless, direct, cable)
        LinkProblem.USB -> of(FailureAction.LESS_CHARGING.takeIf { f.lessCharging }) + retry + of(wireless, cable)
        LinkProblem.PICTURE_DECODER -> of(FailureAction.LIGHT_PICTURE.takeIf { !f.lightPicture }, FailureAction.PICTURE_SETTINGS) + retry
        LinkProblem.WRONG_PHONE_TYPE -> of(FailureAction.USE_OTHER_TYPE) + retry + of(cable)
        // A phone that never answered over Bluetooth may be the other kind of phone: when its own signals say so,
        // that engine is offered; when it just keeps failing, the type is asked about. Or it moved from the stereo's
        // Bluetooth to this screen's (#183).
        LinkProblem.BLUETOOTH, LinkProblem.PHONE_DID_NOT_ANSWER -> retry + of(
            FailureAction.USE_OTHER_TYPE.takeIf { !usb && f.likelyKind?.engine != null },
            FailureAction.SCREEN_BLUETOOTH.takeIf { f.overModule && problem == LinkProblem.PHONE_DID_NOT_ANSWER },
            wireless, cable, repair,
            FailureAction.CHOOSE_TYPE.takeIf { !usb && f.likelyKind?.engine == null && f.bluetoothFailures >= REPEATED_FAILURES })
        LinkProblem.BLUETOOTH_UNUSABLE -> of(cable) + retry
        // Not Try again: the stereo stays the same, and CarLink starts by itself if its Bluetooth check changes.
        LinkProblem.EXTERNAL_BLUETOOTH -> of(cable, FailureAction.SCREEN_BLUETOOTH)
        LinkProblem.EXTERNAL_MODULE -> of(FailureAction.CAR_LINK_APP.takeIf { f.carLinkApp }, cable) + retry + of(FailureAction.SCREEN_BLUETOOTH)
        LinkProblem.HEAD_UNIT_SERVER_OFF, LinkProblem.HEAD_UNIT_SERVER_STUCK -> of(FailureAction.AA_SETTINGS, FailureAction.SERVER_STEPS) + retry
        LinkProblem.ENGINE, null -> retry + of(wireless, cable, repair)
    }
    .let { all -> if (all.size == 1 || all.all { it == FailureAction.RETRY }) all + FailureAction.OTHER_PHONE else all }
    // Into a restart only on a second look, never with the first button.
    val safe = if (actions.first() == FailureAction.TRY_DIRECT_AGAIN) actions.drop(1).let { it.take(1) + actions.first() + it.drop(1) } else actions
    return safe.take(MOST_WAYS + 1)
}

/** The phone did not get onto a Same Wi-Fi saved without a password that Android does not call open ([com.carlink.app.ui.NetworkPreview.passwordUnsure]). */
internal fun passwordMayBeMissing(problem: LinkProblem?, path: WirelessPath?, passwordUnsure: Boolean): Boolean =
    passwordUnsure && path == WirelessPath.SAME_WIFI && (problem == LinkProblem.PHONE_REFUSED_WIFI ||
        problem == LinkProblem.PHONE_NEVER_REACHED_CAR || problem == LinkProblem.PHONE_DID_NOT_JOIN)

/** The start waits for a Wi-Fi name and password CarLink never got. */
internal fun needsWifiDetails(problem: LinkProblem?): Boolean =
    problem == LinkProblem.CAR_HOTSPOT_DETAILS_MISSING || problem == LinkProblem.SAME_WIFI_DETAILS_MISSING
