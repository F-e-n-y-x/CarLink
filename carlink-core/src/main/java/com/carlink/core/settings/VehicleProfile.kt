package com.carlink.core.settings

import android.content.Context
import android.os.Build
import com.shilapi.xcertplay.hud.BydOutputSettings

/**
 * Which car-specific integrations the engines may use (design/REBUILD_V2.md §3). Both engines
 * were written for BYD DiLink head units; everything BYD-specific stays off unless the profile is
 * [BYD_DILINK] (docs/dissection/DIPLAY.md §12).
 */
enum class VehicleProfile {
    /** Any car, tablet or phone. The default. */
    GENERIC,

    /** A BYD DiLink head unit: HUD/cluster outputs, BYD wheel keys and adb helpers allowed. */
    BYD_DILINK,
    ;

    companion object {
        /**
         * BYD when DiPlay's own detection finds BYD packages or build identifiers
         * (`BydOutputSettings.available`, which covers the `BYD-AUTO/` fingerprint and the
         * Qualcomm builds that do not say "BYD" in MANUFACTURER; DIPLAY.md §12).
         */
        fun detect(context: Context): VehicleProfile =
            if (runCatching { BydOutputSettings.available(context) }.getOrDefault(false) ||
                bydBuild(Build.MODEL, Build.FINGERPRINT)) BYD_DILINK else GENERIC

        /**
         * Build fields that name BYD although manufacturer and brand do not: a DiLink 3 Tang reports
         * manufacturer QUALCOMM and brand qti, with the model "BYD AUTO" and a "BYD-AUTO/" fingerprint.
         * The model must be exactly "BYD AUTO": an aftermarket unit with "BYD" somewhere in its model
         * would otherwise get the BYD brand, the bottom strip claim, BYD navigation and the battery feed.
         */
        internal fun bydBuild(model: String?, fingerprint: String?): Boolean =
            model?.trim().equals("BYD AUTO", ignoreCase = true) || fingerprint.orEmpty().startsWith("BYD-AUTO/")
    }
}
