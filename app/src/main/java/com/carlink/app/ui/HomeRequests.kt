package com.carlink.app.ui

import android.content.Context
import android.content.Intent
import com.carlink.core.core.PhoneKind
import java.security.SecureRandom

/**
 * The two things HomeActivity does on request that another app must not be able to ask for:
 * start an automatic connection to a Bluetooth phone, and CarPlay's "Reset CarPlay Wi-Fi" (stop the
 * session and remove the Wi-Fi Direct group). HomeActivity has to stay exported (it is the
 * launcher, HOME and CAR_DOCK activity), so any app could put those extras on it.
 *
 * CarLink sends them to [HomeActionActivity] instead, which is not exported: only CarLink itself
 * (either process, and CarLink's PendingIntents, whose sender is CarLink) can start it. It forwards
 * them to HomeActivity with a single-use random token kept only in this process's memory, and
 * HomeActivity acts on them only with a token from [forward] ([take]). The token is made when the
 * trampoline runs, in the same process as HomeActivity, so a notification that fires after a
 * process restart still works; a token from an earlier process, a copy, or a guess does not.
 * Android names no reliable sender for a plain startActivity (the referrer is set by the caller),
 * so the check does not use it.
 */
object HomeRequests {
    sealed interface Request {
        data class AutoPhone(val address: String, val kind: PhoneKind, val name: String?) : Request
        data object WifiRecovery : Request
    }

    internal const val EXTRA_TOKEN = "com.carlink.app.extra.HOME_ACTION_TOKEN"
    private const val EXTRA_PAGE = "page"
    private const val PAGE_WIFI_RECOVERY = "wireless-recovery" // DiPlay's page name
    private const val MAX_PENDING = 8

    private val random = SecureRandom()
    private val pending = LinkedHashSet<String>()

    /** CarLink's own request to connect [address] once Home is in front (HomeLauncher). */
    fun autoPhoneIntent(context: Context, address: String, kind: PhoneKind, name: String?): Intent =
        Intent(context, HomeActionActivity::class.java)
            .putExtra(HomeActivity.EXTRA_AUTO_PHONE_ADDRESS, address)
            .putExtra(HomeActivity.EXTRA_AUTO_PHONE_KIND, kind.name)
            .putExtra(HomeActivity.EXTRA_AUTO_PHONE_NAME, name)

    /**
     * What [HomeActionActivity] starts for [incoming]: HomeActivity with the same requests and
     * launch flags, no action (so LaunchIntoProjection keeps treating it as CarLink's own start,
     * #176), and a fresh token. A trampoline relaunched from Recents forwards plain Home.
     */
    fun forward(context: Context, incoming: Intent): Intent {
        val home = HomeActivity.intent(context)
            .addFlags(incoming.flags and FORWARDED_FLAGS)
        if (incoming.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return home
        var any = false
        for (key in listOf(HomeActivity.EXTRA_AUTO_PHONE_ADDRESS, HomeActivity.EXTRA_AUTO_PHONE_KIND, HomeActivity.EXTRA_AUTO_PHONE_NAME)) {
            incoming.getStringExtra(key)?.let { home.putExtra(key, it); any = true }
        }
        if (incoming.getStringExtra(EXTRA_PAGE) == PAGE_WIFI_RECOVERY) { home.putExtra(EXTRA_PAGE, PAGE_WIFI_RECOVERY); any = true }
        if (any) home.putExtra(EXTRA_TOKEN, issue())
        return home
    }

    /**
     * The requests on [intent] that came through [forward], at most once per token. Always removes
     * the sensitive extras and the token, so they neither linger on the intent nor act later.
     * The Settings page extra is harmless and left for HomeActivity.
     */
    fun take(intent: Intent): List<Request> {
        val trusted = intent.getStringExtra(EXTRA_TOKEN)?.let(::redeem) == true
        val address = intent.getStringExtra(HomeActivity.EXTRA_AUTO_PHONE_ADDRESS)
        val kind = intent.getStringExtra(HomeActivity.EXTRA_AUTO_PHONE_KIND)?.let { runCatching { PhoneKind.valueOf(it) }.getOrNull() }
        val name = intent.getStringExtra(HomeActivity.EXTRA_AUTO_PHONE_NAME)
        val recovery = intent.getStringExtra(EXTRA_PAGE) == PAGE_WIFI_RECOVERY
        intent.removeExtra(EXTRA_TOKEN)
        intent.removeExtra(HomeActivity.EXTRA_AUTO_PHONE_ADDRESS)
        intent.removeExtra(HomeActivity.EXTRA_AUTO_PHONE_KIND)
        intent.removeExtra(HomeActivity.EXTRA_AUTO_PHONE_NAME)
        if (recovery) intent.removeExtra(EXTRA_PAGE)
        if (!trusted) return emptyList()
        return buildList {
            if (address != null && kind != null) add(Request.AutoPhone(address, kind, name))
            if (recovery) add(Request.WifiRecovery)
        }
    }

    /** DiPlay's home and settings buttons open Home; its "Reset CarPlay Wi-Fi" goes through [HomeActionActivity]. */
    fun wireDiPlay() {
        com.shilapi.xcertplay.CarPlayHostIntegration.homeActivity = HomeActivity::class.java
        com.shilapi.xcertplay.CarPlayHostIntegration.homeRequestActivity = HomeActionActivity::class.java
    }

    /** For tests: what a process restart does to the pending tokens. */
    internal fun forgetAll() = synchronized(pending) { pending.clear() }

    private fun issue(): String {
        val token = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        synchronized(pending) {
            pending += token
            while (pending.size > MAX_PENDING) pending.remove(pending.first())
        }
        return token
    }

    private fun redeem(token: String): Boolean = synchronized(pending) { pending.remove(token) }

    private const val FORWARDED_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or
        Intent.FLAG_ACTIVITY_CLEAR_TOP
}
