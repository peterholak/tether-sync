import { app, BrowserWindow, ipcMain, shell, dialog, powerSaveBlocker, session } from 'electron';
import path from 'path';
import { DiscoveryServer } from './discovery-server';
import { StatusServer, StatusUpdate, BatteryUpdate, LocationUpdate, SignalUpdate } from './status-server';
import { Recorder, RecorderState } from './recorder';
import WebSocket from 'ws';
import fs from 'fs';

// Constants
const DISCOVERY_PORT = 5958;
const SECRET = 'your-secret-here'; // In production, this should be securely stored

let mainWindow: BrowserWindow | null = null;
let mapWindow: BrowserWindow | null = null;
let discoveryServer: DiscoveryServer;
let statusServer: StatusServer;
let recorder: Recorder;
let powerSaveBlockerId: number | null = null;

// --- State Tracking --- 
let isClientConnected: boolean = false;
let connectedClientIp: string | null = null;
// Store the last known state for EACH type
let lastBatteryUpdate: BatteryUpdate | null = null;
let lastLocationUpdate: LocationUpdate | null = null;
let lastSignalUpdate: SignalUpdate | null = null;

function safeSendToWindow(channel: string, data: any): void {
  if (!mainWindow || mainWindow.isDestroyed()) {
    // Window is closed or destroyed, silently ignore
    return;
  }
  try {
    mainWindow.webContents.send(channel, data);
  } catch (error) {
    // Silently ignore errors when window is closed
    if (!mainWindow || mainWindow.isDestroyed()) {
      return;
    }
    // Only log if window is still open but send failed
    console.error(`[Main] Error sending to window (${channel}):`, error);
  }
}

function setUpRecorder(): void {
  const recordingsDirectory = path.join(app.getPath('userData'), 'recordings');
  recorder = new Recorder({
    directory: recordingsDirectory,
    pingPhone: () => statusServer.pingClient()
  });

  recorder.on('state', (state: RecorderState) => {
    // Without this, macOS slows down the checks while the window is in the background
    if (state.recording && powerSaveBlockerId === null) {
      powerSaveBlockerId = powerSaveBlocker.start('prevent-app-suspension');
    } else if (!state.recording && powerSaveBlockerId !== null) {
      powerSaveBlocker.stop(powerSaveBlockerId);
      powerSaveBlockerId = null;
      // Also covers a recording that ended because of a write error
      statusServer.sendCommand('TRACK_STOP');
    }
    safeSendToWindow('recording-state', state);
  });
  recorder.on('writeError', (error: Error) => {
    safeSendToWindow('recording-error', error.message);
  });

  ipcMain.handle('recording-start', (_, name: string) => {
    if (recorder.isRecording) return;
    recorder.start(name);
    statusServer.sendCommand('TRACK_START');
    if (lastSignalUpdate) recorder.handleStatusUpdate(lastSignalUpdate);
    if (lastLocationUpdate) recorder.handleStatusUpdate(lastLocationUpdate);
  });
  ipcMain.handle('recording-stop', () => recorder.stop());
  ipcMain.handle('recording-get-state', () => recorder.getState());
  ipcMain.handle('recording-list', () => recorder.list());
  ipcMain.handle('recording-get-route', (_, file: string) => recorder.getRoute(file));
  ipcMain.handle('recording-show-map', () => showMapWindow());
  ipcMain.handle('recording-show-files', () => {
    fs.mkdirSync(recordingsDirectory, { recursive: true });
    return shell.openPath(recordingsDirectory);
  });
}

function showMapWindow(): void {
  if (mapWindow) {
    mapWindow.focus();
    return;
  }
  mapWindow = new BrowserWindow({
    width: 1100,
    height: 750,
    title: 'Tether Sync Map',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      nodeIntegration: false,
      contextIsolation: true
    }
  });
  // Links on the map, such as the OpenStreetMap copyright, open in the browser
  mapWindow.webContents.on('will-navigate', (event, url) => {
    event.preventDefault();
    if (url.startsWith('https://')) shell.openExternal(url);
  });
  mapWindow.on('closed', () => { mapWindow = null; });
  mapWindow.loadFile(path.join(__dirname, 'map.html'));
}

function createWindow(): void {
  mainWindow = new BrowserWindow({
    width: 760,
    height: 760,
    minWidth: 480,
    minHeight: 400,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      nodeIntegration: false,
      contextIsolation: true
    }
  });

  mainWindow.loadFile(path.join(__dirname, 'index.html'));
  mainWindow.on('closed', () => mapWindow?.close());

  // Send current state AFTER the window has loaded
  mainWindow.webContents.on('did-finish-load', () => {
    if (isClientConnected && connectedClientIp) {
      console.log('[Main] Window finished loading while connected. Sending current state.');
      safeSendToWindow('client-connected', { ip: connectedClientIp });
      
      // Send the last known status updates for each type
      if (lastBatteryUpdate) {
          console.log('[Main] Sending last known BATTERY update to new window.');
          safeSendToWindow('status-update', lastBatteryUpdate);
      }
      if (lastLocationUpdate) {
          console.log('[Main] Sending last known LOCATION update to new window.');
          safeSendToWindow('status-update', lastLocationUpdate);
      }
      if (lastSignalUpdate) {
          console.log('[Main] Sending last known SIGNAL update to new window.');
          safeSendToWindow('status-update', lastSignalUpdate);
      }
    } else {
      console.log('[Main] Window finished loading, client not connected.');
    }
  });

  // Optional: Clear mainWindow on close to prevent potential issues
  // mainWindow.on('closed', () => { mainWindow = null; }); 
}

function handleClientConnection(clientWs: WebSocket, clientIp: string) {
    console.log(`[Main] Handling established connection to client: ${clientIp}`);

    // Notify renderer about connection
    safeSendToWindow('client-connected', { ip: clientIp });

    // Message handling is now done inside StatusServer, 
    // but we could add more handlers here if needed.
    // We rely on statusServer emitting 'statusUpdate'

    // Close and Error handling are also managed by StatusServer,
    // which emits 'clientDisconnected'. We listen for that event.
}

app.whenReady().then(() => {
  // Start discovery server, passing only needed arguments
  discoveryServer = new DiscoveryServer(DISCOVERY_PORT, SECRET);
  discoveryServer.on('clientDiscovered', (client: { ip: string; port: number }) => {
    console.log(`[Main] Discovered client via UDP or TCP: ${client.ip}:${client.port}`);
    if (!isClientConnected) {
      statusServer?.connectToClient(client.ip, client.port);
    } else {
      console.log('[Main] Already connected, ignoring discovery.');
    }
  });
  discoveryServer.start();

  // Instantiate StatusServer
  statusServer = new StatusServer();
  setUpRecorder();

  // OpenStreetMap requires apps to identify themselves
  session.defaultSession.webRequest.onBeforeSendHeaders(
    { urls: ['https://tile.openstreetmap.org/*'] },
    (details, callback) => {
      callback({ requestHeaders: { ...details.requestHeaders, 'User-Agent': `TetherSync/${app.getVersion()}` } });
    }
  );
  
  // Listen for events FROM StatusServer regarding the connection lifecycle
  statusServer.on('clientConnected', (clientWs: WebSocket, clientIp: string) => {
    console.log(`[Main] StatusServer confirmed connection to: ${clientIp}`);
    isClientConnected = true;
    connectedClientIp = clientIp;
    // Clear last statuses on new connection
    lastBatteryUpdate = null; 
    lastLocationUpdate = null;
    lastSignalUpdate = null;

    // The phone stops tracking when the connection closes, so ask again after a reconnect
    if (recorder.isRecording) {
      statusServer.sendCommand('TRACK_START');
    }

    // Notify renderer about connection
    safeSendToWindow('client-connected', { ip: clientIp });
  });

  statusServer.on('statusUpdate', (update: StatusUpdate) => {
    // Store the latest update based on its type
    switch (update.evt) {
      case 'BATTERY':
        lastBatteryUpdate = update;
        break;
      case 'LOC':
        lastLocationUpdate = update;
        break;
      case 'SIGNAL':
        lastSignalUpdate = update;
        break;
    }
    recorder.handleStatusUpdate(update);
    console.log(`[Main] Forwarding ${update.evt} update to renderer.`);
    safeSendToWindow('status-update', update);
  });
  
  statusServer.on('clientDisconnected', (clientIp: string) => {
    console.log(`[Main] StatusServer reported disconnection for: ${clientIp}`);
    isClientConnected = false;
    connectedClientIp = null;
    // Clear statuses on disconnect
    lastBatteryUpdate = null;
    lastLocationUpdate = null;
    lastSignalUpdate = null;
    safeSendToWindow('client-disconnected', { ip: clientIp });
  });

  statusServer.on('error', (error) => {
    // This might capture connection errors from StatusServer now
    console.error("[Main] StatusServer Error event:", error);
    // Consider if this should also trigger a disconnect state update
    const previousIp = connectedClientIp; // Store IP before clearing
    isClientConnected = false; 
    connectedClientIp = null;
    // Clear statuses on error
    lastBatteryUpdate = null;
    lastLocationUpdate = null;
    lastSignalUpdate = null;
    safeSendToWindow('client-disconnected', { ip: previousIp }); // Send disconnect event on error too
  });

  // Handle external link opening
  ipcMain.on('open-external-link', (_, url) => {
    console.log(`[Main] Opening external URL: ${url}`);
    shell.openExternal(url).catch(err => {
      console.error(`[Main] Failed to open external URL: ${err.message}`);
    });
  });

  // Handle sending commands to client
  ipcMain.on('send-client-command', (_, command) => {
    console.log(`[Main] Sending command to client: ${command}`);
    const success = statusServer.sendCommand(command);
    if (!success) {
      // Notify the renderer that the command failed
      safeSendToWindow('command-status', { 
        success: false, 
        command, 
        reason: 'Failed to send command. No active connection or error occurred.' 
      });
    } else {
      // Optionally notify success
      safeSendToWindow('command-status', { success: true, command });
    }
  });

  // Handle exporting communication data
  ipcMain.on('export-communication-data', async () => {
    console.log('[Main] Exporting communication data');
    
    try {
      // Get the data from the status server
      const exportData = statusServer.getExportData();
      
      // Function to format Date object to YYYYMMDD_HHMMSS local time
      const formatLocalDateForFilename = (isoString: string): string => {
        const date = new Date(isoString);
        const year = date.getFullYear();
        const month = (date.getMonth() + 1).toString().padStart(2, '0');
        const day = date.getDate().toString().padStart(2, '0');
        const hours = date.getHours().toString().padStart(2, '0');
        const minutes = date.getMinutes().toString().padStart(2, '0');
        const seconds = date.getSeconds().toString().padStart(2, '0');
        return `${year}${month}${day}_${hours}${minutes}${seconds}`;
      };

      // Format timestamps for filename using local time
      const startTimeLocal = formatLocalDateForFilename(exportData.sessionStartTime);
      const exportTimeLocal = formatLocalDateForFilename(exportData.exportTime);
      
      // Default filename using local times
      const defaultFilename = `tether-sync-data_localtime_${startTimeLocal}_to_${exportTimeLocal}.json`;
      
      // Show save dialog
      const { canceled, filePath } = await dialog.showSaveDialog(mainWindow!, {
        title: 'Save Communication Data',
        defaultPath: path.join(app.getPath('downloads'), defaultFilename),
        filters: [
          { name: 'JSON Files', extensions: ['json'] },
          { name: 'All Files', extensions: ['*'] }
        ]
      });
      
      if (!canceled && filePath) {
        // Write the data to the selected file
        fs.writeFileSync(filePath, JSON.stringify(exportData, null, 2));
        
        // Notify the renderer that the export was successful
        safeSendToWindow('export-status', { 
          success: true, 
          filePath 
        });
        
        console.log(`[Main] Data exported to: ${filePath}`);
      } else {
        console.log('[Main] Export canceled by user');
        safeSendToWindow('export-status', { 
          success: false, 
          canceled: true,
          reason: 'Export canceled by user' 
        });
      }
    } catch (error) {
      console.error('[Main] Error exporting data:', error);
      safeSendToWindow('export-status', { 
        success: false, 
        reason: error instanceof Error ? error.message : String(error) 
      });
    }
  });

  createWindow();

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) {
      createWindow();
    }
  });
});

app.on('before-quit', () => {
  recorder?.stop();
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') {
    discoveryServer?.stop();
    statusServer?.stop(); // Call stop on the refactored StatusServer
    app.quit();
  }
}); 