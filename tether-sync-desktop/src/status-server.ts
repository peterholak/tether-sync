import { EventEmitter } from 'events';
import WebSocket from 'ws'; // Only need WebSocket client now
import { isIPv6 } from 'net'; // Import isIPv6 checker

// Define specific types for payload parts
interface BatteryInfo {
    level: number;
    charging: boolean;
}

interface LocationInfo {
    lat: number;
    lon: number;
    acc: number | null;
    timestamp?: string; // Optional ISO 8601 timestamp string
}

interface SignalInfo {
    dbm: number;        // Signal strength in dBm
    status: string;     // e.g., "IN_SERVICE", "OUT_OF_SERVICE", "ROAMING", "SEARCHING", "EMERGENCY_ONLY", "POWER_OFF"
    type: string;       // e.g., "LTE", "HSPA", "EDGE", "GPRS", "5G_NR", "UNKNOWN"
}

// Base interface for all updates
interface BaseUpdate {
    t: number; // Unix timestamp (seconds or milliseconds)
}

// Specific update event types
export interface BatteryUpdate extends BaseUpdate {
    evt: 'BATTERY';
    battery: BatteryInfo;
}

export interface LocationUpdate extends BaseUpdate {
    evt: 'LOC';
    location: LocationInfo;
}

export interface SignalUpdate extends BaseUpdate {
    evt: 'SIGNAL';
    signal: SignalInfo; // Embed the SignalInfo directly or use the interface name
}

// Union type for all possible status updates from the client
export type StatusUpdate = BatteryUpdate | LocationUpdate | SignalUpdate;

// Define a type for communication log entries
interface CommunicationLogEntry {
  timestamp: string;
  direction: 'received' | 'sent';
  data: any;
}

const MAX_MISSED_PINGS = 5;

// Add this helper function near the top of the file
function isWindowClosedError(error: any): boolean {
  return error.message?.includes('Object has been destroyed') || 
         error.message?.includes('WebContents is destroyed') ||
         error.message?.includes('window is closed');
}

export class StatusServer extends EventEmitter {
  // No longer a server, but manages the single client connection
  private activeClientConnection: WebSocket | null = null;
  private activeClientIp: string | null = null;
  private missedPings = 0;
  private connectionAttemptTimer: NodeJS.Timeout | null = null;
  private connectionRetryDelay = 5000; // 5 seconds
  private communicationLog: CommunicationLogEntry[] = [];
  private sessionStartTime: string;

  constructor() {
    super();
    // Initialize session start time
    this.sessionStartTime = new Date().toISOString();
    // No port needed, no server setup
  }

  // Method to initiate connection to the client
  connectToClient(ip: string, port: number): void {
    // Prevent multiple concurrent connection attempts
    if (this.activeClientConnection || this.connectionAttemptTimer) {
      console.log(`[StatusServer] Connection to ${ip}:${port} already active or in progress. Ignoring.`);
      return;
    }

    // Format host correctly for IPv6 addresses
    const host = isIPv6(ip) ? `[${ip}]` : ip;
    const wsUrl = `ws://${host}:${port}`;
    console.log(`[StatusServer] Attempting to connect to client at: ${wsUrl}`);

    // Clear previous timer if any
    if (this.connectionAttemptTimer) {
        clearTimeout(this.connectionAttemptTimer);
        this.connectionAttemptTimer = null;
    }
    
    const ws = new WebSocket(wsUrl);
    this.activeClientIp = ip; // Store IP temporarily for logging

    // Handle successful opening
    ws.on('open', () => {
      console.log(`[StatusServer] Successfully connected to client: ${ip}`);
      this.activeClientConnection = ws;
      this.missedPings = 0;
      this.activeClientIp = ip; // Confirm IP on successful connect
       if (this.connectionAttemptTimer) {
            clearTimeout(this.connectionAttemptTimer);
            this.connectionAttemptTimer = null;
       }
      // Log connection event
      this.logCommunication('sent', { event: 'CONNECTION_ESTABLISHED' });
      // Emit connection event with the ws instance and IP
      this.emit('clientConnected', ws, ip); 
    });

    // Handle messages from the client (Status Updates)
    ws.on('message', (message: Buffer) => {
      try {
        const data = JSON.parse(message.toString());
        // Log the received message
        this.logCommunication('received', data);
        
        if (data.evt) { // Check for our expected event field
          const update = data as StatusUpdate;
          if (this.isValidUpdate(update)) {
            // Emit the validated update for main process
            this.emit('statusUpdate', update);
          } else {
            console.warn(`[StatusServer] Received invalid status update format from ${this.activeClientIp}:`, update);
          }
        } else {
          console.log(`[StatusServer] Received non-status message from ${this.activeClientIp}:`, data);
        }
      } catch (err) {
        console.error(`[StatusServer] Error processing message from ${this.activeClientIp}:`, err);
      }
    });

    // Handle errors during connection or communication
    ws.on('error', (error) => {
      if (isWindowClosedError(error)) {
        // Silently ignore window closed errors
        return;
      }
      console.error(`[StatusServer] WebSocket connection error for ${this.activeClientIp || ip}:`, error.message);
      // Log error event
      this.logCommunication('received', { event: 'CONNECTION_ERROR', error: error.message });
      // Clean up potentially partially opened connection
      if (ws !== this.activeClientConnection) {
          ws.terminate(); // Ensure the failed attempt is closed
      }
      this.handleDisconnection(ip); // Use the IP we tried to connect to
    });

    // Handle connection closing
    ws.on('close', (code, reason) => {
      const reasonStr = reason ? reason.toString() : 'No reason given';
      console.log(`[StatusServer] WebSocket connection closed for ${this.activeClientIp || ip}. Code: ${code}, Reason: ${reasonStr}`);
      // Log close event
      this.logCommunication('received', { event: 'CONNECTION_CLOSED', code, reason: reasonStr });
      this.handleDisconnection(this.activeClientIp || ip); // Use stored IP if available
    });

     // Optional: Timeout for the connection attempt itself
     this.connectionAttemptTimer = setTimeout(() => {
        if (!this.activeClientConnection) {
            console.warn(`[StatusServer] Connection attempt to ${ip}:${port} timed out.`);
            // Log timeout event
            this.logCommunication('received', { event: 'CONNECTION_TIMEOUT' });
            ws.terminate(); // Abort the attempt
            this.handleDisconnection(ip);
        }
        this.connectionAttemptTimer = null;
     }, 10000); // 10 second timeout
  }

  // Central cleanup for disconnection
  private handleDisconnection(disconnectedIp: string | null): void {
      if (this.activeClientConnection) {
          this.activeClientConnection.removeAllListeners();
          // Close might have already happened, terminate ensures cleanup
          this.activeClientConnection.terminate(); 
          this.activeClientConnection = null;
      }
      if (this.connectionAttemptTimer) { // Clear timeout if disconnect happens first
            clearTimeout(this.connectionAttemptTimer);
            this.connectionAttemptTimer = null;
      }
      const ipToEmit = disconnectedIp || this.activeClientIp; // Use the most relevant IP
      if (ipToEmit) { // Only emit if we know who disconnected
        console.log(`[StatusServer] Emitting 'clientDisconnected' for: ${ipToEmit}`);
        this.emit('clientDisconnected', ipToEmit);
      }
      this.activeClientIp = null; // Clear stored IP
  }

  // Stop method now closes the single outgoing connection
  stop(): void {
    console.log('[StatusServer] Stopping client connection management...');
    if (this.connectionAttemptTimer) {
      clearTimeout(this.connectionAttemptTimer);
      this.connectionAttemptTimer = null;
    }
    if (this.activeClientConnection) {
      console.log(`[StatusServer] Closing connection to ${this.activeClientIp}`);
      this.logCommunication('sent', { event: 'CONNECTION_CLOSING', reason: 'StatusServer shutting down' });
      this.activeClientConnection.close(1000, 'StatusServer shutting down'); // Graceful close
      this.handleDisconnection(this.activeClientIp); // Ensure cleanup
    } else {
        this.handleDisconnection(null); // General cleanup just in case
    }
  }

  // Log communication to history
  private logCommunication(direction: 'received' | 'sent', data: any): void {
    this.communicationLog.push({
      timestamp: new Date().toISOString(),
      direction,
      data
    });
  }

  // Export communication log to JSON
  getExportData(): { sessionStartTime: string, exportTime: string, log: CommunicationLogEntry[] } {
    return {
      sessionStartTime: this.sessionStartTime,
      exportTime: new Date().toISOString(),
      log: this.communicationLog
    };
  }

  // Send a command to the connected client
  sendCommand(command: string): boolean {
    if (!this.activeClientConnection) {
      console.log(`[StatusServer] Cannot send command: No active client connection`);
      return false;
    }

    try {
      const commandObject = { cmd: command };
      this.activeClientConnection.send(JSON.stringify(commandObject));
      // Log the sent command
      this.logCommunication('sent', commandObject);
      console.log(`[StatusServer] Command ${command} sent successfully`);
      return true;
    } catch (error) {
      if (isWindowClosedError(error)) {
        // Silently ignore window closed errors
        return false;
      }
      const errorMessage = error instanceof Error ? error.message : String(error);
      console.error(`[StatusServer] Failed to send command: ${errorMessage}`);
      return false;
    }
  }

  /**
   * Check that the phone still responds. A lost Wi-Fi connection can otherwise go unnoticed
   * for minutes, because the socket stays open.
   */
  pingClient(timeoutMs: number = 3000): Promise<boolean> {
    const ws = this.activeClientConnection;
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      return Promise.resolve(false);
    }

    return new Promise(resolve => {
      const finish = (responded: boolean) => {
        clearTimeout(timer);
        ws.off('pong', onPong);
        this.missedPings = responded ? 0 : this.missedPings + 1;
        if (this.missedPings >= MAX_MISSED_PINGS && ws === this.activeClientConnection) {
          // Closing the dead connection lets the phone be discovered again
          console.warn('[StatusServer] Phone stopped responding, closing the connection.');
          this.logCommunication('received', { event: 'CONNECTION_UNRESPONSIVE' });
          this.handleDisconnection(this.activeClientIp);
        }
        resolve(responded);
      };
      const onPong = () => finish(true);
      const timer = setTimeout(() => finish(false), timeoutMs);
      ws.on('pong', onPong);
      ws.ping();
    });
  }

  private isValidUpdate(update: StatusUpdate): boolean {
    // Basic validation
    if (!update.evt || !update.t) {
      return false;
    }

    // Event-specific validation
    switch (update.evt) {
      case 'BATTERY':
        return typeof update.battery?.level === 'number' && 
               typeof update.battery?.charging === 'boolean';
      case 'LOC':
        return typeof update.location?.lat === 'number' && 
               typeof update.location?.lon === 'number' &&
               (update.location?.acc === null || typeof update.location?.acc === 'number') &&
               (update.location.timestamp === undefined || typeof update.location.timestamp === 'string'); // Check timestamp type if present
      case 'SIGNAL':
        return typeof update.signal?.dbm === 'number' &&
               typeof update.signal?.status === 'string' &&
               typeof update.signal?.type === 'string';
      default:
         // This checks if update is potentially one of the known types but doesn't match the evt
         // Helps catch type errors if the union type is wrong.
         const _exhaustiveCheck: never = update;
         return false;
    }
  }
} 