package com.carlink.core.connection

import android.content.Context
import com.carlink.core.connection.aa.AaSessionSettings
import com.carlink.core.connection.aa.AaSessionValues
import com.shilapi.xcertplay.AirPlayPersistence

/**
 * When an Advanced picture edit turns Automatic into Custom, the engines' stored picture becomes the
 * driver's. Automatic writes its values only at a session start, so the stored ones may be older (a
 * preset chosen before Automatic): #126 kept DiPlay's 100 % / HEVC from an earlier Balanced, which the
 * FYT unit's decoder could not open. So Automatic's current choice is stored first, then the edit:
 * Custom starts from what worked. Null fields are the ones Automatic leaves to the engines.
 */
object CustomPictureSeed {
    data class Values(
        val carPlayScalePercent: Int,
        val carPlayFps: Int,
        val carPlayHevc: Boolean?,
        val carPlayDirectVideo: Boolean?,
        /** DiAuto's keys, as Automatic writes them per session ([AaSessionSettings.automaticPicture]). */
        val androidAuto: Map<String, Any>,
    )

    /** Automatic's [choice]; [hevcFailed] is [CarPlayHevcMemory.failed] (HEVC gave no picture here, so H.264). */
    fun values(choice: PictureChoice, hevcFailed: Boolean): Values = Values(
        carPlayScalePercent = choice.carPlayScalePercent,
        carPlayFps = choice.carPlayFps,
        carPlayHevc = if (hevcFailed && choice.carPlayHevc == true) false else choice.carPlayHevc,
        carPlayDirectVideo = choice.carPlayDirectVideo,
        androidAuto = AaSessionSettings.automaticPicture(choice),
    )

    /** Stores [values] in both engines. Off the main thread: DiAuto's go over IPC to `:aa`. */
    fun write(context: Context, values: Values) {
        AirPlayPersistence.saveDisplayScalePercent(context, values.carPlayScalePercent)
        AirPlayPersistence.saveFps(context, values.carPlayFps)
        values.carPlayHevc?.let { AirPlayPersistence.saveHevcEnabled(context, it) }
        values.carPlayDirectVideo?.let { AirPlayPersistence.saveDirectVideoOutput(context, it) }
        AaSessionSettings.apply(context, AaSessionValues(values.androidAuto))
    }

    /** DiPlay's stored picture, which Custom keeps ([CarPlaySettingsPolicy.map]). */
    fun storedCarPlay(context: Context) = StoredCarPlayPicture(AirPlayPersistence.loadDisplayScalePercent(context),
        AirPlayPersistence.loadFps(context), AirPlayPersistence.loadHevcEnabled(context))
}
