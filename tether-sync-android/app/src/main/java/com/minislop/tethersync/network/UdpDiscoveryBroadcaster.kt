package com.minislop.tethersync.network

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.InetSocketAddress
import java.net.SocketException

/**
 * Broadcasts UDP discovery messages to help the laptop find the phone
 */
class UdpDiscoveryBroadcaster {
    companion object {
        private const val TAG = "UdpDiscoveryBroadcaster"
    }
    private val BUFFER_SIZE = 1024
    private val BROADCAST_PORT = 5958 // Default discovery port

    /**
     * The broadcast addresses of all connected networks. The phone can be on another Wi-Fi network
     * while its hotspot is on, and there's no reliable way to tell which of them is the hotspot.
     */
    private fun getBroadcastAddresses(): List<InetAddress> =
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp }
            .flatMap { it.interfaceAddresses }
            .mapNotNull { it.broadcast }
            .distinct()
            .ifEmpty { listOf(InetAddress.getByName("255.255.255.255")) }

    /**
     * Broadcast a discovery message with the WebSocket port and shared secret
     */
    suspend fun broadcastHello(wsPort: Int, secret: String) = withContext(Dispatchers.IO) {
        var socket: DatagramSocket? = null
        try {
            // Create the broadcast message
            val message = "HELLO port=$wsPort secret=$secret"
            val messageBytes = message.toByteArray()

            // Create a socket and set it to broadcast
            socket = DatagramSocket(null)
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(0))
            socket.broadcast = true

            for (address in getBroadcastAddresses()) {
                try {
                    socket.send(DatagramPacket(messageBytes, messageBytes.size, address, BROADCAST_PORT))
                    Log.d(TAG, "Broadcast HELLO message sent to ${address.hostAddress}:$BROADCAST_PORT (port=$wsPort)")
                } catch (e: IOException) {
                    // The other networks may still work
                    Log.w(TAG, "Could not broadcast to ${address.hostAddress}", e)
                }
            }
            
            // Wait briefly for potential responses (not necessary, but could be useful)
            val receiveBuffer = ByteArray(BUFFER_SIZE)
            val receivePacket = DatagramPacket(receiveBuffer, receiveBuffer.size)
            
            try {
                // Set a short timeout to not block too long
                socket.soTimeout = 1000 
                socket.receive(receivePacket)
                
                val response = String(
                    receivePacket.data,
                    receivePacket.offset,
                    receivePacket.length
                )
                val responseAddress = receivePacket.address.hostAddress
                
                Log.d(TAG, "Received response from $responseAddress: $response")
                // Could process ACK response here if needed
            } catch (e: IOException) {
                // Timeout is expected in most cases
                Log.d(TAG, "No response received (expected)")
            }
        } catch (e: SocketException) {
            Log.e(TAG, "Socket error during broadcast", e)
        } catch (e: IOException) {
            Log.e(TAG, "IO error during broadcast", e)
        } catch (e: Exception) {
            Log.e(TAG, "Error sending broadcast", e)
        } finally {
            socket?.close()
        }
    }
}