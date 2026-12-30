package com.carlink.core.connection

import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The engines' stored settings, written one at a time (#126). Advanced edits and the seed that turns
 * Automatic into Custom ([Connection.keepAutomaticPicture]) run in the order they were submitted, so an
 * edit made while the seed still runs lands after it and wins; a session's settings write
 * ([exclusive]) never runs alongside either.
 */
object EngineWrites {
    private val lock = ReentrantLock()
    private val queue = Executors.newSingleThreadExecutor { Thread(it, "carlink-engine-writes").apply { isDaemon = true } }

    /** Runs [work] on the writer thread after everything submitted before it. Its failure is its own. */
    fun submit(work: () -> Unit): Future<*> = queue.submit { lock.withLock { runCatching(work) } }

    /** Runs [work] on the calling thread while no submitted write runs. */
    fun <T> exclusive(work: () -> T): T = lock.withLock(work)
}
