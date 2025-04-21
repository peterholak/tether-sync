package com.minislop.tethersync.model

/**
 * Data classes for status updates that will be sent to the laptop
 */

sealed class BaseUpdate {
    abstract val evt: String
    abstract val t: Long // Timestamp in Unix seconds
}

data class BatteryUpdate(
    override val evt: String = "BATTERY",
    override val t: Long = System.currentTimeMillis() / 1000,
    val battery: BatteryInfo
) : BaseUpdate()

data class LocationUpdate(
    override val evt: String = "LOC",
    override val t: Long = System.currentTimeMillis() / 1000,
    val location: LocationInfo
) : BaseUpdate()

data class SignalUpdate(
    override val evt: String = "SIGNAL",
    override val t: Long = System.currentTimeMillis() / 1000,
    val signal: SignalInfo
) : BaseUpdate()

data class SignalInfo(
    val dbm: Int,
    val status: String,
    val type: String
)

data class BatteryInfo(
    val level: Int,
    val charging: Boolean
)

data class LocationInfo(
    val lat: Double,
    val lon: Double,
    val acc: Double?,
    val timestamp: String? = null // Optional ISO 8601 timestamp
)