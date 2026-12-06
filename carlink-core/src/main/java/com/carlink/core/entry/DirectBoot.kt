package com.carlink.core.entry

import android.content.Context
import android.os.UserManager

/**
 * [UsbRouterActivity] is direct-boot aware, so a phone plugged in before the user unlocks can
 * start CarLink's process while credential-encrypted storage, where every CarLink preference and
 * file lives, is still unreadable (reading SharedPreferences then throws).
 */
object DirectBoot {
    fun isLocked(context: Context): Boolean =
        context.getSystemService(UserManager::class.java)?.isUserUnlocked == false
}
