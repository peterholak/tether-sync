package com.minislop.tethersync.network

import android.util.Log
import com.google.gson.Gson
import com.minislop.tethersync.model.BaseUpdate
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.util.Collections

/**
 * WebSocket server for handling connections from the laptop
 */
class TetherSyncWebSocketServer(port: Int) : WebSocketServer(InetSocketAddress(port)) {
    init {
        // Enable address/port reuse to prevent "Address already in use" errors
        isReuseAddr = true
        
        // Set a connection timeout
        connectionLostTimeout = 30 // seconds
    }
    companion object {
        private const val TAG = "TetherSyncWebSocketServer"
    }
    private val gson = Gson()
    private val connectedClients = Collections.synchronizedSet(HashSet<WebSocket>())
    
    // Commands flow for reacting to commands from the laptop
    private val _commandsFlow = MutableSharedFlow<String>(
        extraBufferCapacity = 10,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val commandsFlow = _commandsFlow.asSharedFlow()
    
    override fun onStart() {
        Log.d(TAG, "WebSocket server started on port ${address.port}")
    }

    override fun onOpen(conn: WebSocket?, handshake: ClientHandshake?) {
        conn?.let {
            val remoteAddress = it.remoteSocketAddress.address.hostAddress
            Log.d(TAG, "New connection from $remoteAddress")
            connectedClients.add(it)
            
            // Emit connection event so service can send initial state
            _commandsFlow.tryEmit("CONNECTION_ESTABLISHED")
        }
    }

    override fun onClose(conn: WebSocket?, code: Int, reason: String?, remote: Boolean) {
        conn?.let {
            Log.d(TAG, "Connection closed: $reason (code: $code, remote: $remote)")
            connectedClients.remove(it)
            _commandsFlow.tryEmit("CONNECTION_CLOSED")
        }
    }

    override fun onMessage(conn: WebSocket?, message: String?) {
        message?.let {
            Log.d(TAG, "Received message: $it")
            try {
                // Check if it's a command from the laptop
                if (it.contains("\"cmd\":")) {
                    _commandsFlow.tryEmit(it)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error processing message", e)
            }
        }
    }

    override fun onError(conn: WebSocket?, ex: Exception?) {
        val remoteAddress = conn?.remoteSocketAddress?.address?.hostAddress ?: "unknown"
        if (ex != null) {
            Log.e(TAG, "WebSocket error for $remoteAddress: ${ex.message}", ex)
            
            // Check for common socket errors
            if (ex.message?.contains("Address already in use") == true) {
                Log.e(TAG, "Port already in use error. This typically happens when the server " +
                        "wasn't properly shut down or is already running.")
            }
        } else {
            Log.e(TAG, "WebSocket error occurred with null exception")
        }
        
        // Close the connection if it's still open
        conn?.close()
    }
    
    /**
     * Send an update to all connected clients
     */
    fun sendUpdate(update: BaseUpdate) {
        val json = gson.toJson(update)
        Log.d(TAG, "Sending update: $json")
        
        val clientsCopy = HashSet(connectedClients)
        for (client in clientsCopy) {
            try {
                if (client.isOpen) {
                    client.send(json)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error sending update to client", e)
            }
        }
    }
    
    /**
     * Check if any clients are connected
     */
    fun hasConnectedClients(): Boolean {
        return connectedClients.isNotEmpty()
    }
    
    /**
     * Get number of connected clients
     */
    fun getConnectedClientCount(): Int {
        return connectedClients.size
    }
}