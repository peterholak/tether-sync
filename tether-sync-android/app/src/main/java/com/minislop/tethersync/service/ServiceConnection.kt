package com.minislop.tethersync.service

import android.app.ActivityManager
import android.content.Context

/**
 * Helper class to check if the TetherSyncService is running
 */
object ServiceConnection {
    /**
     * Check if the service is running
     */
    fun isServiceRunning(context: Context): Boolean {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        
        for (service in activityManager.getRunningServices(Int.MAX_VALUE)) {
            if (TetherSyncService::class.java.name == service.service.className) {
                return true
            }
        }
        
        return false
    }
}