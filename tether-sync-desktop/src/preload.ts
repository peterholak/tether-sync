import { contextBridge, ipcRenderer } from 'electron';
import type { RecorderState, RecordingListItem } from './recorder';
import type { RouteStretch } from './recording';

// Replicate or import the detailed StatusUpdate types from status-server.ts
// For simplicity here, we redefine. In a larger project, share types.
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
    status: string;     // e.g., "IN_SERVICE", "OUT_OF_SERVICE", "ROAMING"
    type: string;       // e.g., "LTE", "5G_NR", "UNKNOWN"
}

interface BaseUpdate {
    t: number; // Unix timestamp (seconds or milliseconds)
}
interface BatteryUpdate extends BaseUpdate {
    evt: 'BATTERY';
    battery: BatteryInfo;
}
interface LocationUpdate extends BaseUpdate {
    evt: 'LOC';
    location: LocationInfo;
}
interface SignalUpdate extends BaseUpdate {
    evt: 'SIGNAL';
    signal: SignalInfo;
}
export type StatusUpdate = BatteryUpdate | LocationUpdate | SignalUpdate;
// End of type definitions

// Define the shape of the API object exposed to the renderer
export interface ElectronAPI {
  onClientDiscovered: (callback: (client: { ip: string; port: number }) => void) => void;
  onStatusUpdate: (callback: (update: StatusUpdate) => void) => void; // Use the updated StatusUpdate type
  onClientConnected: (callback: (clientInfo: { ip?: string }) => void) => void;
  onClientDisconnected: (callback: (clientInfo: { ip?: string }) => void) => void;
  openExternalLink: (url: string) => void; // Add new function to open links in browser
  sendCommand: (command: string) => void; // Add new function to send commands to client
  onCommandStatus: (callback: (status: { success: boolean; command: string; reason?: string }) => void) => void; // Add event listener for command status
  exportCommunicationData: () => void; // Add function to export communication data
  onExportStatus: (callback: (status: { success: boolean; canceled?: boolean; filePath?: string; reason?: string }) => void) => void; // Add event listener for export status
  getPlatform: () => string; // Add function to get platform info
  startRecording: (name: string) => Promise<void>;
  stopRecording: () => Promise<void>;
  getRecordingState: () => Promise<RecorderState>;
  onRecordingState: (callback: (state: RecorderState) => void) => void;
  onRecordingError: (callback: (message: string) => void) => void;
  listRecordings: () => Promise<RecordingListItem[]>;
  showRecordingFiles: () => Promise<string>;
  getRecordingRoute: (file: string) => Promise<RouteStretch[]>;
  showMap: () => Promise<void>;
}

// Expose protected methods that allow the renderer process to use
// the ipcRenderer without exposing the entire object
contextBridge.exposeInMainWorld('electronAPI', {
  onClientDiscovered: (callback: (client: { ip: string; port: number }) => void) => {
    ipcRenderer.on('client-discovered', (_, client) => callback(client));
  },
  onStatusUpdate: (callback: (update: StatusUpdate) => void) => { // Use the updated StatusUpdate type
    ipcRenderer.on('status-update', (_, update) => callback(update));
  },
  onClientConnected: (callback: (clientInfo: { ip?: string }) => void) => {
      ipcRenderer.on('client-connected', (_, clientInfo) => callback(clientInfo));
  },
  onClientDisconnected: (callback: (clientInfo: { ip?: string }) => void) => {
      ipcRenderer.on('client-disconnected', (_, clientInfo) => callback(clientInfo));
  },
  openExternalLink: (url: string) => {
    ipcRenderer.send('open-external-link', url);
  },
  sendCommand: (command: string) => {
    ipcRenderer.send('send-client-command', command);
  },
  onCommandStatus: (callback: (status: { success: boolean; command: string; reason?: string }) => void) => {
    ipcRenderer.on('command-status', (_, status) => callback(status));
  },
  exportCommunicationData: () => {
    ipcRenderer.send('export-communication-data');
  },
  onExportStatus: (callback: (status: { success: boolean; canceled?: boolean; filePath?: string; reason?: string }) => void) => {
    ipcRenderer.on('export-status', (_, status) => callback(status));
  },
  getPlatform: () => {
    return process.platform; // Returns 'darwin' for macOS, 'win32' for Windows, 'linux' for Linux
  },
  startRecording: (name: string) => ipcRenderer.invoke('recording-start', name),
  stopRecording: () => ipcRenderer.invoke('recording-stop'),
  getRecordingState: () => ipcRenderer.invoke('recording-get-state'),
  onRecordingState: (callback: (state: RecorderState) => void) => {
    ipcRenderer.on('recording-state', (_, state) => callback(state));
  },
  onRecordingError: (callback: (message: string) => void) => {
    ipcRenderer.on('recording-error', (_, message) => callback(message));
  },
  listRecordings: () => ipcRenderer.invoke('recording-list'),
  showRecordingFiles: () => ipcRenderer.invoke('recording-show-files'),
  getRecordingRoute: (file: string) => ipcRenderer.invoke('recording-get-route', file),
  showMap: () => ipcRenderer.invoke('recording-show-map')
}); 