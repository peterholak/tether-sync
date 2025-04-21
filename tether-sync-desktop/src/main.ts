import { app, BrowserWindow, ipcMain, shell, dialog } from 'electron';
import path from 'path';
import { DiscoveryServer } from './discovery-server';
import { StatusServer, StatusUpdate } from './status-server';
import WebSocket from 'ws';
import fs from 'fs';

// Constants
const DISCOVERY_PORT = 5958;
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
  // Start discovery server, passing only needed arguments
  discoveryServer = new DiscoveryServer(DISCOVERY_PORT, SECRET);
  discoveryServer.on('clientDiscovered', (client: { ip: string; port: number }) => {
    console.log(`[Main] Discovered client via UDP or TCP: ${client.ip}:${client.port}`);
    // Initiate connection using StatusServer
    statusServer?.connectToClient(client.ip, client.port);
  });
  discoveryServer.start();

  // Instantiate StatusServer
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
      mainWindow?.webContents.send('command-status', { 
        success: false, 
        command, 
        reason: 'Failed to send command. No active connection or error occurred.' 
      });
    } else {
      // Optionally notify success
      mainWindow?.webContents.send('command-status', { success: true, command });
    }
  });

  // Handle exporting communication data
  ipcMain.on('export-communication-data', async () => {
    console.log('[Main] Exporting communication data');
    
    try {
      // Get the data from the status server
      const exportData = statusServer.getExportData();
      
      // Format timestamps for filename (removing colons and using shorter format)
      const startTime = exportData.sessionStartTime.replace(/[:\.]/g, '-').substring(0, 19);
      const exportTime = exportData.exportTime.replace(/[:\.]/g, '-').substring(0, 19);
      
      // Default filename
      const defaultFilename = `tether-sync-data_${startTime}_to_${exportTime}.json`;
      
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
        mainWindow?.webContents.send('export-status', { 
          success: true, 
          filePath 
        });
        
        console.log(`[Main] Data exported to: ${filePath}`);
      } else {
        console.log('[Main] Export canceled by user');
        mainWindow?.webContents.send('export-status', { 
          success: false, 
          reason: 'Export canceled by user' 
        });
      }
    } catch (error) {
      console.error('[Main] Error exporting data:', error);
      mainWindow?.webContents.send('export-status', { 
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

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') {
    discoveryServer?.stop();
    statusServer?.stop(); // Call stop on the refactored StatusServer
    app.quit();
  }
}); 