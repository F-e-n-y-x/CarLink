package com.carlink.core.settings

import android.content.Context
import android.os.Build
import com.carlink.core.diagnostics.EventLog
import com.shilapi.xcertplay.CarPlayHostIntegration.SessionPicture
import com.shilapi.xcertplay.media.HostVideo

/**
 * CarPlay's H.264 in software (#175): the driver's "Software video decoder" switch, and DiPlay's own fallback after
 * the video chip failed without a picture (`AvcDecoderFallback`). What DiPlay learned holds for this firmware and
 * this install of the app; an update of either starts over.
 */
object CarPlaySoftwareVideo {
    /** The driver chose software. */
    fun load(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    /** Off also ends an automatic change to software, so the next connection tries the video chip. */
    fun save(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY, on).apply()
        if (on) return
        val automatic = automatic(context)
        HostVideo.retryHardwareAvc()
        val memory = memory(context)
        if (memory.softwareRuns > 0) write(context, HostVideo.AvcMemory(hardwareWorked = memory.hardwareWorked))
        if (automatic) EventLog.add("CarLink", "CarPlay: software video switched off; the video chip is tried again")
    }

    /** DiPlay changed to software by itself, now or in an earlier run, and the driver did not choose it. */
    fun automatic(context: Context): Boolean = !load(context) && (HostVideo.softwareAvcByItself || memory(context).software)

    /**
     * Before a start: hands both to DiPlay and returns this session's picture. Software that DiPlay fell back to gets
     * at most [MAX_SCALE_PERCENT] and 30 fps, on top of [picture]'s cut; the saved values stay. A driver who switched
     * software on chooses the size and frame rate too, and an [hevc] session does not use the H.264 decoder.
     */
    fun prepare(context: Context, picture: SessionPicture?, scalePercent: Int, fps: Int, hevc: () -> Boolean): SessionPicture? {
        val app = context.applicationContext
        val chosen = load(app)
        HostVideo.softwareAvc = chosen
        HostVideo.setAvcMemoryListener { remember(app, it) }
        remember(app, HostVideo.beginAvc(memory(app), picture?.scalePercent ?: scalePercent))
        return if (chosen || !HostVideo.softwareAvcByItself || hevc()) picture else cut(picture, scalePercent, fps)
    }

    internal fun cut(picture: SessionPicture?, scalePercent: Int, fps: Int): SessionPicture? {
        val scale = picture?.scalePercent ?: scalePercent
        val rate = picture?.fps ?: fps
        if (scale <= MAX_SCALE_PERCENT && rate <= 30) return picture
        return (picture ?: SessionPicture()).copy(
            scalePercent = if (scale > MAX_SCALE_PERCENT) MAX_SCALE_PERCENT else picture?.scalePercent,
            fps = if (rate > 30) 30 else picture?.fps,
        )
    }

    /** What was kept for this firmware and app install; nothing after an update of either. */
    internal fun memory(context: Context): HostVideo.AvcMemory {
        val p = prefs(context)
        if (p.getString(KEY_BUILD, null) != build(context)) return HostVideo.AvcMemory()
        return HostVideo.AvcMemory(p.getBoolean(KEY_HARDWARE, false), p.getInt(KEY_RUNS, 0),
            p.getBoolean(KEY_SERVICE_DIED, false), p.getInt(KEY_SCALE, 0))
    }

    /** Keeps what DiPlay learned for later runs of the app. */
    fun remember(context: Context, now: HostVideo.AvcMemory) {
        val before = memory(context)
        // The reason and size only matter with software runs.
        val kept = if (now.softwareRuns > 0) now else HostVideo.AvcMemory(hardwareWorked = now.hardwareWorked)
        if (kept == before) return
        write(context, kept)
        if (kept.software != before.software) EventLog.add("CarLink",
            if (kept.software) "CarPlay: the video chip failed, the software decoder shows the picture; later connections start with it"
            else "CarPlay: the video chip is tried first again")
    }

    private fun write(context: Context, memory: HostVideo.AvcMemory) = prefs(context).edit()
        .putString(KEY_BUILD, build(context)).putBoolean(KEY_HARDWARE, memory.hardwareWorked)
        .putInt(KEY_RUNS, memory.softwareRuns).putBoolean(KEY_SERVICE_DIED, memory.serviceDied)
        .putInt(KEY_SCALE, memory.scalePercent).apply()

    private fun build(context: Context): String =
        "${Build.FINGERPRINT}|${context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime}"

    private fun prefs(context: Context) = context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
    private const val KEY = "carlink_avc_software_decoder"
    private const val KEY_BUILD = "carlink_avc_build"
    private const val KEY_HARDWARE = "carlink_avc_hardware_worked"
    private const val KEY_RUNS = "carlink_avc_software_runs"
    private const val KEY_SERVICE_DIED = "carlink_avc_service_died"
    private const val KEY_SCALE = "carlink_avc_failed_scale"
    const val MAX_SCALE_PERCENT = 75
}
