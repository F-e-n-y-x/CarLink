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

/** This device as head unit, tablet or phone, with how sure that is and the facts it rests on. */
data class HostFacts(val kind: HostKind, val confidence: Confidence, val evidence: List<String>) {
    companion object {
        fun classify(e: HostEvidence): HostFacts {
            val why = mutableListOf<String>()
            fun car(c: Confidence) = HostFacts(HostKind.HEAD_UNIT, c, why)
            // A cellular tablet has a modem too, so the screen decides between phone and tablet.
            fun handheld(): HostFacts {
                why += "smallest width ${e.smallestWidthDp} dp"
                return when {
                    e.smallestWidthDp in 1..599 -> HostFacts(HostKind.PHONE, Confidence.HIGH, why)
                    e.smallestWidthDp >= 600 -> HostFacts(HostKind.TABLET, Confidence.HIGH, why)
                    else -> HostFacts(HostKind.TABLET, Confidence.LOW, why)
                }
            }
            when (e.forcedHandheld) {
                false -> { why += "Screen type set to Car"; return car(Confidence.HIGH) }
                true -> { why += "Screen type set to a phone or tablet"; return handheld() }
                null -> Unit
            }
            if (e.automotive) { why += "Android Automotive feature"; return car(Confidence.HIGH) }
            e.stereoMarker?.let { why += "$it stereo firmware"; return car(Confidence.HIGH) }
            if (!e.battery && !e.telephony) {
                why += "no battery and no phone radio"
                if (!e.accelerometer) why += "no accelerometer"
                if (e.carUiMode) why += "car UI mode"
                return car(if (!e.accelerometer || e.carUiMode) Confidence.HIGH else Confidence.MEDIUM)
            }
            // Car UI mode alone is weak: a phone enters it while plugged in (Galaxy S25, 2026-11-10).
            if (e.carUiMode && !e.accelerometer) { why += "car UI mode"; why += "no accelerometer"; return car(Confidence.MEDIUM) }
            if (e.battery) why += "has a battery"
            if (e.telephony) why += "has a phone radio"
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
                    com.carlink.core.connection.ReglinkHeadUnit.present(context) -> "Reglink"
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
