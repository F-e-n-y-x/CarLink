package com.carlink.core.connection

import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.diagnostics.LogMasking

/** How one engine attempt ended. */
enum class TryResult {
    /** Given up; Home shows the failure. */
    FAILED,
    /** Stopped to try again, on the same or the next path, for [TryRecord.reason]. */
    RETRIED,
    /** The engine started over by itself, with no failure. */
    RESTARTED,
    PHONE_LEFT,
    UNPLUGGED,
    DRIVER,
    WIFI_OFF,
    /** Stopped by CarLink: another start took over, or a switch to another phone. */
    STOPPED,
}

/**
 * One finished connection try, written to carlink.log as one line when its engine attempt ends, so
 * the shared log's summary can list the last tries after a restart too. [parse] reads what [format] writes.
 */
data class TryRecord(
    val engine: Engine,
    val transport: Transport,
    /** The wireless path, "USB" or "SELF_MODE" (as the "starting on" line names it). */
    val where: String,
    /** The furthest step it reached; [pictureMillis] says whether the picture came after it. */
    val stage: ProgressStage,
    /** From the engine's start (or when its screen could open, if that came later) to its end, deep sleep included. */
    val millis: Long,
    /** From the same start to the first picture; null when none came. */
    val pictureMillis: Long?,
    val result: TryResult,
    val reason: FailureReason? = null,
    val detail: String? = null,
) {
    fun format(): String = "$PREFIX$engine $transport $where stage=$stage ms=$millis picture=${pictureMillis ?: "none"} result=$result" +
        (reason?.let { " reason=$it" } ?: "") +
        (detail?.lineSequence()?.first()?.trim()?.let(LogMasking::mask)?.take(MAX_DETAIL) // masked first: a cut name or address is not recognised
           ?.ifEmpty { null }?.let { " detail=$it" } ?: "")

    companion object {
        private const val PREFIX = "try "
        private const val MAX_DETAIL = 160
        private val LINE = Regex("^try (\\w+) (\\w+) (\\w+) stage=(\\w+) ms=(\\d+) picture=(\\d+|none) result=(\\w+)(?: reason=(\\w+))?(?: detail=(.*?))?(?: #s\\d+)?$")

        /** [message] (with or without its session tag) as a record; null when it is another line, or one a newer version wrote. */
        fun parse(message: String): TryRecord? {
            if (!message.startsWith(PREFIX)) return null
            val g = (LINE.matchEntire(message) ?: return null).groupValues
            return runCatching {
                TryRecord(Engine.valueOf(g[1]), Transport.valueOf(g[2]), g[3], ProgressStage.valueOf(g[4]), g[5].toLong(), g[6].toLongOrNull(),
                    TryResult.valueOf(g[7]), g[8].ifEmpty { null }?.let(FailureReason::valueOf), g[9].ifEmpty { null })
            }.getOrNull()
        }
    }
}
