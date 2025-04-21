package com.minislop.tethersync

import android.app.Application
import android.util.Log
import com.minislop.tethersync.model.ClientState

/**
 * Application class for initializing global state
 */
class TetherSyncApp : Application() {
    
    companion object {
        private const val TAG = "TetherSyncApp"
    }
    
    override fun onCreate() {
        super.onCreate()
        
        // Initialize client state
        Log.d(TAG, "Initializing application")
        
        // Make sure ClientState is initialized
        ClientState.clientState.value
    }
}