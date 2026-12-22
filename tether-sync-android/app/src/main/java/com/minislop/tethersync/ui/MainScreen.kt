package com.minislop.tethersync.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.minislop.tethersync.model.ClientStateData
import com.minislop.tethersync.ui.theme.TetherSyncTheme
import java.util.Locale

data class MainScreenState(
    val serviceRunning: Boolean = false,
    val laptopConnected: Boolean = false,
    val recording: Boolean = false,
    val phone: ClientStateData = ClientStateData(),
    val permissionsDenied: Boolean = false,
    val batteryRestricted: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    state: MainScreenState,
    initialSecret: String,
    initialPort: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onAllowBackgroundUse: () -> Unit,
    onUpdateSecret: (String) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onSendDirectDiscovery: () -> Unit
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("Tether Sync") }) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            ConnectionCard(state, onStart, onStop, onOpenHotspotSettings)
            
            if (state.permissionsDenied) {
                NoticeCard(
                    text = "Tether Sync needs access to your precise location and phone status. " +
                            "Allow both under Permissions to start.",
                    buttonText = "Open settings",
                    onClick = onOpenAppSettings
                )
            }
            if (state.serviceRunning && state.batteryRestricted) {
                NoticeCard(
                    text = "Android may pause Tether Sync while the screen is off.",
                    buttonText = "Allow background use",
                    onClick = onAllowBackgroundUse
                )
            }
            
            if (state.serviceRunning) PhoneCard(state.phone)
            
            AdvancedCard(
                serviceRunning = state.serviceRunning,
                initialSecret = initialSecret,
                initialPort = initialPort,
                onRestart = onRestart,
                onUpdateSecret = onUpdateSecret,
                onUpdatePort = onUpdatePort,
                onSendDirectDiscovery = onSendDirectDiscovery
            )
        }
    }
}

@Composable
private fun ConnectionCard(
    state: MainScreenState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenHotspotSettings: () -> Unit
) {
    val (title, description) = when {
        !state.serviceRunning ->
            "Off" to "Start to share this phone's signal, battery and location with your laptop."
        !state.laptopConnected ->
            "Waiting for laptop" to "Turn on the hotspot, connect the laptop to it, and open Tether Sync there."
        state.recording ->
            "Recording connection" to "Your laptop is recording. The phone sends its location every few seconds."
        else ->
            "Connected to laptop" to "You can leave the app or turn off the screen."
    }
    
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = if (state.laptopConnected) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        } else {
            CardDefaults.cardColors()
        }
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(description, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(4.dp))
            if (state.serviceRunning) {
                if (!state.laptopConnected) {
                    Button(onClick = onOpenHotspotSettings, modifier = Modifier.fillMaxWidth()) {
                        Text("Hotspot settings")
                    }
                }
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop")
                }
            } else {
                Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) {
                    Text("Start")
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(text: String, buttonText: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    ) {
        Column(modifier = Modifier.padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onClick, modifier = Modifier.align(Alignment.End)) {
                Text(buttonText, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
        }
    }
}

@Composable
private fun PhoneCard(phone: ClientStateData) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("This phone", style = MaterialTheme.typography.titleMedium)
            StatusRow("Signal", signalText(phone))
            StatusRow("Battery", phone.batteryLevel?.let { if (phone.isCharging) "$it%, charging" else "$it%" } ?: "Unknown")
            StatusRow(
                "Last location",
                phone.location?.let { String.format(Locale.US, "%.4f, %.4f", it.lat, it.lon) } ?: "Not known yet"
            )
        }
    }
}

private fun signalText(phone: ClientStateData): String = when (phone.networkStatus) {
    "IN_SERVICE" -> listOfNotNull(
        when (phone.networkType) {
            "5G_NR" -> "5G"
            "UNKNOWN" -> null
            else -> phone.networkType
        },
        // Other values mean that the strength couldn't be read
        if (phone.signalDbm in -199..-1) "${phone.signalDbm} dBm" else null
    ).joinToString(", ").ifEmpty { "Connected" }
    "OUT_OF_SERVICE" -> "No signal"
    "EMERGENCY_ONLY" -> "Emergency calls only"
    "POWER_OFF" -> "Mobile network is off"
    else -> "Unknown"
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AdvancedCard(
    serviceRunning: Boolean,
    initialSecret: String,
    initialPort: Int,
    onRestart: () -> Unit,
    onUpdateSecret: (String) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onSendDirectDiscovery: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var secretText by remember { mutableStateOf(initialSecret) }
    var portText by remember { mutableStateOf(initialPort.toString()) }
    val port = portText.toIntOrNull()?.takeIf { it in 1024..65535 }
    
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = if (expanded) "Collapse" else "Expand") { expanded = !expanded }
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Advanced", style = MaterialTheme.typography.titleMedium)
            Icon(
                if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = secretText,
                    onValueChange = {
                        secretText = it
                        onUpdateSecret(it)
                    },
                    label = { Text("Shared secret") },
                    supportingText = { Text("Must match the one built into the desktop app") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = {
                        portText = it
                        it.toIntOrNull()?.takeIf { port -> port in 1024..65535 }?.let(onUpdatePort)
                    },
                    label = { Text("Port") },
                    supportingText = { Text(if (port == null) "Enter 1024 to 65535" else "Restart to apply a change") },
                    isError = port == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (serviceRunning) {
                    OutlinedButton(onClick = onRestart, modifier = Modifier.fillMaxWidth()) {
                        Text("Restart")
                    }
                    OutlinedButton(onClick = onSendDirectDiscovery, modifier = Modifier.fillMaxWidth()) {
                        Text("Connect from emulator")
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun MainScreenPreview() {
    TetherSyncTheme {
        MainScreen(
            state = MainScreenState(
                serviceRunning = true,
                laptopConnected = true,
                phone = ClientStateData(
                    signalDbm = -98,
                    networkStatus = "IN_SERVICE",
                    networkType = "LTE",
                    batteryLevel = 73
                )
            ),
            initialSecret = "your-secret-here",
            initialPort = 5959,
            onStart = {}, onStop = {}, onRestart = {},
            onOpenHotspotSettings = {}, onOpenAppSettings = {}, onAllowBackgroundUse = {},
            onUpdateSecret = {}, onUpdatePort = {}, onSendDirectDiscovery = {}
        )
    }
}
