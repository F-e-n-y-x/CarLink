package com.carlink.core.detect

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import java.util.Locale

enum class HostKind { HEAD_UNIT, TABLET, PHONE }

enum class Confidence { LOW, MEDIUM, HIGH }

/** What was observed about this device; plain data so [HostFacts.classify] is a tested pure function. */
data class HostEvidence(
    val automotive: Boolean = false,
    val carUiMode: Boolean = false,
    /** A known stereo firmware or maker: BYD, FYT, Joying. */
    val stereoMarker: String? = null,
    val telephony: Boolean = false,
    val battery: Boolean = true,
    val accelerometer: Boolean = true,
    val smallestWidthDp: Int = 0,
    /** The driver's Screen type: true handheld, false car, null Automatic. */
    val forcedHandheld: Boolean? = null,
)

/** One observation [HostFacts] rests on; Diagnostics puts it in words. */
enum class HostSign {
    SMALLEST_WIDTH, SET_TO_CAR, SET_TO_HANDHELD, AUTOMOTIVE, STEREO_FIRMWARE, NO_BATTERY_NO_RADIO, NO_ACCELEROMETER, CAR_UI_MODE,
    BATTERY, PHONE_RADIO,
}

/** [value] is the screen's width in dp for [HostSign.SMALLEST_WIDTH] and the maker for [HostSign.STEREO_FIRMWARE]. */
data class HostReason(val sign: HostSign, val value: String = "")

/** This device as head unit, tablet or phone, with how sure that is and the facts it rests on. */
data class HostFacts(val kind: HostKind, val confidence: Confidence, val evidence: List<HostReason>) {
    companion object {
        fun classify(e: HostEvidence): HostFacts {
            val why = mutableListOf<HostReason>()
            fun car(c: Confidence) = HostFacts(HostKind.HEAD_UNIT, c, why)
            // A cellular tablet has a modem too, so the screen decides between phone and tablet.
            fun handheld(): HostFacts {
                why += HostReason(HostSign.SMALLEST_WIDTH, e.smallestWidthDp.toString())
                return when {
                    e.smallestWidthDp in 1..599 -> HostFacts(HostKind.PHONE, Confidence.HIGH, why)
                    e.smallestWidthDp >= 600 -> HostFacts(HostKind.TABLET, Confidence.HIGH, why)
                    else -> HostFacts(HostKind.TABLET, Confidence.LOW, why)
                }
            }
            when (e.forcedHandheld) {
                false -> { why += HostReason(HostSign.SET_TO_CAR); return car(Confidence.HIGH) }
                true -> { why += HostReason(HostSign.SET_TO_HANDHELD); return handheld() }
                null -> Unit
            }
            if (e.automotive) { why += HostReason(HostSign.AUTOMOTIVE); return car(Confidence.HIGH) }
            e.stereoMarker?.let { why += HostReason(HostSign.STEREO_FIRMWARE, it); return car(Confidence.HIGH) }
            if (!e.battery && !e.telephony) {
                why += HostReason(HostSign.NO_BATTERY_NO_RADIO)
                if (!e.accelerometer) why += HostReason(HostSign.NO_ACCELEROMETER)
                if (e.carUiMode) why += HostReason(HostSign.CAR_UI_MODE)
                return car(if (!e.accelerometer || e.carUiMode) Confidence.HIGH else Confidence.MEDIUM)
            }
            // Car UI mode alone is weak: a phone enters it while plugged in (Galaxy S25, 2026-11-10).
            if (e.carUiMode && !e.accelerometer) { why += HostReason(HostSign.CAR_UI_MODE); why += HostReason(HostSign.NO_ACCELEROMETER); return car(Confidence.MEDIUM) }
            if (e.battery) why += HostReason(HostSign.BATTERY)
            if (e.telephony) why += HostReason(HostSign.PHONE_RADIO)
            return handheld()
        }

        fun read(context: Context): HostFacts {
            val pm = context.packageManager
            val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val vendor = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)
            return classify(HostEvidence(
                automotive = pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE),
                carUiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_CAR,
                stereoMarker = when {
                    "byd" in vendor -> "BYD"
                    HeadUnitDetector.isFyt -> "FYT"
                    com.carlink.core.connection.QzdHeadUnit.present(context) -> "Joying"
                    else -> null
                },
                telephony = pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
                battery = HeadUnitDetector.hasBattery(context),
                accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
                smallestWidthDp = context.resources.configuration.smallestScreenWidthDp
                    .takeIf { it != Configuration.SMALLEST_SCREEN_WIDTH_DP_UNDEFINED } ?: 0,
                forcedHandheld = ScreenType.forcedHandheld,
            ))
        }
    }
}
