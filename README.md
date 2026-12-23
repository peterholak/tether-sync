# tether-sync

*The result of me trying out Cursor and Claude Code one random day (with some extra help from the ChatGPT desktop app). When going somewhere by train where the internet connection is spotty on the way, this lets you conveniently view the status from the laptop without having to check status on the phone. It also lets you see the phone's battery life and location, and perhaps record places and time when the connection drops out (it automatically requests location in such places). The phone part only supports Android. License: GPLv3*

*In true vibe coding fashion, I didn't actually read the code (much), there may be bugs and other nonsense, no guarantees (that includes the rest of this README).*

## Setup

You need a Mac with macOS 14 or later and [Xcode](https://apps.apple.com/app/xcode/id497799835) for the desktop app, and Android Studio (or Gradle) for the phone app.

1.  **Desktop:** Run `tether-sync-mac/build.sh --install`. This builds the app, copies it to Applications and opens it. Run it again to update. When macOS asks for access to the local network, allow it, or the app can't reach the phone.

    The app is signed with your "Apple Development" certificate, so that macOS keeps this permission when you update. If you don't have one, the script explains how to create it for free.
2.  **Phone:** Open `tether-sync-android` in Android Studio and run it, or build an APK with `./gradlew assembleDebug`.
3.  Turn on the phone's hotspot, connect the laptop to it, and tap *Start* in the phone app.

The menu bar shows the phone's signal, and warns about dropouts during a recording. The app keeps running there when you close its window.

![screenshot](/tether-sync-mac/screenshot.png)

## Recording connection quality

Click *Start Recording* in the desktop app to log how well the mobile internet works along the way. While it's on:

*   The laptop sends a tiny DNS query to 1.1.1.1 and 8.8.8.8 every 3 seconds, repeats it after a second without a response, and downloads 100 kB from `speed.cloudflare.com` every 30 seconds (about 15 MB per hour in total).
*   The phone sends its location every 5 seconds, which uses more battery.
*   Each moment is marked as `good`, `slow` (response over 500 ms or speed under 1 Mbit/s), `down` (no response), or `unknown` (the phone itself isn't connected).

Each recording is a separate `.jsonl` file with one event per line, in `~/Library/Application Support/tether-sync-desktop/recordings` (*Show Files* opens it).

*Show on Map* draws the recordings on a map, coloured by quality. Tick several to compare trips, and click a dropout in the list to zoom to it. The list also shows the mobile networks the phone was on during each dropout. The background map comes from Apple Maps, so it needs internet, but the routes show up without it.

## Testing with scripts

Debug builds can be controlled from the terminal. Release builds don't include this.

*   **Desktop:** Run `tether-sync-mac/build.sh --debug --install`, then for example `tether-sync-mac/control.sh start-recording Test`. Every command prints the state of the app as JSON. The commands are listed in `control.sh`.
*   **Phone:** With the debug app installed and open, grant its permissions and start or stop it over adb:

    ```sh
    for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION READ_PHONE_STATE POST_NOTIFICATIONS; do
      adb shell pm grant com.minislop.tethersync android.permission.$p
    done
    adb shell am start-foreground-service -n com.minislop.tethersync/.service.TetherSyncService -a action_start
    adb shell am stopservice -n com.minislop.tethersync/.service.TetherSyncService
    ```

## Communication Protocol

The communication between the `test-client` (phone) and the `tether-sync-mac` application (server/laptop) follows this sequence:

1.  **Discovery (UDP Broadcast OR Direct TCP):**
    *   **Method A (UDP Broadcast):** The client broadcasts a UDP message `HELLO port=<client_ws_port> secret=<shared_secret>` on the discovery port (default 5958) over the local network (e.g., to `192.168.43.255`).
    *   **Method B (Direct TCP, useful for Android emulator):** The client opens a direct TCP connection to the server's IP address on the discovery port (default 5958) and sends the *exact same* `HELLO port=<client_ws_port> secret=<shared_secret>` message string, followed by a newline character (`\n`). The TCP connection is then closed by the server.
    *   The server listens for *both* incoming UDP packets and incoming TCP connections on the discovery port.
    *   Upon receiving a valid `HELLO` message via either UDP or TCP (matching the configured secret), the server notes the client's source IP address (from UDP sender info or TCP remote address) and the `client_ws_port` from the message.

2.  **Connection (WebSocket):**
    *   The server initiates a WebSocket connection (`ws://<client_ip>:<client_ws_port>`) to the client's IP and specified port.
    *   The client accepts the incoming WebSocket connection on its WebSocket server running on `<client_ws_port>`.

3.  **Post-Connection (WebSocket):**
    *   The client periodically sends status updates (e.g., battery level, location, signal) as JSON objects via the established WebSocket connection. These objects follow the structure `{"evt": "<EVENT_TYPE>", "t": <timestamp>, ...}` where `<EVENT_TYPE>` is `BATTERY`, `LOC`, or `SIGNAL`.
        *   **BATTERY:** `{"evt":"BATTERY","t":<ts>,"battery":{"level":<int>,"charging":<bool>}}`
        *   **LOC:** `{"evt":"LOC","t":<ts>,"location":{"lat":<float>,"lon":<float>,"acc":<float|null>,"timestamp":<string|null>}}` (Timestamp is optional ISO 8601 string)
        *   **SIGNAL:** `{"evt":"SIGNAL","t":<ts>,"signal":{"dbm":<int>,"status":<string>,"type":<string>}}` (Status e.g., "IN_SERVICE", "OUT_OF_SERVICE"; Type e.g., "LTE", "5G_NR", "UNKNOWN")
    *   The server receives these messages, parses them, and shows them in the UI.
    *   The server can send commands to the client over the same WebSocket connection, as `{"cmd":"<COMMAND>"}`:
        *   **LOCATE:** Send the current location once.
        *   **TRACK_START / TRACK_STOP:** Start or stop sending the location every 5 seconds. The client also stops when the connection closes, so the server repeats `TRACK_START` after a reconnect.

4.  **Disconnection/Reconnection:**
    *   If the WebSocket connection drops (detected by either client or server), the connection is closed.
    *   The client's disconnection logic should trigger it to restart the UDP discovery process (Step 1) after a delay to announce its presence again.
    *   The server, upon detecting disconnection or after a period of inactivity (if no status updates are received), should stop attempting to maintain the connection and wait for a new UDP `HELLO` message. 