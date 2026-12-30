package com.carlink.core.detect

import com.carlink.core.core.PhoneKind
import java.util.UUID

/**
 * Decides whether a USB or Bluetooth device is an iPhone (CarPlay) or an Android phone
 * (Android Auto). Pure functions over plain data so every rule is unit tested.
 */
object PhoneClassifier {
    const val APPLE_VENDOR_ID = 0x05AC
    const val GOOGLE_VENDOR_ID = 0x18D1

    /** Product IDs a phone uses after switching to Android Open Accessory mode (AOA 1.0/2.0). */
    private val AOA_PRODUCT_IDS = 0x2D00..0x2D05

    /** iAP2 over Bluetooth: the RFCOMM service DiPlay connects to on a paired iPhone. */
    val IAP2_BLUETOOTH_UUID: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacafe")

    /** Android Auto wireless setup service. */
    val ANDROID_AUTO_BLUETOOTH_UUID: UUID = UUID.fromString("4de17a00-52cb-11e6-bdf4-0800200c9a66")

    /** Bluetooth major device class for phones (BluetoothClass.Device.Major.PHONE). */
    const val BLUETOOTH_MAJOR_PHONE = 0x0200
    /** BluetoothClass.Device.Major.UNCATEGORIZED: some phones report it. */
    const val BLUETOOTH_MAJOR_UNCATEGORIZED = 0x1F00

    data class UsbInterfaceInfo(
        val interfaceClass: Int,
        val subclass: Int,
        val protocol: Int,
        val hasBulkEndpoint: Boolean = true,
    )

    data class UsbDeviceInfo(
        val vendorId: Int,
        val productId: Int,
        val interfaces: List<UsbInterfaceInfo>,
        /** The USB product string ("iPhone", "iPad"), when Android could read it. */
        val productName: String? = null,
    )

    data class BluetoothDeviceInfo(
        val address: String,
        val name: String?,
        /** Service UUIDs from the last SDP query; empty when the stack has none cached. */
        val uuids: Set<UUID>,
        /** BluetoothClass major device class, or null when unknown. */
        val majorClass: Int?,
    )

    /**
     * An iPhone goes to CarPlay (DiPlay takes any Apple device; #141). Otherwise the device must look like an
     * Android phone: already in accessory mode, or exposing one of the interfaces DiAuto's
     * UsbDeviceCompat accepts (AOA, MTP, ADB, RNDIS, IAD, PTP). Flash drives, the CH341 MFi
     * bridge and other peripherals stay UNKNOWN and are ignored.
     */
    /** An iPad or iPod: by its product string, else by the product IDs current ones use (0x12AB iPad, 0x12AA iPod). */
    fun isAppleNonPhone(device: UsbDeviceInfo): Boolean = device.vendorId == APPLE_VENDOR_ID && (
        device.productName?.let { it.contains("iPad", ignoreCase = true) || it.contains("iPod", ignoreCase = true) }
            ?: (device.productId == 0x12AB || device.productId == 0x12AA))

    /** Apple's mobile-device product IDs (iPhone 0x1290 on; every iPhone since the 5, and wireless CarPlay adapters, use 0x12A8). */
    private val APPLE_MOBILE_PRODUCT_IDS = 0x1290..0x12AF

    private fun isIphone(device: UsbDeviceInfo): Boolean =
        device.productName?.contains("iPhone", ignoreCase = true) == true || device.productId in APPLE_MOBILE_PRODUCT_IDS

    fun classifyUsb(device: UsbDeviceInfo): PhoneKind = when {
        // CarPlay runs only on an iPhone; an iPad refuses the CarPlay configuration and the
        // session retried forever (Galaxy Tab, 2026-10-27).
        isAppleNonPhone(device) -> PhoneKind.UNKNOWN
        // Only an iPhone: Apple's headphone adapter (0x110A) or a wired keyboard must not start CarPlay (#141).
        device.vendorId == APPLE_VENDOR_ID -> if (isIphone(device)) PhoneKind.IPHONE else PhoneKind.UNKNOWN
        isAccessoryMode(device) -> PhoneKind.ANDROID
        device.interfaces.any(::isAndroidInterface) -> PhoneKind.ANDROID
        // A bare vendor-specific bulk interface is what some phones show in charging-only mode,
        // but USB Ethernet adapters (Realtek r8152 in a USB-C dock) look the same, so it only
        // counts for phone makers (found on the user's tablet, 2026-10-09).
        device.vendorId in ANDROID_PHONE_VENDOR_IDS && device.interfaces.any(::isVendorBulk) -> PhoneKind.ANDROID
        else -> PhoneKind.UNKNOWN
    }

    private fun isVendorBulk(i: UsbInterfaceInfo) =
        i.interfaceClass == 0xFF && i.subclass == 0xFF && i.protocol == 0x00 && i.hasBulkEndpoint

    /** Phone makers whose devices may show only a vendor-specific interface (keep in step with xml/carlink_usb_device_filter). */
    private val ANDROID_PHONE_VENDOR_IDS = setOf(
        0x04E8, // Samsung
        0x18D1, // Google
        0x2717, // Xiaomi / Redmi / POCO
        0x2A70, // OnePlus
        0x22D9, // OPPO / realme
        0x2D95, // vivo
        0x22B8, // Motorola
        0x0FCE, // Sony
        0x12D1, // Huawei / Honor
    )

    fun isAccessoryMode(device: UsbDeviceInfo): Boolean =
        device.vendorId == GOOGLE_VENDOR_ID && device.productId in AOA_PRODUCT_IDS

    private fun isAndroidInterface(i: UsbInterfaceInfo): Boolean = when {
        i.interfaceClass == 0xFF && i.subclass == 0x42 && i.protocol == 0x01 -> true // ADB
        i.interfaceClass == 0xE0 && i.subclass == 0x01 && i.protocol == 0x03 -> true // RNDIS
        i.interfaceClass == 0xEF && i.subclass == 0x04 && i.protocol == 0x01 -> true // IAD
        i.interfaceClass == 0x06 && i.subclass == 0x01 && i.protocol == 0x01 -> true // PTP
        else -> false
    }

    /**
     * The phone's type from what is stored about it ([remembered], with its source), its services and
     * its name; [KindEvidence] holds the precedence. UNKNOWN when nothing says anything, and Home asks
     * the driver once: hands-free, contacts and messages are on iPhones too, and iOS 27 iPhones with
     * a custom name sent no iAP2 record (GitHub #89, #90). A device that says it is no phone (a watch, a car kit)
     * is not typed by its name.
     */
    fun decideBluetooth(device: BluetoothDeviceInfo, remembered: Fact<PhoneKind>?): KindEvidence.Decision {
        val phone = device.majorClass == null || device.majorClass == BLUETOOTH_MAJOR_PHONE || device.majorClass == BLUETOOTH_MAJOR_UNCATEGORIZED
        return KindEvidence.decide(remembered, device.name.takeIf { phone }, device.uuids)
    }

    fun classifyBluetooth(device: BluetoothDeviceInfo, remembered: Fact<PhoneKind>?): PhoneKind = decideBluetooth(device, remembered).kind
}
