import dgram from 'dgram';
import WebSocket, { WebSocketServer } from 'ws';
import { StatusUpdate } from './types';

export class TestClient {
  private clientWsPort: number = 5959;
  private discoveryPort: number = 5958;
  private serverTargetIp: string = '127.0.0.1';
  private secret: string = 'your-secret-here';
  private discoverySocket: dgram.Socket;
  private wss: WebSocketServer | null = null;
  private activeWsConnection: WebSocket | null = null;
  private discoveryTimer: NodeJS.Timeout | null = null;
  private _isConnected: boolean = false;
  private reconnectTimer: NodeJS.Timeout | null = null;

  get isConnected(): boolean {
    return this._isConnected && this.activeWsConnection?.readyState === WebSocket.OPEN;
  }

  constructor() {
    this.discoverySocket = dgram.createSocket('udp4');
    this.setupDiscoverySocket();
    this.startWebSocketServer();
    this.startDiscovery();
  }

  private startWebSocketServer(): void {
    if (this.wss) {
      console.log('[TestClient] WebSocket server already running.');
      return;
    }
    try {
      this.wss = new WebSocketServer({ port: this.clientWsPort });
      console.log(`[TestClient] WebSocket server listening on port ${this.clientWsPort}`);

      this.wss.on('connection', (ws: WebSocket, req: any) => {
        if (this.activeWsConnection && this.activeWsConnection.readyState === WebSocket.OPEN) {
          console.log('[TestClient] Existing connection active, closing new connection attempt.');
          ws.close();
          return;
        }
        const clientIp = req.socket.remoteAddress;
        console.log(`[TestClient] Desktop app connected from ${clientIp}`);

        this.activeWsConnection = ws;
        this._isConnected = true;
        this.stopDiscovery();
        if (this.reconnectTimer) {
          clearTimeout(this.reconnectTimer);
          this.reconnectTimer = null;
        }

        ws.on('message', (data: WebSocket.RawData) => {
          try {
            const message = JSON.parse(data.toString());
            console.log('[TestClient] Received message from server:', message);
            if (message.cmd === 'LOCATE') {
              console.log('[TestClient] Server requested location update');
            }
          } catch (e) {
            console.error('[TestClient] Error processing server message:', e);
          }
        });

        ws.on('error', (error: Error) => {
          console.error(`[TestClient] WebSocket error from ${clientIp}:`, error);
          this.handleDisconnection();
        });

        ws.on('close', () => {
          console.log(`[TestClient] WebSocket connection closed by ${clientIp}`);
          this.handleDisconnection();
        });
      });

      this.wss.on('error', (error: Error) => {
        console.error('[TestClient] WebSocket Server error:', error);
        this.handleDisconnection();
      });

    } catch (error) {
      console.error('[TestClient] Failed to start WebSocket server:', error);
    }
  }

  private stopWebSocketServer(): void {
    if (this.wss) {
      console.log('[TestClient] Closing WebSocket server...');
      this.wss.close((err) => {
        if (err) console.error("[TestClient] Error closing WSS:", err);
        else console.log("[TestClient] WebSocket server closed.");
      });
      this.wss = null;
    }
    if (this.activeWsConnection) {
      this.activeWsConnection.terminate();
      this.activeWsConnection = null;
    }
  }

  public startDiscovery(): void {
    if (this.isConnected) {
      console.log('[TestClient] Already connected, skipping discovery.');
      return;
    }
    if (this.discoveryTimer) {
      console.log('[TestClient] Discovery already running.');
      return;
    }
    console.log('[TestClient] Starting discovery broadcast...');
    this.sendDiscovery();
    this.discoveryTimer = setInterval(() => this.sendDiscovery(), 5000);
  }

  public setSecret(newSecret: string): void {
    this.secret = newSecret;
    this.handleDisconnection();
  }

  private stopDiscovery(): void {
    if (this.discoveryTimer) {
      console.log('[TestClient] Stopping discovery broadcast.');
      clearInterval(this.discoveryTimer);
      this.discoveryTimer = null;
    }
  }

  private sendDiscovery(): void {
    if (this.isConnected) {
      this.stopDiscovery();
      return;
    }
    
    const targetIp = this.serverTargetIp;
    
    const message = `HELLO port=${this.clientWsPort} secret=${this.secret}`;
    
    this.discoverySocket.send(message, this.discoveryPort, targetIp, (err) => {
      if (err) {
          console.error(`[TestClient] Failed to send discovery to ${targetIp}:`, err);
      }
    });
  }

  private setupDiscoverySocket(): void {
    this.discoverySocket.on('error', (err) => {
      console.error('[TestClient] Discovery socket error:', err);
      this.discoverySocket.close();
    });

    this.discoverySocket.bind(() => {
        console.log('[TestClient] Discovery socket bound for sending to localhost.');
    });
  }

  private handleDisconnection(): void {
    if (!this._isConnected && !this.activeWsConnection) {
      return;
    }
    console.log('[TestClient] Handling disconnection...');
    this._isConnected = false;

    if (this.activeWsConnection) {
      this.activeWsConnection.removeAllListeners();
      this.activeWsConnection.terminate();
      this.activeWsConnection = null;
    }

    this.stopDiscovery();

    this.stopWebSocketServer();
    this.startWebSocketServer();

    if (!this.reconnectTimer) {
      console.log('[TestClient] Scheduling discovery restart in 5 seconds');
      this.reconnectTimer = setTimeout(() => {
        this.reconnectTimer = null;
        this.startDiscovery();
      }, 5000);
    }
  }

  async sendStatusUpdate(update: StatusUpdate): Promise<void> {
    if (!this.isConnected || !this.activeWsConnection) {
      console.warn('[TestClient] Cannot send status update - WebSocket not connected/ready.');
      return;
    }

    try {
      const updatedStatus = {
        ...update,
        t: update.t || Math.floor(Date.now() / 1000)
      };

      this.activeWsConnection.send(JSON.stringify(updatedStatus));
    } catch (error) {
      console.error('[TestClient] Failed to send status update:', error);
      this.handleDisconnection();
    }
  }

  close(): void {
    console.log('[TestClient] Closing test client...');
    this.stopDiscovery();

    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }

    this.stopWebSocketServer();

    this.discoverySocket.close();
    this._isConnected = false;
    console.log('[TestClient] Test client closed.');
  }
} 