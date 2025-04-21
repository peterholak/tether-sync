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
     * Determine the correct subnet broadcast address by scanning all network interfaces.
     */
    private fun getBroadcastAddress(): InetAddress? {
        NetworkInterface.getNetworkInterfaces().toList().forEach { networkInterface ->
            networkInterface.interfaceAddresses.forEach { interfaceAddress ->
                interfaceAddress.broadcast?.let { return it }
            }
        }
        return null
    }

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

            // Create and send the broadcast packet
            val broadcastAddress = getBroadcastAddress() ?: InetAddress.getByName("255.255.255.255")
            val packet = DatagramPacket(
                messageBytes,
                messageBytes.size,
                broadcastAddress,
                BROADCAST_PORT
            )
            socket.send(packet)
            
            Log.d(TAG, "Broadcast HELLO message sent to ${broadcastAddress.hostAddress}:$BROADCAST_PORT (port=$wsPort)")
            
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