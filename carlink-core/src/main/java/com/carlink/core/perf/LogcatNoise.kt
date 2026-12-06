package com.carlink.core.perf

/**
 * Engine lines that repeat for a whole session and say nothing: kept out of every logcat CarLink
 * stores ([PerfProbe]'s files/perf logs) or shares (the shared connection log's logcat block).
 */
object LogcatNoise {
    private val MARKS = listOf("BYD nav input event=", "fragment accounting", "[UI_DEBUG]")
    fun matches(line: String) = MARKS.any { line.contains(it) }
}
