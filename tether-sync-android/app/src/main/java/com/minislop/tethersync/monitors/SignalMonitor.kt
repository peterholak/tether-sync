package com.minislop.tethersync.monitors

import android.content.Context
import android.os.Build
import android.telephony.*
import android.util.Log
import com.minislop.tethersync.model.SignalUpdate
import com.minislop.tethersync.model.SignalInfo
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Monitors cellular signal strength and service state
 */
class SignalMonitor(private val context: Context) {
    private val TAG = "SignalMonitor"
    private val telephonyManager by lazy { context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager }
    
    // Signal updates flow
    private val _signalUpdates = MutableSharedFlow<SignalUpdate>(
        extraBufferCapacity = 10,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val signalUpdates = _signalUpdates.asSharedFlow()
    
    // Last known values for throttling
    private var lastDbm = 0
    private var lastServiceState = "UNKNOWN"
    private var lastNetworkType = "UNKNOWN"
    private var isRegistered = false
    
    // The network type from the status bar, once Android has reported it
    private var displayedNetworkType: String? = null
    
    private val signalThreshold = 10 // Report changes greater than this value (in dBm)
    
    // Use TelephonyCallback for Android 12+ (S+)
    private val telephonyCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        object : TelephonyCallback(), 
                TelephonyCallback.SignalStrengthsListener, 
                TelephonyCallback.ServiceStateListener,
                TelephonyCallback.DisplayInfoListener {
            
            override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                processSignalStrength(signalStrength)
            }
            
            override fun onServiceStateChanged(serviceState: ServiceState) {
                processServiceState(serviceState)
            }
            
            override fun onDisplayInfoChanged(displayInfo: TelephonyDisplayInfo) {
                processDisplayInfo(displayInfo)
            }
        }
    } else null
    
    // Use PhoneStateListener for older Android versions
    private val phoneStateListener = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        object : PhoneStateListener() {
            @Deprecated("Deprecated in Java")
            override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                processSignalStrength(signalStrength)
            }
            
            @Deprecated("Deprecated in Java")
            override fun onServiceStateChanged(serviceState: ServiceState) {
                processServiceState(serviceState)
            }
            
            @Deprecated("Deprecated in Java")
            override fun onDisplayInfoChanged(displayInfo: TelephonyDisplayInfo) {
                processDisplayInfo(displayInfo)
            }
        }
    } else null
    
    /**
     * Start monitoring signal strength and service state
     */
    fun startMonitoring() {
        if (isRegistered) return
        
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                telephonyCallback?.let {
                    telephonyManager.registerTelephonyCallback(
                        context.mainExecutor, 
                        it
                    )
                }
            } else {
                phoneStateListener?.let {
                    @Suppress("DEPRECATION")
                    telephonyManager.listen(
                        it,
                        PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or 
                                PhoneStateListener.LISTEN_SERVICE_STATE or
                                PhoneStateListener.LISTEN_DISPLAY_INFO_CHANGED
                    )
                }
            }
            isRegistered = true
            Log.d(TAG, "Signal monitoring started")
            
            // Initial check
            checkAndSendCurrentSignal()
        } catch (e: Exception) {
            Log.e(TAG, "Error starting signal monitoring", e)
        }
    }
    
    /**
     * Stop monitoring
     */
    fun stopMonitoring() {
        if (!isRegistered) return
        
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                telephonyCallback?.let {
                    telephonyManager.unregisterTelephonyCallback(it)
                }
            } else {
                phoneStateListener?.let {
                    @Suppress("DEPRECATION")
                    telephonyManager.listen(it, PhoneStateListener.LISTEN_NONE)
                }
            }
            isRegistered = false
            displayedNetworkType = null
            Log.d(TAG, "Signal monitoring stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping signal monitoring", e)
        }
    }
    
    /**
     * Force a check of current signal and send update
     */
    fun checkAndSendCurrentSignal() {
        try {
            // Get current signal strength
            val serviceState = telephonyManager.serviceState
            
            // Get current network type
            val networkType = getCurrentNetworkType()
            
            // Get signal strength
            val signalStrength = telephonyManager.signalStrength
            val dbm = getSignalStrengthDbm(signalStrength)
            
            // Determine service state
            val serviceStateString = if (serviceState != null) {
                when (serviceState.state) {
                    ServiceState.STATE_IN_SERVICE -> "IN_SERVICE"
                    ServiceState.STATE_OUT_OF_SERVICE -> "OUT_OF_SERVICE"
                    ServiceState.STATE_EMERGENCY_ONLY -> "EMERGENCY_ONLY"
                    ServiceState.STATE_POWER_OFF -> "POWER_OFF"
                    else -> "UNKNOWN"
                }
            } else "UNKNOWN"
            
            // Send update
            emitSignalUpdate(dbm, serviceStateString, networkType, true)
        } catch (e: Exception) {
            Log.e(TAG, "Error checking current signal", e)
        }
    }
    
    /**
     * Process signal strength callbacks
     */
    private fun processSignalStrength(signalStrength: SignalStrength) {
        val dbm = getSignalStrengthDbm(signalStrength)
        
        // Only emit if the change is significant or it's a major state
        if (Math.abs(dbm - lastDbm) >= signalThreshold || 
            lastServiceState == "OUT_OF_SERVICE" || 
            lastServiceState == "IN_SERVICE") {
            
            emitSignalUpdate(dbm, lastServiceState, lastNetworkType)
        }
    }
    
    /**
     * Process service state callbacks
     */
    private fun processServiceState(serviceState: ServiceState) {
        val stateString = when (serviceState.state) {
            ServiceState.STATE_IN_SERVICE -> "IN_SERVICE"
            ServiceState.STATE_OUT_OF_SERVICE -> "OUT_OF_SERVICE"
            ServiceState.STATE_EMERGENCY_ONLY -> "EMERGENCY_ONLY"
            ServiceState.STATE_POWER_OFF -> "POWER_OFF"
            else -> "UNKNOWN"
        }
        
        // Service state changes are always significant
        if (stateString != lastServiceState) {
            val networkType = getCurrentNetworkType()
            emitSignalUpdate(lastDbm, stateString, networkType)
        }
    }
    
    /**
     * Process network type callbacks, for example when switching between LTE and 5G
     */
    private fun processDisplayInfo(displayInfo: TelephonyDisplayInfo) {
        val networkType = when (displayInfo.overrideNetworkType) {
            // Most 5G networks still use LTE for the main connection, and report that as the type
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED,
            3 /* OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE, only used by Android 11 */ -> "5G_NR"
            else -> getNetworkTypeString(displayInfo.networkType)
        }
        // Unknown while there's no data connection, which doesn't mean that the network changed
        if (networkType == "UNKNOWN") return
        
        displayedNetworkType = networkType
        emitSignalUpdate(lastDbm, lastServiceState, networkType)
    }
    
    private fun getCurrentNetworkType(): String =
        displayedNetworkType ?: getNetworkTypeString(telephonyManager.dataNetworkType)
    
    /**
     * Emit signal update through the flow
     */
    private fun emitSignalUpdate(dbm: Int, state: String, networkType: String, force: Boolean = false) {
        // Check if this is a significant change worth reporting
        if (force || Math.abs(dbm - lastDbm) >= signalThreshold || state != lastServiceState || networkType != lastNetworkType) {
            val update = SignalUpdate(
                signal = SignalInfo(
                    dbm = dbm,
                    status = state,
                    type = networkType
                )
            )
            
            // Save last values
            lastDbm = dbm
            lastServiceState = state
            lastNetworkType = networkType
            
            // Emit update
            _signalUpdates.tryEmit(update)
            
            Log.d(TAG, "Signal update: ${update.signal.dbm} dBm, ${update.signal.status}, ${update.signal.type}")
        }
    }
    
    /**
     * Get network type string
     */
    private fun getNetworkTypeString(networkType: Int): String {
        return when (networkType) {
            TelephonyManager.NETWORK_TYPE_GPRS, 
            TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT,
            TelephonyManager.NETWORK_TYPE_IDEN -> "2G"
            
            TelephonyManager.NETWORK_TYPE_UMTS,
            TelephonyManager.NETWORK_TYPE_EVDO_0,
            TelephonyManager.NETWORK_TYPE_EVDO_A,
            TelephonyManager.NETWORK_TYPE_HSDPA,
            TelephonyManager.NETWORK_TYPE_HSUPA,
            TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_EVDO_B,
            TelephonyManager.NETWORK_TYPE_EHRPD,
            TelephonyManager.NETWORK_TYPE_HSPAP -> "3G"
            
            TelephonyManager.NETWORK_TYPE_LTE,
            19 /* TelephonyManager.NETWORK_TYPE_LTE_CA */ -> "LTE"
            
            TelephonyManager.NETWORK_TYPE_NR -> "5G_NR"
            
            else -> "UNKNOWN"
        }
    }
    
    /**
     * Extract dBm from SignalStrength
     */
    private fun getSignalStrengthDbm(signalStrength: SignalStrength?): Int {
        if (signalStrength == null) return 0
        
        return try {
            // Try to use the primary cell signal first
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Check for LTE signal
                val lteCellSignals = signalStrength.getCellSignalStrengths(CellSignalStrengthLte::class.java)
                if (!lteCellSignals.isNullOrEmpty()) {
                    return lteCellSignals[0].dbm
                }
                
                // Check for 5G NR signal
                val nrCellSignals = signalStrength.getCellSignalStrengths(CellSignalStrengthNr::class.java)
                if (!nrCellSignals.isNullOrEmpty()) {
                    return nrCellSignals[0].dbm
                }
                
                // Check for WCDMA signal
                val wcdmaCellSignals = signalStrength.getCellSignalStrengths(CellSignalStrengthWcdma::class.java)
                if (!wcdmaCellSignals.isNullOrEmpty()) {
                    return wcdmaCellSignals[0].dbm
                }
                
                // Check for GSM signal
                val gsmCellSignals = signalStrength.getCellSignalStrengths(CellSignalStrengthGsm::class.java)
                if (!gsmCellSignals.isNullOrEmpty()) {
                    return gsmCellSignals[0].dbm
                }
            }
            
            // Fallback to the legacy API using getLevel() which is more widely available
            @Suppress("DEPRECATION")
            return -113 + (signalStrength.level * 2) // Approximate dBm from level (0-4)
        } catch (e: Exception) {
            Log.e(TAG, "Error getting signal strength", e)
            -999 // Unknown signal
        }
    }
}