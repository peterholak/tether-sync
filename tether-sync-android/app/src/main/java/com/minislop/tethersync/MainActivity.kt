package com.minislop.tethersync

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.minislop.tethersync.model.ClientState
import com.minislop.tethersync.service.TetherSyncService
import com.minislop.tethersync.ui.MainScreen
import com.minislop.tethersync.ui.MainScreenState
import com.minislop.tethersync.ui.theme.TetherSyncTheme
import com.minislop.tethersync.util.PreferencesManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    
    private lateinit var preferencesManager: PreferencesManager
    private var permissionsDenied by mutableStateOf(false)
    private var batteryRestricted by mutableStateOf(false)
    
    // The app can't do its job without these
    private val requiredPermissions = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.READ_PHONE_STATE
    )
    
    private val optionalPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        emptyArray()
    }
    
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionsDenied = !requiredPermissions.all(::isGranted)
        if (!permissionsDenied) startTetherSyncService()
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        preferencesManager = PreferencesManager(this)
        
        enableEdgeToEdge()
        setContent {
            val serviceRunning by ClientState.serviceRunning.collectAsState()
            val connectedClients by ClientState.connectedClients.collectAsState()
            val recording by ClientState.recording.collectAsState()
            val phone by ClientState.clientState.collectAsState()
            
            TetherSyncTheme {
                MainScreen(
                    state = MainScreenState(
                        serviceRunning = serviceRunning,
                        laptopConnected = connectedClients > 0,
                        recording = recording,
                        phone = phone,
                        permissionsDenied = permissionsDenied,
                        batteryRestricted = batteryRestricted
                    ),
                    initialSecret = preferencesManager.sharedSecret,
                    initialPort = preferencesManager.wsPort,
                    onStart = ::requestPermissionsAndStart,
                    onStop = ::stopTetherSyncService,
                    onRestart = ::restartService,
                    onOpenHotspotSettings = ::openHotspotSettings,
                    onOpenAppSettings = ::openAppSettings,
                    onAllowBackgroundUse = ::requestBatteryOptimizationExemption,
                    onUpdateSecret = { preferencesManager.sharedSecret = it },
                    onUpdatePort = { preferencesManager.wsPort = it },
                    onSendDirectDiscovery = ::sendDirectDiscovery
                )
            }
        }
    }
    
    override fun onResume() {
        super.onResume()
        
        // These can change in the system settings
        if (requiredPermissions.all(::isGranted)) permissionsDenied = false
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        batteryRestricted = !powerManager.isIgnoringBatteryOptimizations(packageName)
    }
    
    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    
    private fun requestPermissionsAndStart() {
        val missing = (requiredPermissions + optionalPermissions).filterNot(::isGranted)
        if (missing.isEmpty()) {
            startTetherSyncService()
        } else {
            requestPermissionLauncher.launch(missing.toTypedArray())
        }
    }
    
    // The service keeps its access to the location in the background, because it's started from here
    private fun startTetherSyncService() {
        startForegroundService(Intent(this, TetherSyncService::class.java).apply {
            action = TetherSyncService.ACTION_START
        })
    }
    
    private fun stopTetherSyncService() {
        stopService(Intent(this, TetherSyncService::class.java))
    }
    
    private fun restartService() {
        stopTetherSyncService()
        lifecycleScope.launch {
            // Give the service time to release the port
            delay(1000)
            startTetherSyncService()
        }
    }
    
    private fun sendDirectDiscovery() {
        startService(Intent(this, TetherSyncService::class.java).apply {
            action = TetherSyncService.ACTION_FORCE_DISCOVERY
        })
    }
    
    private fun openHotspotSettings() {
        try {
            // Not an official action, so it may not exist on every phone
            startActivity(Intent("android.settings.TETHER_SETTINGS"))
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        } catch (e: SecurityException) {
            startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        }
    }
    
    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri()))
    }
    
    private fun requestBatteryOptimizationExemption() {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()))
    }
    
    private fun packageUri(): Uri = Uri.fromParts("package", packageName, null)
}
