import inquirer from 'inquirer';
import { TestClient } from './client';
import { StatusUpdate, ClientState } from './types';

const client = new TestClient();

// Helper to map signal level (0-4) to approximate dBm
function levelToDbm(level: number): number {
    // Example mapping (adjust as needed)
    switch (level) {
        case 4: return -85;
        case 3: return -95;
        case 2: return -105;
        case 1: return -115;
        case 0: return -120;
        default: return -120; // Or some other default/error value
    }
}

// Helper to map inService boolean to status string
function inServiceToStatus(inService: boolean): string {
    return inService ? "IN_SERVICE" : "OUT_OF_SERVICE";
}

let currentState: ClientState = {
  inService: true,
  signalLevel: 4, // Keep internal level for simulation simplicity
  signalDbm: levelToDbm(4),
  networkStatus: inServiceToStatus(true),
  networkType: "LTE", // Default type for simulation
  batteryLevel: 80,
  isCharging: false,
  location: {
    lat: 51.5074,
    lon: -0.1278,
    acc: 10,
    timestamp: new Date().toISOString() // Add initial timestamp
  }
};

async function mainMenu() {
  const { action } = await inquirer.prompt([
    {
      type: 'list',
      name: 'action',
      message: `What would you like to do? (${client.isConnected ? 'Connected' : 'Disconnected'})`,
      choices: [
        'Toggle Signal Service',
        'Change Signal Level',
        'Change Network Type',
        'Update Battery Level',
        'Toggle Charging',
        'Update Location',
        'Send Current State',
        'Manual Discovery',
        'Change Secret Key',
        'Exit'
      ]
    }
  ]);

  switch (action) {
    case 'Toggle Signal Service':
      currentState.inService = !currentState.inService;
      currentState.networkStatus = inServiceToStatus(currentState.inService);
      // Send SIGNAL update
      await sendStatusUpdate({
        evt: 'SIGNAL',
        t: Math.floor(Date.now() / 1000),
        signal: {
            dbm: currentState.signalDbm,
            status: currentState.networkStatus,
            type: currentState.networkType
        }
      });
      break;

    case 'Change Signal Level':
      const { level } = await inquirer.prompt([
        {
          type: 'number',
          name: 'level',
          message: 'Enter new signal level (0-4):',
          validate: (input) => input >= 0 && input <= 4
        }
      ]);
      currentState.signalLevel = level;
      currentState.signalDbm = levelToDbm(level);
      // Send SIGNAL update
      await sendStatusUpdate({
        evt: 'SIGNAL',
        t: Math.floor(Date.now() / 1000),
        signal: {
            dbm: currentState.signalDbm,
            status: currentState.networkStatus, // Status doesn't change here
            type: currentState.networkType
        }
      });
      break;
      
    case 'Change Network Type':
      const { type } = await inquirer.prompt([
          {
            type: 'list',
            name: 'type',
            message: 'Select Network Type:',
            choices: ['LTE', '5G_NR', 'HSPA', 'EDGE', 'GPRS', 'UNKNOWN']
          }
        ]);
      currentState.networkType = type;
      // Send SIGNAL update
      await sendStatusUpdate({
        evt: 'SIGNAL',
        t: Math.floor(Date.now() / 1000),
        signal: {
            dbm: currentState.signalDbm,
            status: currentState.networkStatus,
            type: currentState.networkType
        }
      });
      break;

    case 'Update Battery Level':
      const { batteryLevel } = await inquirer.prompt([
        {
          type: 'number',
          name: 'batteryLevel',
          message: 'Enter new battery level (0-100):',
          validate: (input) => input >= 0 && input <= 100
        }
      ]);
      currentState.batteryLevel = batteryLevel;
      // Send BATTERY update
      await sendStatusUpdate({
        evt: 'BATTERY',
        t: Math.floor(Date.now() / 1000),
        battery: {
          level: currentState.batteryLevel,
          charging: currentState.isCharging
        }
      });
      break;

    case 'Toggle Charging':
      currentState.isCharging = !currentState.isCharging;
      // Send BATTERY update
      await sendStatusUpdate({
        evt: 'BATTERY',
        t: Math.floor(Date.now() / 1000),
        battery: {
          level: currentState.batteryLevel,
          charging: currentState.isCharging
        }
      });
      break;

    case 'Update Location':
      const { lat, lon, acc } = await inquirer.prompt([
        {
          type: 'number',
          name: 'lat',
          message: 'Enter latitude:'
        },
        {
          type: 'number',
          name: 'lon',
          message: 'Enter longitude:'
        },
        {
          type: 'number',
          name: 'acc',
          message: 'Enter accuracy (meters, or 0 for unknown):'
        }
      ]);
      currentState.location = { 
          lat, 
          lon, 
          acc: acc === 0 ? null : acc, 
          timestamp: new Date().toISOString() // Add current timestamp
      };
      // Send LOC update
      await sendStatusUpdate({
        evt: 'LOC',
        t: Math.floor(Date.now() / 1000),
        location: currentState.location
      });
      break;

    case 'Send Current State':
      if (!client.isConnected) {
        console.log('Not connected to server.');
        break;
      }
      await sendCurrentState();
      break;

    case 'Manual Discovery':
      console.log('Starting manual discovery broadcast...');
      client.startDiscovery();
      break;

    case 'Change Secret Key':
      const { secret } = await inquirer.prompt([
        {
          type: 'input',
          name: 'secret',
          message: 'Enter new secret key:',
          default: 'your-secret-here'
        }
      ]);
      client.setSecret(secret);
      console.log('Secret key updated. Starting new discovery...');
      client.startDiscovery();
      break;

    case 'Exit':
      client.close();
      process.exit(0);
  }

  await mainMenu();
}

async function sendCurrentState() {
  // Send signal state
  await sendStatusUpdate({
    evt: 'SIGNAL',
    t: Math.floor(Date.now() / 1000),
    signal: {
        dbm: currentState.signalDbm,
        status: currentState.networkStatus,
        type: currentState.networkType
    }
  });

  // Send battery state
  await sendStatusUpdate({
    evt: 'BATTERY',
    t: Math.floor(Date.now() / 1000),
    battery: {
      level: currentState.batteryLevel,
      charging: currentState.isCharging
    }
  });

  // Send location if available
  if (currentState.location) {
     // Add timestamp if missing before sending
     if (!currentState.location.timestamp) {
         currentState.location.timestamp = new Date().toISOString();
     }
    await sendStatusUpdate({
      evt: 'LOC',
      t: Math.floor(Date.now() / 1000),
      location: currentState.location
    });
  }
}

async function sendStatusUpdate(update: StatusUpdate) {
  if (!client.isConnected) {
      console.log('Cannot send update: Client not connected.');
      return; // Don't attempt send if not connected
  }
  try {
    await client.sendStatusUpdate(update);
    // console.log('Status update sent successfully'); // Reduce noise
  } catch (error) {
    console.error('Failed to send status update:', error);
  }
}

console.log('Tether Sync Test Client');
console.log('Broadcasting for server connection...');
mainMenu().catch(console.error); 