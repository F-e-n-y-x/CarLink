package com.andrerinas.openheadunit.aap

import android.media.AudioManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * CarLink: tells a permanent focus loss another app caused (the car's radio) from the ones we cause ourselves.
 *
 * A permanent request of our own evicts our other listener with the same AUDIOFOCUS_LOSS another app would, and one
 * outside grab evicts both of ours at once. So a listener counts only in the round it was last armed in: our own
 * permanent request and the first loss reported each end the round.
 *
 * Android knows a focus holder by its listener object, so each kind of request keeps one [Listener] for the session; a
 * new one per request would leave the old request behind when focus is given back.
 */
internal class FocusLossWatch(private val onLost: () -> Unit) {
    private val round = AtomicInteger()

    inner class Listener(private val log: (Int) -> Unit) : AudioManager.OnAudioFocusChangeListener {
        @Volatile private var armedIn = -1

        /** Before each request made with this listener. [permanent]: it evicts our other listener, which is no loss. */
        fun arm(permanent: Boolean) {
            armedIn = if (permanent) round.incrementAndGet() else round.get()
        }

        override fun onAudioFocusChange(change: Int) {
            log(change)
            val mine = armedIn
            if (change == AudioManager.AUDIOFOCUS_LOSS && round.compareAndSet(mine, mine + 1)) onLost()
        }
    }

    /** After every focus of ours is given back: late callbacks mean nothing. */
    fun close() { round.incrementAndGet() }
}
