package com.minislop.tethersync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.compose.runtime.collectAsState
import com.minislop.tethersync.model.ClientState
import com.minislop.tethersync.model.ClientStateData
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import android.widget.Toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import androidx.core.content.ContextCompat
import com.minislop.tethersync.service.TetherSyncService
import com.minislop.tethersync.service.ServiceConnection
import com.minislop.tethersync.ui.theme.TetherSyncTheme
import com.minislop.tethersync.util.PreferencesManager

class MainActivity : ComponentActivity() {
    
    private lateinit var preferencesManager: PreferencesManager
    private var serviceRunning = mutableStateOf(false)
    
    // Required permissions
    private val requiredPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.FOREGROUND_SERVICE,
            Manifest.permission.INTERNET
        )
    } else {
        arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.FOREGROUND_SERVICE,
            Manifest.permission.INTERNET
        )
    }
    
    // Permission request launcher
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        var allGranted = true
        permissions.entries.forEach { entry ->
            if (!entry.value) {
                allGranted = false
            }
        }
        
        if (allGranted) {
            // All permissions granted, check background location separately
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.ACCESS_BACKGROUND_LOCATION
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    // Background location not granted, show rationale and request
                    requestBackgroundLocation()
                } else {
                    // All permissions granted, start service
                    startTetherSyncService()
                }
            } else {
                // Android < 10, start service
                startTetherSyncService()
            }
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Initialize preferences
        preferencesManager = PreferencesManager(this)
        
        // Check if service is running
        serviceRunning.value = isServiceRunning()
        
        enableEdgeToEdge()
        setContent {
            TetherSyncTheme {
                TetherSyncApp(
                    serviceRunning = serviceRunning.value,
                    onStartService = { checkAndRequestPermissions() },
                    onStopService = { stopTetherSyncService() },
                    onRestartService = { restartService() },
                    sharedSecret = preferencesManager.sharedSecret,
                    onUpdateSecret = { preferencesManager.sharedSecret = it },
                    wsPort = preferencesManager.wsPort,
                    onUpdatePort = { preferencesManager.wsPort = it }
                )
            }
        }
    }
    
    private fun isServiceRunning(): Boolean {
        return ServiceConnection.isServiceRunning(this)
    }
    
    private fun checkAndRequestPermissions() {
        val pendingPermissions = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
        
        when {
            pendingPermissions.isEmpty() -> {
                // All permissions granted, start service
                startTetherSyncService()
            }
            pendingPermissions.contains(Manifest.permission.ACCESS_BACKGROUND_LOCATION) &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                // Request non-background permissions first
                val foregroundPermissions = pendingPermissions.filter {
                    it != Manifest.permission.ACCESS_BACKGROUND_LOCATION
                }.toTypedArray()
                
                if (foregroundPermissions.isNotEmpty()) {
                    requestPermissionLauncher.launch(foregroundPermissions)
                } else {
                    requestBackgroundLocation()
                }
            }
            else -> {
                // Request all other permissions
                requestPermissionLauncher.launch(pendingPermissions)
            }
        }
    }
    
    private fun requestBackgroundLocation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Use Android's standard AlertDialog for Activity context
            android.app.AlertDialog.Builder(this)
                .setTitle("Background Location Required")
                .setMessage("Tether Sync needs background location access to record locations when signal is lost or restored. This helps map out signal dead zones.")
                .setPositiveButton("Grant Access") { _, _ ->
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    intent.data = Uri.fromParts("package", packageName, null)
                    startActivity(intent)
                }
                .setNegativeButton("Continue Without It") { _, _ ->
                    // Start service anyway, just won't have background location
                    startTetherSyncService()
                }
                .show()
        }
    }
    
    private fun startTetherSyncService() {
        val intent = Intent(this, TetherSyncService::class.java).apply {
            action = TetherSyncService.ACTION_START
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        
        serviceRunning.value = true
    }
    
    private fun stopTetherSyncService() {
        val intent = Intent(this, TetherSyncService::class.java).apply {
            action = TetherSyncService.ACTION_STOP
        }
        stopService(intent)
        
        serviceRunning.value = false
    }
    
    private fun restartService() {
        // First stop the service
        val stopIntent = Intent(this, TetherSyncService::class.java).apply {
            action = TetherSyncService.ACTION_STOP
        }
        stopService(stopIntent)
        
        // Set a temporary state
        serviceRunning.value = false
        
        // Wait briefly to ensure the service has time to stop
        lifecycleScope.launch {
            // Show a temporary message to user
            Toast.makeText(
                this@MainActivity,
                "Restarting service...",
                Toast.LENGTH_SHORT
            ).show()
            
            delay(1000) // 1 second delay
            
            // Then start it again
            startTetherSyncService()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TetherSyncApp(
    serviceRunning: Boolean,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onRestartService: () -> Unit,
    sharedSecret: String,
    onUpdateSecret: (String) -> Unit,
    wsPort: Int,
    onUpdatePort: (Int) -> Unit
) {
    val context = LocalContext.current
    var secretText by remember { mutableStateOf(sharedSecret) }
    var portText by remember { mutableStateOf(wsPort.toString()) }
    
    // Collect state from ClientState
    val clientState by ClientState.clientState.collectAsState()
    val connectedClients by ClientState.connectedClients.collectAsState()
    
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Tether Sync") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Service status card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (serviceRunning) 
                        MaterialTheme.colorScheme.primaryContainer 
                    else 
                        MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (serviceRunning) "Service Running" else "Service Stopped",
                        style = MaterialTheme.typography.titleLarge
                    )
                    
                    Spacer(modifier = Modifier.height(16.dp))
                    
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = { if (serviceRunning) onStopService() else onStartService() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (serviceRunning) 
                                    MaterialTheme.colorScheme.errorContainer 
                                else 
                                    MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (serviceRunning) "Stop Service" else "Start Service")
                        }
                        
                        // Add restart button for handling socket issues
                        if (serviceRunning) {
                            Button(
                                onClick = onRestartService,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Restart Service")
                            }
                        }
                    }
                }
            }
            
            // Status when service is running
            if (serviceRunning) {
                StatusCard(clientState, connectedClients)
            }
            
            // Configuration
            Card(
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Text(
                        text = "Configuration",
                        style = MaterialTheme.typography.titleMedium
                    )
                    
                    Spacer(modifier = Modifier.height(16.dp))
                    
                    // Shared Secret
                    OutlinedTextField(
                        value = secretText,
                        onValueChange = { 
                            secretText = it
                            onUpdateSecret(it)
                        },
                        label = { Text("Shared Secret") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    // WebSocket Port
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { 
                            portText = it
                            it.toIntOrNull()?.let { port ->
                                if (port in 1024..65535) {
                                    onUpdatePort(port)
                                }
                            }
                        },
                        label = { Text("WebSocket Port") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    
                    Spacer(modifier = Modifier.height(16.dp))
                    
                    // Emulator Testing Helper
                    Text(
                        text = "Emulator Testing",
                        style = MaterialTheme.typography.titleSmall
                    )
                    
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    Text(
                        text = "If testing in an emulator, use these ADB commands to forward ports:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    
                    Text(
                        text = "adb reverse tcp:5958 tcp:5958\nadb forward tcp:5959 tcp:5959",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                    
                    Text(
                        text = "Try sending a direct HELLO message (choose this if UDP broadcasts aren't working):",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    
                    Button(
                        onClick = {
                            // Manually trigger a broadcast using TCP socket
                            context.startService(Intent(context, TetherSyncService::class.java).apply {
                                action = TetherSyncService.ACTION_FORCE_DISCOVERY
                            })
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    ) {
                        Text("Send Direct Discovery")
                    }
                }
            }
            
            // Info
            Card(
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Text(
                        text = "Information",
                        style = MaterialTheme.typography.titleMedium
                    )
                    
                    Spacer(modifier = Modifier.height(16.dp))
                    
                    Text(
                        text = "This app monitors your phone's status (signal, battery, location) " +
                                "and sends updates to the Tether-Sync Desktop app running on your laptop.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    Text(
                        text = "Make sure your laptop is connected to your phone's hotspot and " +
                                "the desktop app is running.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    
                    if (serviceRunning) {
                        Spacer(modifier = Modifier.height(16.dp))
                        
                        Text(
                            text = "Service is actively monitoring. You can leave this app " +
                                    "and the service will continue running in the background.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun StatusCard(state: ClientStateData, connectedClients: Int) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (state.inService) 
                MaterialTheme.colorScheme.tertiaryContainer 
            else 
                MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = "Status",
                style = MaterialTheme.typography.titleMedium
            )
            
            Spacer(modifier = Modifier.height(8.dp))
            
            // Signal
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Signal:",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "${state.networkStatus} (${state.signalDbm} dBm)",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            
            Spacer(modifier = Modifier.height(4.dp))
            
            // Network Type
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Network:",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = state.networkType,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            
            Spacer(modifier = Modifier.height(4.dp))
            
            // Battery
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Battery:",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "${state.batteryLevel}% ${if (state.isCharging) "(Charging)" else ""}",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            
            Spacer(modifier = Modifier.height(4.dp))
            
            // Connected Clients
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Connected Laptops:",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = connectedClients.toString(),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            
            // Location
            if (state.location != null) {
                Spacer(modifier = Modifier.height(4.dp))
                
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Last Location:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = String.format("%.5f, %.5f", state.location.lat, state.location.lon),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun TetherSyncAppPreview() {
    TetherSyncTheme {
        TetherSyncApp(
            serviceRunning = false,
            onStartService = {},
            onStopService = {},
            onRestartService = {},
            sharedSecret = "your-secret-here",
            onUpdateSecret = {},
            wsPort = 5959,
            onUpdatePort = {}
        )
    }
}