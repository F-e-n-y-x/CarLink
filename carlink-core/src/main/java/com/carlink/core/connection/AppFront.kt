package com.carlink.core.connection

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/** Is one of CarLink's own screens in front (either process)? */
internal object AppFront {
    /** Only the caller's own processes are listed; IMPORTANCE_FOREGROUND is a resumed activity from Android 10. False before it: a foreground service counts there. */
    fun inFront(context: Context): Boolean = Build.VERSION.SDK_INT >= 29 &&
        context.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty()
            .any { it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND }
}
