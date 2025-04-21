import { createSocket, Socket as UdpSocket } from 'dgram';
import { EventEmitter } from 'events';
import net, { Server as TcpServer, Socket as TcpSocket } from 'net';

export interface DiscoveryMessage {
  type: 'ACK';
  v: number;
}

export class DiscoveryServer extends EventEmitter {
  private udpServer: UdpSocket;
  private tcpServer: TcpServer | null = null;
  private readonly port: number;
  private readonly secret: string;
  private knownClients: Set<string> = new Set();
  private localAddress: string = '';

  constructor(discoveryPort: number = 5958, secret: string) {
    super();
    this.port = discoveryPort;
    this.secret = secret;
    this.udpServer = createSocket('udp4');
  }

  start(): void {
    this.udpServer.on('error', (err) => {
      console.error(`UDP Discovery server error:\n${err.stack}`);
      this.udpServer.close();
    });

    this.udpServer.on('message', (msg, rinfo) => {
      this.processDiscoveryMessage(msg.toString(), rinfo.address);
    });

    this.udpServer.on('listening', () => {
      const address = this.udpServer.address();
      this.localAddress = address.address;
      console.log(`UDP Discovery server listening on ${address.address}:${address.port}`);
    });

    this.udpServer.bind(this.port);

    try {
      this.tcpServer = net.createServer();

      this.tcpServer.on('error', (err) => {
        console.error(`TCP Discovery server error:\n${err.stack}`);
        this.tcpServer?.close();
      });

      this.tcpServer.on('connection', (socket: TcpSocket) => {
        const clientAddress = `${socket.remoteAddress}:${socket.remotePort}`;
        console.log(`TCP Discovery connection from ${clientAddress}`);
        let buffer = '';

        socket.on('data', (data: Buffer) => {
          buffer += data.toString();
          const newlineIndex = buffer.indexOf('\n');
          if (newlineIndex !== -1) {
            const message = buffer.substring(0, newlineIndex).trim();
            buffer = buffer.substring(newlineIndex + 1);
            
            this.processDiscoveryMessage(message, socket.remoteAddress);
            
            socket.end(); 
          }
          if (buffer.length > 1024) {
            console.warn(`Closing TCP connection from ${clientAddress} due to large buffer without newline.`);
            socket.destroy();
          }
        });

        socket.on('error', (err) => {
          console.error(`TCP Discovery socket error from ${clientAddress}: ${err.message}`);
          socket.destroy();
        });

        socket.on('close', (hadError) => {
        });
        
        socket.setTimeout(5000);
        socket.on('timeout', () => {
          console.warn(`TCP Discovery connection from ${clientAddress} timed out waiting for HELLO.`);
          socket.destroy();
        });
      });

      this.tcpServer.listen(this.port, () => {
        console.log(`TCP Discovery server listening on port ${this.port}`);
      });

    } catch (err: any) {
      console.error(`Failed to start TCP Discovery server: ${err.message}`);
    }
  }

  private processDiscoveryMessage(message: string, remoteAddress?: string): void {
    if (!remoteAddress) return;

    try {
      if (message.startsWith('HELLO')) {
        const params = new URLSearchParams(
          message.slice(6).split(' ').map(p => {
            const parts = p.split('=');
            return `${parts[0]}=${parts[1] || ''}`;
          }).join('&')
        );
        const portStr = params.get('port');
        const secret = params.get('secret');

        if (!portStr || isNaN(parseInt(portStr))) {
          console.warn(`Received HELLO from ${remoteAddress} with invalid/missing port: ${message}`);
          return;
        }
        const port = parseInt(portStr);
        
        if (secret === this.secret) {
          console.log(`Valid HELLO received from ${remoteAddress} (client expects WS on ${port})`);
          
          this.emit('clientDiscovered', {
            ip: remoteAddress,
            port: port
          });
        } else {
          console.log(`Received HELLO from ${remoteAddress} with wrong secret.`);
        }
      } else {
        console.log(`Received non-HELLO message from ${remoteAddress}: ${message.substring(0, 100)}...`);
      }
    } catch (err: any) {
      console.error(`Error processing discovery message from ${remoteAddress} ("${message.substring(0,50)}..."): ${err.message}`);
    }
  }

  stop(): void {
    this.udpServer.close(() => {
      console.log('UDP Discovery server closed.');
    });
    if (this.tcpServer) {
      this.tcpServer.close(() => {
        console.log('TCP Discovery server closed.');
      });
      this.tcpServer = null;
    }
  }
} 