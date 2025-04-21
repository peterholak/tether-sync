import { app, BrowserWindow, ipcMain } from 'electron';
import path from 'path';
import { DiscoveryServer } from './discovery-server';
import { StatusServer, StatusUpdate } from './status-server';
import WebSocket from 'ws';

// Constants
const DISCOVERY_PORT = 5958;
const STATUS_PORT = 5959;
const SECRET = 'your-secret-here'; // In production, this should be securely stored

let mainWindow: BrowserWindow | null = null;
let discoveryServer: DiscoveryServer;
let statusServer: StatusServer;

function createWindow(): void {
  mainWindow = new BrowserWindow({
    width: 800,
    height: 600,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      nodeIntegration: false,
      contextIsolation: true
    }
  });

  mainWindow.loadFile(path.join(__dirname, 'index.html'));
}

function handleClientConnection(clientWs: WebSocket, clientIp: string) {
    console.log(`[Main] Handling established connection to client: ${clientIp}`);

    // Notify renderer about connection
    mainWindow?.webContents.send('client-connected', { ip: clientIp });

    // Message handling is now done inside StatusServer, 
    // but we could add more handlers here if needed.
    // We rely on statusServer emitting 'statusUpdate'

    // Close and Error handling are also managed by StatusServer,
    // which emits 'clientDisconnected'. We listen for that event.
}

app.whenReady().then(() => {
  // Start discovery server, passing all required arguments
  discoveryServer = new DiscoveryServer(DISCOVERY_PORT, STATUS_PORT, SECRET);
  discoveryServer.on('clientDiscovered', (client: { ip: string; port: number }) => {
    console.log(`[Main] Discovered client via UDP: ${client.ip}:${client.port}`);
    // Initiate connection using StatusServer
    statusServer?.connectToClient(client.ip, client.port);
  });
  discoveryServer.start();

  // Instantiate StatusServer (doesn't need port)
  statusServer = new StatusServer();
  
  // Listen for events FROM StatusServer regarding the connection lifecycle
  statusServer.on('clientConnected', (clientWs: WebSocket, clientIp: string) => {
    console.log(`[Main] StatusServer confirmed connection to: ${clientIp}`);
    handleClientConnection(clientWs, clientIp); // Pass WS and IP to handler (though handler might not need WS now)
  });

  statusServer.on('statusUpdate', (update: StatusUpdate) => {
    // StatusServer validated the update, just forward it
    console.log('[Main] Forwarding status update to renderer:', update.evt);
    mainWindow?.webContents.send('status-update', update);
  });
  
  statusServer.on('clientDisconnected', (clientIp: string) => {
    console.log(`[Main] StatusServer reported disconnection for: ${clientIp}`);
    mainWindow?.webContents.send('client-disconnected', { ip: clientIp });
  });

  statusServer.on('error', (error) => {
    // This might capture connection errors from StatusServer now
    console.error("[Main] StatusServer Error event:", error);
  });

  createWindow();

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) {
      createWindow();
    }
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') {
    discoveryServer?.stop();
    statusServer?.stop(); // Call stop on the refactored StatusServer
    app.quit();
  }
}); 