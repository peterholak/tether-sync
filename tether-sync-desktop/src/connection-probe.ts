import { promises as dns } from 'dns';
import https from 'https';

const PING_SERVERS = ['1.1.1.1', '8.8.8.8'];
const PING_TIMEOUT_MS = 3000;

const SPEED_TEST_BYTES = 100_000;
const SPEED_TEST_URL = `https://speed.cloudflare.com/__down?bytes=${SPEED_TEST_BYTES}`;
const SPEED_TEST_TIMEOUT_MS = 10_000;

/**
 * Checks whether the internet responds, with one tiny DNS query to each server.
 * Returns the fastest response time in milliseconds, or null if nothing responded.
 */
export async function pingInternet(servers: string[] = PING_SERVERS): Promise<number | null> {
  const start = performance.now();
  const queries = servers.map(async server => {
    // A new resolver each time means a new socket and no cached answers. These queries also
    // go straight to the server, unlike normal lookups, which can hang for long when offline.
    const resolver = new dns.Resolver({ timeout: PING_TIMEOUT_MS, tries: 1 });
    resolver.setServers([server]);
    const deadline = setTimeout(() => resolver.cancel(), PING_TIMEOUT_MS);
    try {
      await resolver.resolve4('example.com');
      return performance.now() - start;
    } finally {
      clearTimeout(deadline);
    }
  });

  try {
    return Math.round(await Promise.any(queries));
  } catch {
    return null;
  }
}

/**
 * Downloads a small file and returns the speed in kbit/s. A download that stalls counts with
 * what it managed to transfer. Returns null if the speed could not be measured.
 */
export function measureSpeed(url: string = SPEED_TEST_URL): Promise<number | null> {
  return new Promise(resolve => {
    let received = 0;
    let transferStart = performance.now();
    const kbps = () => Math.round((received * 8) / Math.max(performance.now() - transferStart, 1));

    const request = https.get(url, { agent: false }, response => {
      if (response.statusCode !== 200) {
        response.resume();
        finish(null);
        return;
      }
      transferStart = performance.now();
      response.on('data', (chunk: Buffer) => { received += chunk.length; });
      response.on('end', () => finish(kbps()));
      response.on('error', () => finish(null));
    });
    request.on('error', () => finish(null));

    const deadline = setTimeout(() => finish(kbps()), SPEED_TEST_TIMEOUT_MS);

    function finish(result: number | null): void {
      clearTimeout(deadline);
      resolve(result);
      request.destroy();
    }
  });
}
