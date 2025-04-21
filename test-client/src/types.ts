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
    dbm: number;
    status: string; // e.g., "IN_SERVICE", "OUT_OF_SERVICE"
    type: string;   // e.g., "LTE", "UNKNOWN"
}

interface BaseUpdate {
    t: number;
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

export interface ClientState {
  inService: boolean;
  signalLevel: number;
  signalDbm: number;
  networkStatus: string;
  networkType: string;
  batteryLevel: number;
  isCharging: boolean;
  location: LocationInfo | null;
} 