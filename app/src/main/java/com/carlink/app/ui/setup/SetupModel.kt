package com.carlink.app.ui.setup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.carlink.app.R
import com.carlink.core.connection.CarPlayPreflight
import com.carlink.core.connection.DevicePreflight
import com.carlink.core.connection.PairingSession
import com.carlink.core.core.LinkState
import com.carlink.core.core.LinkStage
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.Confidence
import com.carlink.core.detect.FactSource
import com.carlink.core.detect.HostFacts
import com.carlink.core.detect.HostKind
import com.carlink.core.detect.PairedPhone
import com.carlink.core.detect.PhoneFacts
import com.carlink.core.settings.CarBrand
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.WirelessPath

/** The four chapters the header shows; Language and Hello sit before them. */
enum class Chapter(@param:StringRes val label: Int) {
    DEVICE(R.string.carlink_setup_chapter_device), PHONE(R.string.carlink_setup_chapter_phone),
    CONNECT(R.string.carlink_setup_chapter_connect), DONE(R.string.carlink_setup_chapter_done),
}

/** The setup's screens, in order, each in a [Chapter] (Language and Hello have none). Only the first setup opens at Language. */
enum class SetupStep(val chapter: Chapter?) {
    LANGUAGE(null), HELLO(null), DEVICE(Chapter.DEVICE), PHONE(Chapter.PHONE), ALLOW(Chapter.CONNECT), PAIR(Chapter.CONNECT),
    CONNECT(Chapter.CONNECT), DONE(Chapter.DONE),
}

/** What this screen is in. Mobile: this phone is the screen. Only the first two take a brand. */
enum class DeviceType(@param:StringRes val label: Int) {
    CAR(R.string.carlink_setup_device_car), TWO_WHEELER(R.string.carlink_setup_device_two_wheeler),
    TABLET(R.string.carlink_setup_device_tablet), MOBILE(R.string.carlink_setup_device_mobile);

    val hasBrand: Boolean get() = this == CAR || this == TWO_WHEELER
}

/** The setup's rules as pure functions: the walk between screens, and what is answered from facts already known. */
object SetupFlow {
    /** Header position of [step]: 0 to 3, or null on Language and Hello. */
    fun chapterIndex(step: SetupStep): Int? = step.chapter?.ordinal

    /**
     * The screen [step] hands over to by itself: pairing found a phone (or a cable session started), the
     * connection came up, or the phone was dropped again ("Use another phone"). Buttons move one screen
     * at a time ([next]). [pairOnly] is Home's "Pair a phone": one screen that shows all of it.
     */
    fun advance(step: SetupStep, phoneOrCable: Boolean, connected: Boolean, pairOnly: Boolean): SetupStep = when {
        pairOnly -> step
        step == SetupStep.PAIR && phoneOrCable -> SetupStep.CONNECT
        step == SetupStep.CONNECT && connected -> SetupStep.DONE
        step == SetupStep.CONNECT && !phoneOrCable -> SetupStep.PAIR
        else -> step
    }

    fun next(step: SetupStep): SetupStep = SetupStep.entries.getOrElse(step.ordinal + 1) { SetupStep.DONE }

    /** Back from the first screen (the one the setup opened at) only leaves; null means leave. */
    fun back(step: SetupStep, start: SetupStep): SetupStep? =
        if (step == start) null else SetupStep.entries.getOrNull(step.ordinal - 1)

    /**
     * Where a setup asked to open at [start] really opens: the very first one asks the driver's language
     * before its welcome, when the app has more than one. Set up again does not: its welcome has the button.
     */
    fun firstStep(start: SetupStep, setupDone: Boolean, languages: Boolean): SetupStep =
        if (start == SetupStep.HELLO && !setupDone && languages) SetupStep.LANGUAGE else start

    /** The brand chips for [type]: its own makes then Other; none for Tablet and Mobile. */
    fun brandsFor(type: DeviceType): List<CarBrand> = when (type) {
        DeviceType.CAR -> CarBrand.entries.filter { !it.motorcycle && it != CarBrand.OTHER } + CarBrand.OTHER
        DeviceType.TWO_WHEELER -> CarBrand.entries.filter { it.motorcycle } + CarBrand.OTHER
        else -> emptyList()
    }

    /** What this device already says it is: only when the detection is sure. The driver can still change it. */
    fun deviceFrom(facts: HostFacts): DeviceType? = if (facts.confidence != Confidence.HIGH) null else when (facts.kind) {
        HostKind.HEAD_UNIT -> DeviceType.CAR
        HostKind.TABLET -> DeviceType.TABLET
        HostKind.PHONE -> DeviceType.MOBILE
    }

    /**
     * The kind of phone this setup is for, when the phones this device knows agree and the kind is a
     * fact (USB, Bluetooth services, the phone's own report); a name guess or the driver's own pick
     * does not count. Null when nothing is known or they disagree.
     */
    fun phoneKindFrom(known: Collection<PhoneFacts>): PhoneKind? =
        known.mapNotNull { f -> f.kind?.takeIf { it.source in PROVEN && it.value != PhoneKind.UNKNOWN }?.value }
            .distinct().singleOrNull()

    private val PROVEN = setOf(FactSource.USB, FactSource.BLUETOOTH_UUID, FactSource.SESSION)

    /**
     * The type a just-paired phone gets: what it shows itself ([evidence]), else what it already had
     * ([current]), else setup's own choice ([chosen]), which is only assumed (second value true): it is
     * about the setup, not about this phone, and any later evidence replaces it.
     */
    fun pairedKind(evidence: PhoneKind, current: PhoneKind?, chosen: PhoneKind?): Pair<PhoneKind, Boolean> {
        fun known(kind: PhoneKind?) = kind?.takeIf { it != PhoneKind.UNKNOWN }
        (known(evidence) ?: known(current))?.let { return it to false }
        return known(chosen)?.let { it to true } ?: (PhoneKind.UNKNOWN to false)
    }

    /**
     * Whether setup starts the paired phone's connection: once per phone ([alreadyStarted]), and again
     * when its type turned out different ([kindChanged]) unless the right engine runs already.
     */
    fun startsConnection(kind: PhoneKind, alreadyStarted: Boolean, kindChanged: Boolean, link: LinkState): Boolean = when {
        kind.engine == null -> false
        !alreadyStarted -> true
        else -> kindChanged && link.stage != LinkStage.CONNECTED && !(link.isActive && link.engine == kind.engine)
    }

    /**
     * Whether "Find your phone" asks for Local network: Android 17 only (the list is built from the
     * SDK), and for every phone, since wireless Android Auto is local traffic too (#38) and its
     * absence would block the session. Only the wording of the row depends on the kind.
     */
    fun localNetworkIsForIphone(kind: PhoneKind?): Boolean = kind != PhoneKind.ANDROID
}

/** Where a [SetupItem] is asked: with finding the phone, on the first picture, on the cable, or after the first connection. */
enum class SetupGroup { FIND, SHOW, CABLE, LATER }

/** How a [SetupItem] is granted: one runtime dialog for all, or its own system screen. */
enum class GrantKind { RUNTIME, OVERLAY, BATTERY, VPN }

/**
 * How much a session needs a [SetupItem]. Recommended items are not needed to connect, but
 * without them Android asks (VPN) or CarLink cannot come forward (overlay) in the middle of a
 * drive, so the setup marks them and asks for them when they matter.
 */
enum class Need { REQUIRED, RECOMMENDED, OPTIONAL }

/**
 * One line of a permission list: what it is for, in one line, and how much a session needs it
 * ([need]). Runtime items group Android permissions the driver thinks of as one thing (Bluetooth
 * connect + scan, fine + coarse location). [group] says where the setup asks for it.
 */
enum class SetupItem(
    @param:DrawableRes val icon: Int,
    @param:StringRes val title: Int,
    @param:StringRes val purpose: Int,
    val grant: GrantKind,
    val need: Need = Need.REQUIRED,
    val group: SetupGroup = SetupGroup.FIND,
    /** The one line shown when this was refused ("Without Bluetooth, CarLink can't see your phone."). */
    @param:StringRes val denied: Int = R.string.carlink_setup_denied_bluetooth,
) {
    BLUETOOTH(R.drawable.carlink_ic_bluetooth, R.string.carlink_setup_perm_bluetooth, R.string.carlink_setup_perm_bluetooth_detail, GrantKind.RUNTIME),
    NEARBY_WIFI(R.drawable.carlink_ic_p2p, R.string.carlink_setup_perm_wifi, R.string.carlink_setup_perm_wifi_detail, GrantKind.RUNTIME,
        denied = R.string.carlink_setup_denied_wifi),
    LOCATION(R.drawable.carlink_ic_location_on, R.string.carlink_setup_perm_location, R.string.carlink_setup_perm_location_detail, GrantKind.RUNTIME,
        denied = R.string.carlink_setup_denied_location),
    LOCAL_NETWORK(R.drawable.carlink_ic_wifi, R.string.carlink_setup_perm_local_network, R.string.carlink_setup_perm_local_network_detail,
        GrantKind.RUNTIME, denied = R.string.carlink_setup_denied_local_network),
    MICROPHONE(R.drawable.carlink_ic_mic, R.string.carlink_setup_perm_microphone, R.string.carlink_setup_perm_microphone_detail, GrantKind.RUNTIME,
        Need.OPTIONAL, SetupGroup.LATER),
    NOTIFICATIONS(R.drawable.carlink_ic_notifications, R.string.carlink_setup_perm_notifications,
        R.string.carlink_setup_perm_notifications_detail, GrantKind.RUNTIME, Need.OPTIONAL, SetupGroup.LATER),
    OVERLAY(R.drawable.carlink_ic_layers, R.string.carlink_setup_perm_overlay, R.string.carlink_setup_perm_overlay_detail, GrantKind.OVERLAY,
        Need.RECOMMENDED, SetupGroup.SHOW),
    VPN(R.drawable.carlink_ic_cable, R.string.carlink_setup_perm_vpn, R.string.carlink_setup_perm_vpn_detail, GrantKind.VPN, Need.RECOMMENDED,
        SetupGroup.CABLE),
    BATTERY(R.drawable.carlink_ic_battery_charging_full, R.string.carlink_setup_perm_battery, R.string.carlink_setup_perm_battery_detail,
        GrantKind.BATTERY, Need.OPTIONAL, SetupGroup.LATER),
}

/** A [SetupItem] with the Android permissions behind it on this device and whether it is granted. */
data class SetupPermission(val item: SetupItem, val permissions: List<String>, val granted: Boolean)

object SetupPermissions {
    /**
     * Every runtime permission the app can ask for ([runtimePermissions]) grouped into [SetupItem]s,
     * then the special grants. Pure, for tests.
     */
    fun items(sdk: Int, runtime: List<String> = runtimePermissions(sdk)): List<Pair<SetupItem, List<String>>> {
        fun of(item: SetupItem, vararg names: String) = item to runtime.filter { it in names }
        val groups = listOf(
            of(SetupItem.BLUETOOTH, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN),
            of(SetupItem.NEARBY_WIFI, NEARBY_WIFI),
            of(SetupItem.LOCATION, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            of(SetupItem.LOCAL_NETWORK, CarPlayPreflight.ACCESS_LOCAL_NETWORK),
            of(SetupItem.MICROPHONE, Manifest.permission.RECORD_AUDIO),
            of(SetupItem.NOTIFICATIONS, POST_NOTIFICATIONS),
        ).filter { it.second.isNotEmpty() }
        return groups + listOf(SetupItem.OVERLAY to emptyList(), SetupItem.VPN to emptyList(), SetupItem.BATTERY to emptyList())
    }

    /**
     * What a wireless session cannot start without: [DevicePreflight.requiredPermissions] plus the
     * wireless CarPlay host's own ([CarPlayPreflight.requiredPermissions]). Home's Allow state and the
     * "Find your phone" step ask for exactly these.
     */
    fun connectionPermissions(sdk: Int = Build.VERSION.SDK_INT): List<String> =
        (DevicePreflight.requiredPermissions(sdk) + CarPlayPreflight.requiredPermissions(Transport.WIRELESS, WirelessPath.WIFI_DIRECT, sdk))
            .distinct()

    /** Everything runtime the app can use, blocking or not (Root mode grants all of it). */
    fun runtimePermissions(sdk: Int = Build.VERSION.SDK_INT): List<String> =
        (connectionPermissions(sdk) + DevicePreflight.laterPermissions(sdk)).distinct()

    fun missingIn(permissions: List<SetupPermission>, group: SetupGroup): List<SetupPermission> =
        permissions.filter { it.item.group == group && !it.granted }

    /**
     * What Home's "Finish setup" card counts: what was skipped or refused that never blocks a
     * connection (microphone, notifications, background, overlay). The cable link consent is Home's
     * own fix when an iPhone is plugged in, and the find-phone items are Home's Allow state.
     */
    fun deferred(permissions: List<SetupPermission>): List<SetupItem> =
        permissions.filter { !it.granted && (it.item.group == SetupGroup.LATER || it.item.group == SetupGroup.SHOW) }.map { it.item }

    /** Every setup item and whether it is granted now. */
    fun read(context: Context): List<SetupPermission> = items(Build.VERSION.SDK_INT).map { (item, names) ->
        val granted = when (item.grant) {
            GrantKind.RUNTIME -> names.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
            GrantKind.OVERLAY -> Settings.canDrawOverlays(context)
            GrantKind.BATTERY -> runCatching {
                context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false)
            GrantKind.VPN -> runCatching { android.net.VpnService.prepare(context) == null }.getOrDefault(false)
        }
        SetupPermission(item, names, granted)
    }

    private const val NEARBY_WIFI = "android.permission.NEARBY_WIFI_DEVICES"
    private const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
}

/** Everything the setup renders, so previews and the screenshot gallery need no ViewModel. */
data class SetupUi(
    val step: SetupStep,
    val permissions: List<SetupPermission>,
    /** The driver's car brand; null until they choose. */
    val carBrand: CarBrand?,
    /** BYD on a BYD DiLink unit, else null. */
    val detectedBrand: CarBrand?,
    val pairing: PairingSession.State,
    /** This screen's Bluetooth name, as phones list it; null while Bluetooth is off or unreadable. */
    val carName: String?,
    /** This screen answers Bluetooth discovery right now. */
    val visible: Boolean,
    /** The session (first connection) as Home shows it. */
    val link: LinkState,
    /** The phone found (or chosen) in this setup, with its kind once known. */
    val phone: PairedPhone?,
    /** Phones paired before, offered on the pairing step. */
    val knownPhones: List<PairedPhone> = emptyList(),
    /** "Plug in with a cable instead" was chosen. */
    val cable: Boolean = false,
    /** This stereo's Bluetooth is an external module apps cannot use: wireless cannot start here yet. */
    val wirelessUnavailable: Boolean = false,
    /** Opened from Home's "Pair a phone" after setup: only the pairing step, without the wizard's frame. */
    val pairOnly: Boolean = false,
    /** The connected phone's interface size (CarPlay's when none is known), offered on [SetupStep.DONE]. */
    val interfaceSize: InterfaceSize = InterfaceSize.MEDIUM,
    /** The engine whose size alone the size step sets ([com.carlink.core.settings.UnifiedSettings.setupSizeEngineOnly]); null: both. */
    val sizeEngineOnly: com.carlink.core.core.Engine? = null,
    /** Enabled vendor projection apps that take the phone first (ZLink, FYT's Car Link), by name. */
    val otherApps: List<String> = emptyList(),
    /** What this screen is in. */
    val deviceType: DeviceType = DeviceType.CAR,
    /** The phone kind chosen on [SetupStep.PHONE]; UNKNOWN is "Not sure", null is not answered yet. */
    val phoneKind: PhoneKind? = null,
    /** The setup was opened from Home's "Finish setup" card: only the finish-up list. */
    val finishOnly: Boolean = false,
    /** "Continue anyway" was chosen on the vendor-app warning. */
    val otherAppsAcknowledged: Boolean = false,
    /** Find-your-phone items asked and refused in this run (the reason shows under each). */
    val refused: Set<SetupItem> = emptySet(),
    /** Android will not ask again for [refused] items: only its settings (or a cable) can allow them. */
    val blocked: Boolean = false,
    /** Just-in-time asks the driver answered "Not now" to. */
    val declined: Set<SetupItem> = emptySet(),
    /** Pairing has waited 60 s without a phone. */
    val noPhoneYet: Boolean = false,
    /** One of [otherApps] is the stereo's zLink: Turn off pauses it with its own command instead of opening app info. */
    val otherAppPausesZLink: Boolean = false,
    /** The Wi-Fi the first connection would use, for the "Add password" fix. */
    val network: com.carlink.app.ui.NetworkPreview? = null,
    /** CarLink's languages, for the choice on [SetupStep.LANGUAGE] and [SetupStep.HELLO]; shown when there are several. */
    val languages: List<String> = emptyList(),
    /** The driver's choice as a BCP 47 tag, empty for the system's. */
    val language: String = com.carlink.core.settings.AppLanguage.SYSTEM,
    /** The language lit on [SetupStep.LANGUAGE], which that screen is written in; stored by its Continue. */
    val pickedLanguage: String = "en",
) {
    /** The kind the pairing and connecting words use: what the phone is, else what the driver chose. */
    val kind: PhoneKind get() = phone?.kind?.takeIf { it != PhoneKind.UNKNOWN } ?: phoneKind ?: PhoneKind.UNKNOWN

    /** The find-your-phone items asked on this path, with their state. */
    val findItems: List<SetupPermission> get() = permissions.filter { it.item.group == SetupGroup.FIND }

    /** Missing find-your-phone items. */
    val findMissing: Int get() = findItems.count { !it.granted }

    /** The finish-up rows: what can wait until after the first connection. */
    val laterItems: List<SetupPermission> get() = permissions.filter { it.item.group == SetupGroup.LATER }
}

/** What the setup can do; the screen implements it, previews fake it. */
interface SetupActions {
    fun next() {}
    fun back() {}
    /** Leaves the setup (finished or skipped); it does not run at launch again. */
    fun exit() {}
    /** One request for every find-your-phone item still missing. */
    fun allowFind() {}
    fun allow(item: SetupItem) {}
    /** "Not now" on a just-in-time ask. */
    fun decline(item: SetupItem) {}
    /** CarLink's language (a BCP 47 tag, or empty for the system's). */
    fun setLanguage(tag: String) {}
    /** Lights a language on [SetupStep.LANGUAGE]; [next] stores it. */
    fun pickLanguage(tag: String) {}
    fun chooseDevice(type: DeviceType) {}
    fun setCarBrand(brand: CarBrand) {}
    fun choosePhone(kind: PhoneKind) {}
    fun setInterfaceSize(size: InterfaceSize) {}
    fun makeVisible() {}
    fun turnOnBluetooth() {}
    fun setKind(kind: PhoneKind) {}
    fun connectKnown(phone: PairedPhone) {}
    fun useCable(cable: Boolean) {}
    fun retry() {}
    /** Stops the first connection and forgets the chosen phone, so another can be picked. */
    fun otherPhone() {}
    /** The one-tap fix for the first connection's problem, as Home offers it (home/rememberProblemFix). */
    fun fix(problem: com.carlink.core.core.LinkProblem) {}
    /** Closes the Wi-Fi Direct connection something else left open, then connects, as on Home. */
    fun freeWifiDirect() {}
    /** Saves the missing Wi-Fi or car [hotspot] name and password; the blocked connection then goes on by itself. */
    fun saveWifi(hotspot: Boolean, ssid: String, password: String, replaces: String?) {}
    /** Pauses the stereo's zLink ([SetupUi.otherAppPausesZLink]), else Android's app info of the first of [SetupUi.otherApps]. */
    fun openOtherApp() {}
    /** "Continue anyway" on the vendor-app warning. */
    fun continueAnyway() {}
    /** Android's app settings for CarLink, where a refused permission can be allowed. */
    fun openAppSettings() {}
    /** The running session's picture in front. */
    fun openProjection() {}
}
