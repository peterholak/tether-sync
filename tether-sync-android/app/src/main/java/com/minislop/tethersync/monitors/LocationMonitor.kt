package com.minislop.tethersync.monitors

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Looper
import android.util.Log
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.minislop.tethersync.model.LocationInfo
import com.minislop.tethersync.model.LocationUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume

/**
 * Monitors location and provides updates on demand or during signal state changes
 */
class LocationMonitor(private val context: Context) {
    private val TAG = "LocationMonitor"
    
    companion object {
        private const val TRACKING_INTERVAL_MS = 5000L
    }
    
    // Location updates flow
    private val _locationUpdates = MutableSharedFlow<LocationUpdate>(
        extraBufferCapacity = 10,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val locationUpdates = _locationUpdates.asSharedFlow()
    
    private val fusedLocationClient: FusedLocationProviderClient by lazy {
        LocationServices.getFusedLocationProviderClient(context)
    }
    
    // Whether active tracking is running (normally it's not - we use one-shot requests)
    var isActiveTracking = false
        private set
    
    // Location callback for continuous updates (used while the laptop is recording)
    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(locationResult: LocationResult) {
            locationResult.lastLocation?.let { location ->
                processLocation(location)
            }
        }
    }
    
    /**
     * Get a one-shot high-accuracy location - this is the main method used when a signal state changes
     * or when explicitly requested by the laptop
     */
    @SuppressLint("MissingPermission")
    suspend fun getHighAccuracyLocation(timeout: Long = 15000): LocationUpdate = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "Requesting high-accuracy location")
            
            // Create a high-accuracy location request
            val locationRequest = LocationRequest.Builder(timeout)
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setMaxUpdates(1) // Just need one update
                .build()
            
            // Get a single location update
            // Give up after the timeout, because there may be no fix at all (e.g. in a tunnel)
            val location = withTimeoutOrNull(timeout) {
                suspendCancellableCoroutine<Location?> { continuation ->
                    val oneShotCallback = object : LocationCallback() {
                        override fun onLocationResult(result: LocationResult) {
                            // We have a result, remove the callback
                            fusedLocationClient.removeLocationUpdates(this)
                            
                            if (continuation.isActive) {
                                continuation.resume(result.locations.firstOrNull())
                            }
                        }
                    }
                    
                    // If the coroutine is cancelled, remove the location updates
                    continuation.invokeOnCancellation {
                        fusedLocationClient.removeLocationUpdates(oneShotCallback)
                    }
                    
                    fusedLocationClient.requestLocationUpdates(
                        locationRequest,
                        oneShotCallback,
                        Looper.getMainLooper()
                    )
                }
            }
            
            // Process and return the location
            if (location != null) {
                val update = createLocationUpdate(location)
                _locationUpdates.emit(update)
                return@withContext update
            } else {
                // Fallback to last known location if no high-accuracy fix
                return@withContext getLastLocation()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting high-accuracy location", e)
            getLastLocation() // Fallback
        }
    }
    
    /**
     * Get the last known location (low-power fallback)
     */
    @SuppressLint("MissingPermission")
    suspend fun getLastLocation(): LocationUpdate = withContext(Dispatchers.IO) {
        try {
            val location = fusedLocationClient.lastLocation.await()
            
            if (location != null) {
                val update = createLocationUpdate(location)
                _locationUpdates.emit(update)
                return@withContext update
            } else {
                // No location available
                Log.d(TAG, "No last known location available")
                return@withContext createNullLocationUpdate()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting last location", e)
            return@withContext createNullLocationUpdate()
        }
    }
    
    /**
     * Get the last known location only if it's recent (within maxAgeMs)
     * This is a battery-efficient way to piggyback on location requests from other apps
     * Returns null if no recent location is available
     */
    @SuppressLint("MissingPermission")
    suspend fun getRecentLocationIfAvailable(maxAgeMs: Long = 5 * 60 * 1000): LocationUpdate? = withContext(Dispatchers.IO) {
        try {
            val location = fusedLocationClient.lastLocation.await()
            
            if (location != null) {
                val locationAge = System.currentTimeMillis() - location.time
                
                if (locationAge <= maxAgeMs) {
                    // Location is recent enough, use it
                    val update = createLocationUpdate(location)
                    _locationUpdates.emit(update)
                    Log.d(TAG, "Using recent location (${locationAge/1000}s old)")
                    return@withContext update
                } else {
                    // Location is too old
                    Log.d(TAG, "Last location is too old (${locationAge/1000}s old)")
                    return@withContext null
                }
            } else {
                // No location available
                Log.d(TAG, "No last location available")
                return@withContext null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting last location", e)
            return@withContext null
        }
    }
    
    /**
     * Start continuous location tracking. Uses more battery, so it only runs while the laptop
     * is recording connection quality.
     */
    @SuppressLint("MissingPermission")
    fun startContinuousTracking() {
        if (isActiveTracking) return
        
        try {
            val locationRequest = LocationRequest.Builder(TRACKING_INTERVAL_MS)
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .build()
            
            fusedLocationClient.requestLocationUpdates(
                locationRequest,
                locationCallback,
                Looper.getMainLooper()
            )
            
            isActiveTracking = true
            Log.d(TAG, "Continuous location tracking started")
        } catch (e: Exception) {
            Log.e(TAG, "Error starting location tracking", e)
        }
    }
    
    /**
     * Stop continuous location tracking
     */
    fun stopContinuousTracking() {
        if (!isActiveTracking) return
        
        try {
            fusedLocationClient.removeLocationUpdates(locationCallback)
            isActiveTracking = false
            Log.d(TAG, "Continuous location tracking stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping location tracking", e)
        }
    }
    
    /**
     * Process a location update
     */
    private fun processLocation(location: Location) {
        try {
            val update = createLocationUpdate(location)
            _locationUpdates.tryEmit(update)
            
            Log.d(TAG, "Location update: ${location.latitude}, ${location.longitude}, accuracy=${location.accuracy}m")
        } catch (e: Exception) {
            Log.e(TAG, "Error processing location update", e)
        }
    }
    
    /**
     * Create a location update object from a Location
     */
    private fun createLocationUpdate(location: Location): LocationUpdate {
        val timestamp = if (location.time > 0) {
            Instant.ofEpochMilli(location.time)
                .atOffset(ZoneOffset.UTC)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        } else null
        
        val locationInfo = LocationInfo(
            lat = location.latitude,
            lon = location.longitude,
            acc = location.accuracy.toDouble(),
            timestamp = timestamp
        )
        
        return LocationUpdate(
            location = locationInfo
        )
    }
    
    /**
     * Create a null location update (for fallback when location not available)
     */
    private fun createNullLocationUpdate(): LocationUpdate {
        val locationInfo = LocationInfo(
            lat = 0.0,
            lon = 0.0,
            acc = null,
            timestamp = null
        )
        
        return LocationUpdate(
            location = locationInfo
        )
    }
}

/**
 * Extension to handle Task<T> from Fused Location Provider as a suspend function
 */
private suspend fun <T> com.google.android.gms.tasks.Task<T>.await(): T? = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { result ->
        continuation.resume(result)
    }
    addOnFailureListener { exception ->
        Log.e("LocationMonitor", "Task failed", exception)
        continuation.resume(null)
    }
    addOnCanceledListener {
        continuation.resume(null)
    }
}