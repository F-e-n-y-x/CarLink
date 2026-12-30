package com.carlink.core.connection

import android.content.Context
import com.carlink.core.connection.aa.AaEngineHooks
import com.carlink.core.connection.aa.AaProtocol

/** Android Auto's ":aa" process tells the main process something the driver should read ([CarLinkHost.onEngineHint]). */
object EngineHints {
    /** From ":aa": [hint] is the host's own name for it. */
    fun send(context: Context, hint: String) = AaEngineHooks.sendEvent(context, AaProtocol.KIND_HINT, hint)
}
