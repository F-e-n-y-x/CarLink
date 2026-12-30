package com.andrerinas.openheadunit.aap

import android.media.AudioManager

/**
 * CarLink: tells a permanent focus loss another app caused (the car's radio) from the ones we cause ourselves.
 *
 * Each request gets its own [Grab] as its listener, so a loss that arrives late belongs to the request it was sent
 * for and never to a newer one. Our own permanent request evicts our other one with the same AUDIOFOCUS_LOSS another
 * app would, so [take] forgets that one first. An outside grab evicts all of ours, one callback each: the last
 * callback, when nothing of ours is held any more, is the loss.
 *
 * [onLost] runs under this object's lock with the time since our newest request, and says if [tell] shall follow.
 */
internal class FocusLossWatch(
    private val now: () -> Long,
    private val onLost: (sinceRequestMs: Long) -> Boolean,
    private val tell: () -> Unit,
) {
    private val held = mutableSetOf<Grab>()
    private var requestedAtMs = 0L

    inner class Grab(private val log: (Int) -> Unit) : AudioManager.OnAudioFocusChangeListener {
        /** A loss of this request while a newer one of ours was being asked for. */
        internal var lost = false
        internal var givenBack = false

        override fun onAudioFocusChange(change: Int) {
            log(change)
            if (change == AudioManager.AUDIOFOCUS_LOSS && lost(this)) tell()
        }
    }

    /** What was held before a [take], for [refused]. */
    inner class Before internal constructor(internal val grabs: Set<Grab>, internal val requestedAtMs: Long)

    /** Before each request. [permanent]: it evicts everything of ours; otherwise only [replaced] goes. */
    @Synchronized fun take(grab: Grab, permanent: Boolean, replaced: Grab? = null): Before {
        val before = Before(held.toSet(), requestedAtMs)
        if (permanent) held.clear() else held.remove(replaced)
        held.add(grab)
        requestedAtMs = now()
        return before
    }

    /**
     * Android refused [grab], so it evicted nothing: what we held [before] is held and watched again. One of those
     * lost in the meantime was taken by another app, and counts now if nothing of ours is left.
     */
    fun refused(grab: Grab, before: Before) { if (restore(grab, before)) tell() }

    @Synchronized private fun restore(grab: Grab, before: Before): Boolean {
        if (!held.remove(grab)) return false // the session ended meanwhile
        held.addAll(before.grabs.filterNot { it.lost || it.givenBack })
        requestedAtMs = before.requestedAtMs
        return held.isEmpty() && before.grabs.any { it.lost } && onLost(now() - requestedAtMs)
    }

    /** The request was refused or given back. */
    @Synchronized fun drop(grab: Grab?) {
        grab?.givenBack = true
        held.remove(grab)
    }

    /** After every focus of ours is given back: late callbacks mean nothing. */
    @Synchronized fun close() { held.clear() }

    @Synchronized private fun lost(grab: Grab): Boolean {
        grab.lost = true
        return held.remove(grab) && held.isEmpty() && onLost(now() - requestedAtMs)
    }
}
