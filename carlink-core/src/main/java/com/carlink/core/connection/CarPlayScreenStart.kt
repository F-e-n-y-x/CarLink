package com.carlink.core.connection

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayHostIntegration
import java.lang.ref.WeakReference

/**
 * Where the CarPlay screen opens. Normally a task of its own, started from the application. With "Keep
 * CarPlay in the launcher card" on (#244) it opens in CarLink's task, started from the CarLink screen in
 * front: a launcher card is a display of the launcher's own, and only a start from there stays on it.
 */
object CarPlayScreenStart {
    private var front: WeakReference<Activity>? = null

    /** Main process, before the first activity: knows which of CarLink's screens is resumed. */
    fun install(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) { front = WeakReference(activity) }
        override fun onActivityPaused(activity: Activity) { if (front?.get() === activity) front = null }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    })

    fun intent(app: Application): Intent = CarPlayHostIntegration.screenIntent(app)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

    /**
     * Main thread. Throws what Android throws, as [Application.startActivity]. [from]: the CarLink screen that
     * asks, where there is one; a screen still in onCreate or onNewIntent is not in [front] yet.
     */
    fun open(app: Application, intent: Intent, options: Bundle? = null, from: Activity? = null) {
        if (!AirPlayPersistence.loadCarPlaySameTask(app)) return (from ?: app).startActivity(intent, options)
        val screen = (from ?: front?.get())?.takeUnless { it.isFinishing || it.isDestroyed } ?: return app.startActivity(intent, options)
        val own = Intent(intent).apply { flags = flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv() }
        check(CarPlayHostIntegration.openScreen(screen, own)) { "the launcher card refused the CarPlay screen" }
    }
}
