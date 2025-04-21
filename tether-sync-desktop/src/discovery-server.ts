import { createSocket, Socket } from 'dgram';
import { EventEmitter } from 'events';

export interface DiscoveryMessage {
  type: 'ACK';
  v: number;
}

export class DiscoveryServer extends EventEmitter {
  private server: Socket;
  private readonly port: number;
  private readonly secret: string;
  private readonly statusPort: number;
  private knownClients: Set<string> = new Set();
  private localAddress: string = '';

  constructor(discoveryPort: number = 5958, statusPort: number = 5959, secret: string) {
    super();
    this.port = discoveryPort;
    this.statusPort = statusPort;
    this.secret = secret;
    this.server = createSocket('udp4');
  }

  start(): void {
    this.server.on('error', (err) => {
      console.error(`Discovery server error:\n${err.stack}`);
      this.server.close();
    });

    this.server.on('message', (msg, rinfo) => {
      try {
        const message = msg.toString();
        // Ignore messages from our own IP
        if (rinfo.address === this.localAddress) {
          return;
        }

        if (message.startsWith('HELLO')) {
          // Parse port=X secret=Y format
          const params = new URLSearchParams(
            message.slice(6).split(' ').map(p => `${p.split('=')[0]}=${p.split('=')[1]}`).join('&')
          );
          const port = parseInt(params.get('port') || '5959');
          const secret = params.get('secret');
          
          if (secret === this.secret) {
            console.log(`Received HELLO from ${rinfo.address}:${rinfo.port} (client expects WS on ${port})`);
            
            // Send the correct HELLO response back
            const responseMessage = `HELLO port=${this.statusPort} secret=${this.secret}`;
            this.server.send(responseMessage, rinfo.port, rinfo.address, (err) => {
              if (err) {
                console.error(`Error sending discovery response to ${rinfo.address}:${rinfo.port}:`, err);
              } else {
                console.log(`Sent HELLO response to ${rinfo.address}:${rinfo.port}`);
              }
            });
            
            // We still emit clientDiscovered so main.ts knows a valid HELLO was received,
            // even though the UI connection state depends on the WebSocket connection.
            this.emit('clientDiscovered', {
              ip: rinfo.address,
              port: port // The port the *client* wants to use (for sending UDP back)
            });
          } else {
            console.log('Received HELLO with wrong secret');
          }
        }
      } catch (err) {
        console.error('Error processing discovery message:', err);
      }
    });

    this.server.on('listening', () => {
      const address = this.server.address();
      this.localAddress = address.address;
      console.log(`Discovery server listening on ${address.address}:${address.port}`);
    });

    this.server.bind(this.port);
  }

  stop(): void {
    this.server.close();
  }
} 