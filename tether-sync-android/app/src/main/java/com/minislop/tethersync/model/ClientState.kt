package com.minislop.tethersync.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Singleton to track current client state
 */
object ClientState {
    private val _clientState = MutableStateFlow(ClientStateData())
    val clientState: StateFlow<ClientStateData> = _clientState.asStateFlow()
    
    // WebSocket connection state
    private val _connectedClients = MutableStateFlow(0)
    val connectedClients: StateFlow<Int> = _connectedClients.asStateFlow()
    
    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()
    
    // Whether the laptop is recording connection quality
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()
    
    fun updateServiceRunning(running: Boolean) {
        _serviceRunning.value = running
        if (!running) {
            _connectedClients.value = 0
            _recording.value = false
        }
    }
    
    fun updateRecording(recording: Boolean) {
        _recording.value = recording
    }
    
    /**
     * Update battery status
     */
    fun updateBattery(level: Int, charging: Boolean) {
        _clientState.update { currentState ->
            currentState.copy(
                batteryLevel = level,
                isCharging = charging
            )
        }
    }
    
    /**
     * Update signal status
     */
    fun updateSignal(dbm: Int, status: String, type: String) {
        _clientState.update { currentState ->
            currentState.copy(
                signalDbm = dbm,
                networkStatus = status,
                networkType = type,
                inService = status == "IN_SERVICE"
            )
        }
    }
    
    /**
     * Update location
     */
    fun updateLocation(lat: Double, lon: Double, acc: Double?) {
        _clientState.update { currentState ->
            currentState.copy(
                location = LocationInfo(
                    lat = lat,
                    lon = lon,
                    acc = acc,
                    timestamp = null
                )
            )
        }
    }
    
    /**
     * Update connected clients count
     */
    fun updateConnectedClients(count: Int) {
        _connectedClients.value = count
    }
}

/**
 * Data class representing the current client state
 */
data class ClientStateData(
    val inService: Boolean = false,
    val signalDbm: Int = 0,
    val networkStatus: String = "UNKNOWN",
    val networkType: String = "UNKNOWN",
    val batteryLevel: Int? = null,
    val isCharging: Boolean = false,
    val location: LocationInfo? = null
)