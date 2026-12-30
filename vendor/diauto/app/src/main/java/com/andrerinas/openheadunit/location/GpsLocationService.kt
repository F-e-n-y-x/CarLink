package com.andrerinas.openheadunit.location

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder

class GpsLocationService : Service() {
    private var gpsLocation: GpsLocation? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (gpsLocation == null) {
            gpsLocation = GpsLocation(this)
        }

        gpsLocation?.start()

        // CarLink: a hosted engine is started by its host only; a sticky GPS brought ":aa" back after a kill with no session.
        return if (com.andrerinas.openheadunit.HostIntegration.stickyService) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()

        gpsLocation?.stop()
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    companion object {
        fun intent(context: Context): Intent {
            return Intent(context, GpsLocationService::class.java)
        }
    }

}