package com.minislop.tethersync.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.gson.Gson
import com.minislop.tethersync.MainActivity
import com.minislop.tethersync.R
import com.minislop.tethersync.model.BaseUpdate
import com.minislop.tethersync.model.BatteryUpdate
import com.minislop.tethersync.model.LocationUpdate
import com.minislop.tethersync.model.SignalUpdate
import com.minislop.tethersync.monitors.BatteryMonitor
import com.minislop.tethersync.monitors.LocationMonitor
import com.minislop.tethersync.monitors.SignalMonitor
import com.minislop.tethersync.network.TetherSyncWebSocketServer
import com.minislop.tethersync.network.UdpDiscoveryBroadcaster
import com.minislop.tethersync.util.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service for TetherSync that coordinates all aspects of monitoring and communication
 */
class TetherSyncService : Service() {
    companion object {
        private const val TAG = "TetherSyncService"
        private const val NOTIFICATION_CHANNEL_ID = "tether_sync_channel"
        private const val NOTIFICATION_ID = 12345
        
        // Service commands
        const val ACTION_START = "action_start"
        const val ACTION_STOP = "action_stop"
        const val ACTION_UPDATE_CONFIG = "action_update_config"
        const val ACTION_FORCE_DISCOVERY = "action_force_discovery"
        
        // Default host for direct connection (localhost for emulator)
        private const val DEFAULT_DISCOVERY_HOST = "10.0.2.2" // Standard emulator host address
        private const val DISCOVERY_PORT = 5958
        
        // Periodic update interval (in milliseconds)
        private const val STATUS_UPDATE_INTERVAL = 2 * 60 * 1000L  // 2 minutes
    }
    
    // Coroutines
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Default + serviceJob)
    
    // Monitors
    private lateinit var signalMonitor: SignalMonitor
    private lateinit var batteryMonitor: BatteryMonitor
    private lateinit var locationMonitor: LocationMonitor
    
    // Network
    private lateinit var webSocketServer: TetherSyncWebSocketServer
    private val udpBroadcaster = UdpDiscoveryBroadcaster()
    
    // Preferences
    private lateinit var preferencesManager: PreferencesManager
    
    // Service state
    private val isRunning = AtomicBoolean(false)
    private var lastServiceState = ""
    private var lastNetworkType = ""
    
    // Periodic update tracking
    private var lastUpdateTime = 0L
    
    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service created")
        
        // Initialize preferences
        preferencesManager = PreferencesManager(this)
        
        // Initialize monitors
        signalMonitor = SignalMonitor(this)
        batteryMonitor = BatteryMonitor(this)
        locationMonitor = LocationMonitor(this)
        
        // Initialize WebSocket server
        val wsPort = preferencesManager.wsPort
        webSocketServer = TetherSyncWebSocketServer(wsPort)
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startService()
            ACTION_STOP -> stopSelf()
            ACTION_UPDATE_CONFIG -> updateConfig()
            ACTION_FORCE_DISCOVERY -> forceDirectDiscovery()
        }
        
        return START_STICKY
    }
    
    /**
     * Force a direct discovery for emulator testing
     * This uses TCP instead of UDP broadcast to directly connect to the desktop app
     */
    private fun forceDirectDiscovery() {
        if (!isRunning.get()) {
            // Service not running, start it first
            startService()
        }
        
        // Send a direct TCP message to the desktop app
        serviceScope.launch {
            try {
                val wsPort = preferencesManager.wsPort
                val secret = preferencesManager.sharedSecret
                val message = "HELLO port=$wsPort secret=$secret"
                
                withContext(Dispatchers.IO) {
                    try {
                        val socket = Socket(DEFAULT_DISCOVERY_HOST, DISCOVERY_PORT)
                        val writer = PrintWriter(socket.getOutputStream(), true)
                        writer.println(message)
                        writer.flush()
                        
                        // Wait briefly for a response
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                        socket.soTimeout = 1000
                        val response = reader.readLine()
                        
                        if (response != null) {
                            Log.d(TAG, "Received direct discovery response: $response")
                        }
                        
                        socket.close()
                        
                        Log.d(TAG, "Direct discovery message sent successfully")
                        
                        // Update notification with status
                        updateServiceNotification("Direct discovery sent - awaiting connection")
                    } catch (e: Exception) {
                        Log.e(TAG, "Error sending direct discovery", e)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error initiating direct discovery", e)
            }
        }
    }
    
    override fun onBind(intent: Intent?): IBinder? {
        return null // No binding supported
    }
    
    override fun onDestroy() {
        stopService()
        serviceScope.cancel()
        super.onDestroy()
        Log.d(TAG, "Service destroyed")
    }
    
    /**
     * Start the service and all its components
     */
    private fun startService() {
        if (isRunning.getAndSet(true)) {
            Log.d(TAG, "Service already running")
            return
        }
        
        Log.d(TAG, "Starting service")
        
        // Create notification channel
        createNotificationChannel()
        
        // Start as foreground service
        // The location type keeps location working with the screen off, but requires the permission
        val hasLocationPermission = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        startForeground(
            NOTIFICATION_ID,
            createNotification("Initializing..."),
            if (hasLocationPermission) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        
        // Start the WebSocket server in a separate thread
        serviceScope.launch {
            try {
                webSocketServer.start()
                Log.d(TAG, "WebSocket server started on port ${webSocketServer.port}")
                
                // Broadcast UDP discovery message periodically
                startDiscoveryBroadcasts()
                
                // Start monitoring all sensors
                startMonitoring()
                
                // Start periodic status updates
                startPeriodicStatusUpdates()
                
                // Process commands from clients
                processCommands()
                
                // Request battery optimization exemption
                requestBatteryOptimizationExemption()
                
                // Update notification with status
                updateServiceNotification("Running - waiting for connections")
            } catch (e: Exception) {
                Log.e(TAG, "Error starting WebSocket server", e)
                stopSelf()
            }
        }
    }
    
    /**
     * Stop the service and clean up
     */
    private fun stopService() {
        if (!isRunning.getAndSet(false)) {
            return
        }
        
        Log.d(TAG, "Stopping service")
        
        try {
            // Stop all monitoring
            signalMonitor.stopMonitoring()
            batteryMonitor.stopMonitoring()
            locationMonitor.stopContinuousTracking()
            
            // Stop WebSocket server with a timeout to ensure proper shutdown
            try {
                Log.d(TAG, "Stopping WebSocket server...")
                // Give existing connections time to close gracefully
                webSocketServer.stop(1000)
                Log.d(TAG, "WebSocket server stopped")
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping WebSocket server", e)
            }
            
            // Cancel all coroutines
            serviceJob.cancel()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping service", e)
        }
    }
    
    /**
     * Update the service configuration
     */
    private fun updateConfig() {
        if (!isRunning.get()) {
            Log.d(TAG, "Service not running, ignoring config update")
            return
        }
        
        Log.d(TAG, "Updating service configuration")
        // Could update components with new settings here
    }
    
    /**
     * Start periodic status updates that ensure regular updates even if nothing changes
     * Only sends updates if no other update has been sent for at least STATUS_UPDATE_INTERVAL
     */
    private fun startPeriodicStatusUpdates() {
        serviceScope.launch {
            while (isRunning.get()) {
                try {
                    val currentTime = System.currentTimeMillis()
                    
                    // Check if connected clients exist and if it's been at least 2 minutes since last update
                    if (webSocketServer.hasConnectedClients() && 
                        currentTime - lastUpdateTime >= STATUS_UPDATE_INTERVAL) {
                        
                        Log.d(TAG, "Sending periodic status update (last update was ${(currentTime - lastUpdateTime) / 1000} seconds ago)")
                        
                        // Send battery and signal updates
                        batteryMonitor.checkAndSendCurrentBattery()
                        signalMonitor.checkAndSendCurrentSignal()
                        
                        // Check if there's a location available (even older ones are ok for regular updates)
                        serviceScope.launch {
                            try {
                                // For periodic updates, we can use locations up to 30 minutes old
                                val locationUpdate = locationMonitor.getRecentLocationIfAvailable(maxAgeMs = 30 * 60 * 1000)
                                if (locationUpdate != null) {
                                    Log.d(TAG, "Including available location with periodic update")
                                    // Location update is already sent to clients by the locationMonitor
                                } else {
                                    // For regular updates, we'll use even older locations if available
                                    locationMonitor.getLastLocation()
                                    Log.d(TAG, "Including last known location with periodic update")
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Error checking for location", e)
                            }
                        }
                        
                        // lastUpdateTime will be updated by the sendUpdateToClients() function
                    }
                    
                    // Wait before next check (30 seconds)
                    delay(30000)
                } catch (e: Exception) {
                    Log.e(TAG, "Error in periodic status updates", e)
                    delay(60000) // Longer delay on error
                }
            }
        }
    }

    /**
     * Start all monitoring components
     */
    private fun startMonitoring() {
        // Start signal monitoring
        signalMonitor.startMonitoring()
        
        // Start battery monitoring
        batteryMonitor.startMonitoring()
        
        // Collect signal updates
        serviceScope.launch {
            signalMonitor.signalUpdates.collect { update ->
                handleSignalUpdate(update)
            }
        }
        
        // Collect battery updates
        serviceScope.launch {
            batteryMonitor.batteryUpdates.collect { update ->
                sendUpdateToClients(update)
            }
        }
        
        // Collect location updates - these are typically one-shots 
        // triggered by signal changes or commands
        serviceScope.launch {
            locationMonitor.locationUpdates.collect { update ->
                sendUpdateToClients(update)
            }
        }
    }
    
    /**
     * Process commands from clients
     */
    private fun processCommands() {
        serviceScope.launch {
            webSocketServer.commandsFlow.collect { commandMsg ->
                try {
                    // Process command - supports LOCATE, TRACK_START, TRACK_STOP and connection events
                    if (commandMsg.contains("\"cmd\":\"LOCATE\"")) {
                        Log.d(TAG, "Received LOCATE command")
                        // Can take a while, so don't hold up the commands that follow
                        serviceScope.launch {
                            val location = locationMonitor.getHighAccuracyLocation()
                            Log.d(TAG, "Sending location response: $location")
                        }
                    } else if (commandMsg.contains("\"cmd\":\"TRACK_START\"")) {
                        locationMonitor.startContinuousTracking()
                    } else if (commandMsg.contains("\"cmd\":\"TRACK_STOP\"")) {
                        locationMonitor.stopContinuousTracking()
                    } else if (commandMsg == "CONNECTION_CLOSED") {
                        // The laptop asks again when it reconnects, if it's still recording
                        if (!webSocketServer.hasConnectedClients()) {
                            locationMonitor.stopContinuousTracking()
                        }
                    } else if (commandMsg == "CONNECTION_ESTABLISHED") {
                        Log.d(TAG, "New client connected, sending initial state")
                        // Send current state to the new client
                        sendInitialState()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing command", e)
                }
            }
        }
    }
    
    /**
     * Handle a signal update, with special processing for service state changes
     */
    private suspend fun handleSignalUpdate(update: SignalUpdate) {
        // Send the update to clients
        sendUpdateToClients(update)
        
        // Update client state
        com.minislop.tethersync.model.ClientState.updateSignal(
            dbm = update.signal.dbm,
            status = update.signal.status,
            type = update.signal.type
        )
        
        // Check if either service state or network type changed
        val statusChanged = update.signal.status != lastServiceState
        val networkTypeChanged = update.signal.type != lastNetworkType
        
        if (statusChanged || networkTypeChanged) {
            val previousState = lastServiceState
            val previousType = lastNetworkType
            
            // Update our stored values
            lastServiceState = update.signal.status
            lastNetworkType = update.signal.type
            
            Log.d(TAG, "Signal change: Status: $previousState -> ${update.signal.status}, " +
                    "Type: $previousType -> ${update.signal.type}")
            
            // Get a location on significant changes:
            // 1. Service state changes (in/out of service)
            // 2. Network type changes (LTE/5G/3G/etc.)
            // Not needed during continuous tracking, which already sends regular locations.
            if (!locationMonitor.isActiveTracking) {
                Log.d(TAG, "Getting location due to signal change")
                // First check if there's a very recent location available
                val recentLocation = locationMonitor.getRecentLocationIfAvailable(maxAgeMs = 30 * 1000) // 30 seconds max age
                
                if (recentLocation != null) {
                    // Use the very recent location
                    Log.d(TAG, "Using very recent location for signal change update")
                } else {
                    // No very recent location available, request a high-accuracy location
                    Log.d(TAG, "No very recent location available, requesting high-accuracy location")
                    val locationUpdate = locationMonitor.getHighAccuracyLocation()
                }
                
                // Update the timestamp since we just got a location update
                lastUpdateTime = System.currentTimeMillis()
            }
        }
        
        // Update notification with current signal info
        updateServiceNotification("${update.signal.status} - ${update.signal.dbm} dBm (${update.signal.type})")
    }
    
    /**
     * Send an update to connected clients
     */
    private fun sendUpdateToClients(update: BaseUpdate) {
        if (webSocketServer.hasConnectedClients()) {
            webSocketServer.sendUpdate(update)
            
            // Update client state based on update type
            when (update) {
                is BatteryUpdate -> {
                    com.minislop.tethersync.model.ClientState.updateBattery(
                        level = update.battery.level,
                        charging = update.battery.charging
                    )
                    // Update the timestamp since we just sent an update
                    lastUpdateTime = System.currentTimeMillis()
                }
                is LocationUpdate -> {
                    com.minislop.tethersync.model.ClientState.updateLocation(
                        lat = update.location.lat,
                        lon = update.location.lon,
                        acc = update.location.acc
                    )
                    // Update the timestamp since we just sent an update
                    lastUpdateTime = System.currentTimeMillis()
                }
                is SignalUpdate -> {
                    // SignalUpdate is already handled in handleSignalUpdate,
                    // but we need this for exhaustiveness
                    // Update the timestamp since we just sent an update
                    lastUpdateTime = System.currentTimeMillis()
                }
            }
            
            // Update connected clients count
            com.minislop.tethersync.model.ClientState.updateConnectedClients(
                webSocketServer.getConnectedClientCount()
            )
        }
    }
    
    /**
     * Send initial state to a newly connected client
     */
    private fun sendInitialState() {
        serviceScope.launch {
            try {
                // 1. First, send current battery status
                batteryMonitor.checkAndSendCurrentBattery()
                
                // 2. Next, send current signal status - will trigger immediately  
                signalMonitor.checkAndSendCurrentSignal()
                
                // 3. Get an initial location only if we have active clients
                if (webSocketServer.hasConnectedClients()) {
                    // For initial state, we can use any available location
                    // Don't request a new location - just use whatever is already available
                    locationMonitor.getLastLocation() // Use last known to avoid GPS delay
                }
                
                // Reset the update timer since we just sent everything
                lastUpdateTime = System.currentTimeMillis()
                
                Log.d(TAG, "Initial state sent to new client")
            } catch (e: Exception) {
                Log.e(TAG, "Error sending initial state", e)
            }
        }
    }
    
    /**
     * Start broadcasting UDP discovery messages periodically, but only when not connected
     */
    private fun startDiscoveryBroadcasts() {
        serviceScope.launch {
            while (isRunning.get()) {
                try {
                    // Only broadcast if we don't have any connected clients
                    if (!webSocketServer.hasConnectedClients()) {
                        // Send discovery broadcast
                        val wsPort = preferencesManager.wsPort
                        val secret = preferencesManager.sharedSecret
                        
                        udpBroadcaster.broadcastHello(wsPort, secret)
                        Log.d(TAG, "Sent discovery broadcast - searching for desktops")
                        
                        // Broadcast every 10 seconds when looking for connections
                        delay(10000L)
                    } else {
                        // If we have clients, don't broadcast, just check occasionally
                        Log.d(TAG, "Already connected to desktop - skipping discovery broadcast")
                        delay(30000L) // Check every 30 seconds if we're still connected
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error in discovery broadcast", e)
                    delay(30000L) // Delay longer on error
                }
            }
        }
    }
    
    /**
     * Create the notification channel
     */
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Tether Sync Service"
            val descriptionText = "Monitors phone status for tethered laptops"
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(NOTIFICATION_CHANNEL_ID, name, importance).apply {
                description = descriptionText
            }
            
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }
    
    /**
     * Create the foreground service notification
     */
    private fun createNotification(statusText: String): Notification {
        // Create an intent to open the app
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingOpenIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE
        )
        
        // Create an intent to stop the service
        val stopIntent = Intent(this, TetherSyncService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStopIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE
        )
        
        // Build the notification
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("Tether Sync")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pendingOpenIntent)
            .addAction(0, "Stop", pendingStopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
    
    /**
     * Update the service notification with new status
     */
    private fun updateServiceNotification(statusText: String) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, createNotification(statusText))
    }
    
    /**
     * Request battery optimization exemption
     */
    private fun requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            val packageName = packageName
            
            if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
                Log.d(TAG, "App is not exempt from battery optimizations, showing notification")
                
                // Instead of opening the settings directly, we'll notify the user
                val notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
                    .setContentTitle("Battery Optimization")
                    .setContentText("Disable battery optimization for reliable updates")
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .setContentIntent(
                        PendingIntent.getActivity(
                            this,
                            2,
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:$packageName")
                            },
                            PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                    .build()
                
                val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                notificationManager.notify(NOTIFICATION_ID + 1, notification)
            }
        }
    }
}