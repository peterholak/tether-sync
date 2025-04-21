package com.minislop.tethersync.util

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class PreferencesManager(context: Context) {
    
    companion object {
        private const val PREFS_FILE_NAME = "tether_sync_prefs"
        private const val KEY_SHARED_SECRET = "shared_secret"
        private const val KEY_WS_PORT = "websocket_port"
        private const val KEY_HEARTBEAT_INTERVAL = "heartbeat_interval"
        private const val KEY_LAST_KNOWN_CLIENT_IP = "last_known_client_ip"
        private const val KEY_LAST_KNOWN_CLIENT_PORT = "last_known_client_port"
        private const val KEY_BATTERY_THRESHOLD = "battery_threshold"
        private const val KEY_SIGNAL_THRESHOLD = "signal_threshold"
        
        // Default values
        const val DEFAULT_SHARED_SECRET = "your-secret-here"
        const val DEFAULT_WS_PORT = 5959
        const val DEFAULT_HEARTBEAT_INTERVAL = 60 // seconds
        const val DEFAULT_BATTERY_THRESHOLD = 1 // percentage points
        const val DEFAULT_SIGNAL_THRESHOLD = 10 // dBm
    }
    
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()
    
    private val prefs = EncryptedSharedPreferences.create(
        context,
        PREFS_FILE_NAME,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    
    // Shared secret
    var sharedSecret: String
        get() = prefs.getString(KEY_SHARED_SECRET, DEFAULT_SHARED_SECRET) ?: DEFAULT_SHARED_SECRET
        set(value) = prefs.edit().putString(KEY_SHARED_SECRET, value).apply()
    
    // WebSocket port
    var wsPort: Int
        get() = prefs.getInt(KEY_WS_PORT, DEFAULT_WS_PORT)
        set(value) = prefs.edit().putInt(KEY_WS_PORT, value).apply()
    
    // Heartbeat interval
    var heartbeatInterval: Int
        get() = prefs.getInt(KEY_HEARTBEAT_INTERVAL, DEFAULT_HEARTBEAT_INTERVAL)
        set(value) = prefs.edit().putInt(KEY_HEARTBEAT_INTERVAL, value).apply()
    
    // Last known client IP
    var lastKnownClientIp: String?
        get() = prefs.getString(KEY_LAST_KNOWN_CLIENT_IP, null)
        set(value) = prefs.edit().putString(KEY_LAST_KNOWN_CLIENT_IP, value).apply()
    
    // Last known client port 
    var lastKnownClientPort: Int
        get() = prefs.getInt(KEY_LAST_KNOWN_CLIENT_PORT, 0)
        set(value) = prefs.edit().putInt(KEY_LAST_KNOWN_CLIENT_PORT, value).apply()
    
    // Battery change threshold (percentage points)
    var batteryThreshold: Int
        get() = prefs.getInt(KEY_BATTERY_THRESHOLD, DEFAULT_BATTERY_THRESHOLD)
        set(value) = prefs.edit().putInt(KEY_BATTERY_THRESHOLD, value).apply()
    
    // Signal strength change threshold (dBm)
    var signalThreshold: Int
        get() = prefs.getInt(KEY_SIGNAL_THRESHOLD, DEFAULT_SIGNAL_THRESHOLD)
        set(value) = prefs.edit().putInt(KEY_SIGNAL_THRESHOLD, value).apply()
    
    // Clear client information
    fun clearClientInfo() {
        prefs.edit()
            .remove(KEY_LAST_KNOWN_CLIENT_IP)
            .remove(KEY_LAST_KNOWN_CLIENT_PORT)
            .apply()
    }
}