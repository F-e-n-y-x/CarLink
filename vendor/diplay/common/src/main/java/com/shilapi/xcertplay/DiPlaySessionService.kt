package com.shilapi.xcertplay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.shilapi.xcertplay.host.R

/** Keeps an explicitly started connection alive when another car app is in the foreground. */
class DiPlaySessionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CarPlayBackgroundSession.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "CarPlay connection", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else {
            // Android 7.x has no notification channels; the priority stands in for the channel importance.
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        }
        val open = PendingIntent.getActivity(this, 0, CarPlayScreen.intent(this), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, DiPlaySessionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = builder
            .setSmallIcon(R.drawable.ic_diplay_notification)
            .setContentTitle(CarPlayHostIntegration.appName) // CarLink
            .setContentText("CarPlay connection running")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Disconnect", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 29) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (Build.VERSION.SDK_INT >= 30 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            // Without it Android stops location updates while another car app (the reversing camera,
            // the car's own map) covers CarPlay, and the iPhone gets no position until DiPlay is back.
            if (AirPlayPersistence.loadLocationReportingEnabled(this) &&
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            held = startWithTypes(types, held) { startForeground(1, notification, it) } // CarLink
            missingTypes = types and held.inv() != 0 // CarLink
        } else startForeground(1, notification)
        foreground = true
        // CarLink (from the j0hann3sk/CarLink-ZLINK_fix fork): the session ended before this service
        // got going; stopping it any earlier crashes Android 8 ("did not then call Service.startForeground()").
        if (!requested) {
            stopForegroundCompat()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        foreground = false
        held = 0 // CarLink
        missingTypes = false // CarLink
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() = stopForeground(true)
    override fun onTaskRemoved(rootIntent: Intent?) {
        // BYD's recents force-stops the package ~10 ms after removing the task: end guidance first.
        com.shilapi.xcertplay.hud.BydNavigationOutputs.endNow()
        CarPlayBackgroundSession.stop()
        stopSelf()
    }
    companion object {
        @Volatile private var requested = false
        @Volatile private var foreground = false
        /** CarLink: the types the running service holds, and whether Android refused some of those it asked for. */
        @Volatile private var held = 0
        @Volatile private var missingTypes = false

        /** CarLink: starts the service; pairs with [stop]. */
        fun start(context: Context) {
            requested = true
            ContextCompat.startForegroundService(context, Intent(context, DiPlaySessionService::class.java))
        }

        /**
         * CarLink: CarPlay's screen is in front again, so Android may now grant the types it refused.
         * A new start is needed: it is what makes Android look at the app's visibility again.
         */
        fun onScreenShown(context: Context) {
            if (!requested || !foreground || !missingTypes) return
            runCatching { context.startService(Intent(context, DiPlaySessionService::class.java)) }
                .onFailure { android.util.Log.w("DiPlaySessionService", "could not ask for the microphone again: $it") }
        }

        /** Stops it, or, when it has not reached startForeground yet, lets it stop itself right after. */
        fun stop(context: Context) {
            requested = false
            if (foreground) context.stopService(Intent(context, DiPlaySessionService::class.java))
        }

        /**
         * CarLink: enters the foreground with [types] and returns what the service then holds. Android 14+
         * refuses the microphone and location types to a service started just after the app left the screen:
         * a new service then runs with the connected-device type alone instead of crashing the app, and a
         * running one keeps what it already holds ([held]), which a call may be using.
         */
        internal fun startWithTypes(types: Int, held: Int, enter: (Int) -> Unit): Int = try {
            enter(types)
            types
        } catch (e: SecurityException) {
            if (types == ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) throw e
            android.util.Log.w("DiPlaySessionService", "refused the microphone or location type: ${e.message}")
            if (held != 0) held else {
                enter(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
        }

        const val ACTION_STOP = "com.shihab.diplay.DISCONNECT"
        private const val CHANNEL = "diplay_connection"
    }
}
