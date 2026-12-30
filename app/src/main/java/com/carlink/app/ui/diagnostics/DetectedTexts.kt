package com.carlink.app.ui.diagnostics

import android.content.Context
import com.carlink.app.R
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.Confidence
import com.carlink.core.detect.FactSource
import com.carlink.core.detect.HostFacts
import com.carlink.core.detect.HostKind
import com.carlink.core.detect.HostReason
import com.carlink.core.detect.HostSign
import com.carlink.core.detect.KnownPhones
import com.carlink.core.detect.PhoneFacts

/** This device, then every phone CarLink holds facts about ([KnownPhones.allFacts]). Reads preferences: off the main thread. */
internal fun detectedDevices(context: Context): List<DetectedDevice> {
    val host = HostFacts.read(context)
    val phones = KnownPhones(context).allFacts().map { (address, facts) ->
        DetectedDevice(facts.name?.value ?: facts.modelLabel() ?: address,
            factLines(context, facts) + context.getString(R.string.carlink_diag_fact_id, address))
    }
    return listOf(DetectedDevice(hostTitle(context, host), host.evidence.map { hostReason(context, it) })) + phones
}

/** "This device: head unit (high confidence)". */
internal fun hostTitle(context: Context, host: HostFacts): String = context.getString(R.string.carlink_diag_host_title,
    context.getString(when (host.kind) {
        HostKind.HEAD_UNIT -> R.string.carlink_diag_host_head_unit
        HostKind.TABLET -> R.string.carlink_diag_host_tablet
        HostKind.PHONE -> R.string.carlink_diag_host_phone
    }),
    context.getString(when (host.confidence) {
        Confidence.LOW -> R.string.carlink_diag_host_low
        Confidence.MEDIUM -> R.string.carlink_diag_host_medium
        Confidence.HIGH -> R.string.carlink_diag_host_high
    }))

internal fun hostReason(context: Context, reason: HostReason): String = when (reason.sign) {
    HostSign.SMALLEST_WIDTH -> context.getString(R.string.carlink_diag_host_width, reason.value)
    HostSign.STEREO_FIRMWARE -> context.getString(R.string.carlink_diag_host_firmware, reason.value)
    HostSign.SET_TO_CAR -> context.getString(R.string.carlink_diag_host_set_car)
    HostSign.SET_TO_HANDHELD -> context.getString(R.string.carlink_diag_host_set_handheld)
    HostSign.AUTOMOTIVE -> context.getString(R.string.carlink_diag_host_automotive)
    HostSign.NO_BATTERY_NO_RADIO -> context.getString(R.string.carlink_diag_host_no_battery)
    HostSign.NO_ACCELEROMETER -> context.getString(R.string.carlink_diag_host_no_accelerometer)
    HostSign.CAR_UI_MODE -> context.getString(R.string.carlink_diag_host_car_mode)
    HostSign.BATTERY -> context.getString(R.string.carlink_diag_host_battery)
    HostSign.PHONE_RADIO -> context.getString(R.string.carlink_diag_host_radio)
}

/** One line per known field: "Model: iPhone 12 mini (phone's own report)". */
internal fun factLines(context: Context, facts: PhoneFacts): List<String> {
    fun s(id: Int, vararg args: Any) = context.getString(id, *args)
    fun source(source: FactSource) = s(when (source) {
        FactSource.ASSUMED -> R.string.carlink_diag_source_setup
        FactSource.NAME -> R.string.carlink_diag_source_name
        FactSource.USB -> R.string.carlink_diag_source_usb
        FactSource.BLUETOOTH_UUID -> R.string.carlink_diag_source_bluetooth
        FactSource.SESSION -> R.string.carlink_diag_source_session
        FactSource.DRIVER -> R.string.carlink_diag_source_driver
    })
    return listOfNotNull(
        facts.kind?.let { s(R.string.carlink_diag_fact_type,
            s(if (it.value == PhoneKind.IPHONE) R.string.carlink_diag_phone_iphone else R.string.carlink_diag_phone_android), source(it.source)) },
        facts.session?.takeIf { facts.kind?.source != FactSource.SESSION }?.let { s(R.string.carlink_diag_fact_has_run,
            s(if (it == PhoneKind.IPHONE) R.string.carlink_engine_carplay else R.string.carlink_engine_android_auto)) },
        facts.maker?.let { s(R.string.carlink_diag_fact_maker, it.value, source(it.source)) },
        facts.model?.let { m ->
            facts.modelLabel()?.let { s(R.string.carlink_diag_fact_model, it, source(m.source)) }
                ?: s(R.string.carlink_diag_fact_model_unknown, m.value, source(m.source))
        },
        facts.osVersion?.let { s(R.string.carlink_diag_fact_system, it.value, source(it.source)) },
        facts.name?.let { s(R.string.carlink_diag_fact_name, it.value, source(it.source)) },
    )
}
