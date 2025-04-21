package com.minislop.tethersync.monitors

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import com.minislop.tethersync.model.BatteryInfo
import com.minislop.tethersync.model.BatteryUpdate
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Monitors battery status and reports significant changes
 */
class BatteryMonitor(private val context: Context) {
    private val TAG = "BatteryMonitor"
    
    // Battery updates flow
    private val _batteryUpdates = MutableSharedFlow<BatteryUpdate>(
        extraBufferCapacity = 10,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val batteryUpdates = _batteryUpdates.asSharedFlow()
    
    // Last known values for throttling
    private var lastBatteryLevel = -1
    private var lastChargingState = false
    private var isRegistered = false
    
    // Threshold for reporting battery changes (in percentage points)
    private val batteryThreshold = 1 // Changed to 1% to report more frequently
    
    // BroadcastReceiver for battery changes
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                processBatteryChanged(intent)
            }
        }
    }
    
    /**
     * Start monitoring battery status
     */
    fun startMonitoring() {
        if (isRegistered) return
        
        try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            context.registerReceiver(batteryReceiver, filter)
            isRegistered = true
            Log.d(TAG, "Battery monitoring started")
            
            // Initial check
            checkAndSendCurrentBattery()
        } catch (e: Exception) {
            Log.e(TAG, "Error starting battery monitoring", e)
        }
    }
    
    /**
     * Stop monitoring
     */
    fun stopMonitoring() {
        if (!isRegistered) return
        
        try {
            context.unregisterReceiver(batteryReceiver)
            isRegistered = false
            Log.d(TAG, "Battery monitoring stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping battery monitoring", e)
        }
    }
    
    /**
     * Force a check of current battery status and send update
     */
    fun checkAndSendCurrentBattery() {
        try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            intent?.let { processBatteryChanged(it, true) }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking current battery", e)
        }
    }
    
    /**
     * Process battery changed intent
     */
    private fun processBatteryChanged(intent: Intent, force: Boolean = false) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else level
        
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                         status == BatteryManager.BATTERY_STATUS_FULL
        
        // Check if this is a significant change worth reporting
        if (force || Math.abs(batteryPct - lastBatteryLevel) >= batteryThreshold || isCharging != lastChargingState) {
            // Create and emit battery update
            val batteryInfo = BatteryInfo(
                level = batteryPct,
                charging = isCharging
            )
            
            val update = BatteryUpdate(
                battery = batteryInfo
            )
            
            // Save last values
            lastBatteryLevel = batteryPct
            lastChargingState = isCharging
            
            // Emit update
            _batteryUpdates.tryEmit(update)
            
            Log.d(TAG, "Battery update: $batteryPct% charging=$isCharging")
        }
    }
}