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
        override fun onAudioFocusChange(change: Int) {
            log(change)
            if (change == AudioManager.AUDIOFOCUS_LOSS && lost(this)) tell()
        }
    }

    /** Before each request. [permanent]: it evicts everything of ours; otherwise only [replaced] goes. */
    @Synchronized fun take(grab: Grab, permanent: Boolean, replaced: Grab? = null) {
        if (permanent) held.clear() else held.remove(replaced)
        held.add(grab)
        requestedAtMs = now()
    }

    /** The request was refused or given back. */
    @Synchronized fun drop(grab: Grab?) { held.remove(grab) }

    /** After every focus of ours is given back: late callbacks mean nothing. */
    @Synchronized fun close() { held.clear() }

    @Synchronized private fun lost(grab: Grab): Boolean =
        held.remove(grab) && held.isEmpty() && onLost(now() - requestedAtMs)
}
