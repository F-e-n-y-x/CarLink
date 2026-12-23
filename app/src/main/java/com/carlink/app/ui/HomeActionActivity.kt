package com.carlink.app.ui

import android.app.Activity
import android.os.Bundle
import android.util.Log

/**
 * Not exported, no UI: the only way into HomeActivity's sensitive requests ([HomeRequests]).
 * Forwards to HomeActivity and finishes before it would be shown (Theme.NoDisplay).
 */
class HomeActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { startActivity(HomeRequests.forward(this, intent)) }
            .onFailure { Log.w("CarLink-Launch", "Opening Home failed: ${it.javaClass.simpleName}") }
        finish()
    }
}
