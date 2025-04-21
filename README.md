## Communication Protocol

The communication between the `test-client` (phone) and the `tether-sync-desktop` application (server/laptop) follows this sequence:

1.  **Discovery (UDP):**
    *   The client broadcasts a UDP message `HELLO port=<client_ws_port> secret=<shared_secret>` on the discovery port (default 5958).
    *   The server, listening on the discovery port, receives the `HELLO` message.
    *   If the secret matches the server's configured secret, the server notes the client's source IP address and the `client_ws_port` from the message.

2.  **Connection (WebSocket):**
    *   The server initiates a WebSocket connection (`ws://<client_ip>:<client_ws_port>`) to the client's IP and specified port.
    *   The client accepts the incoming WebSocket connection.

3.  **Post-Connection (WebSocket):**
    *   The client periodically sends status updates (e.g., battery level, location, signal) as JSON objects via the established WebSocket connection. These objects generally follow the structure `{"evt": "<EVENT_TYPE>", "t": <timestamp>, ...}` where `<EVENT_TYPE>` is `BATTERY`, `LOC`, or `SIGNAL`.
        *   **BATTERY:** `{"evt":"BATTERY","t":<ts>,"battery":{"level":<int>,"charging":<bool>}}`
        *   **LOC:** `{"evt":"LOC","t":<ts>,"location":{"lat":<float>,"lon":<float>,"acc":<float|null>,"timestamp":<string|null>}}` (Timestamp is optional ISO 8601 string)
        *   **SIGNAL:** `{"evt":"SIGNAL","t":<ts>,"dbm":<int>,"status":<string>,"type":<string>}` (Status e.g., "IN_SERVICE", "OUT_OF_SERVICE"; Type e.g., "LTE", "5G_NR", "UNKNOWN")
    *   The server receives these messages, parses them, and emits corresponding events (e.g., `client-connected`, `status-update`, `client-disconnected`) internally within the `tether-sync-desktop` application for the UI to consume.
    *   (Future) The server could potentially send commands back to the client over the same WebSocket connection (e.g., `{"cmd":"LOCATE"}`).

4.  **Disconnection/Reconnection:**
    *   If the WebSocket connection drops (detected by either client or server), the connection is closed.
    *   The client's disconnection logic should trigger it to restart the UDP discovery process (Step 1) after a delay to announce its presence again.
    *   The server, upon detecting disconnection or after a period of inactivity (if no status updates are received), should stop attempting to maintain the connection and wait for a new UDP `HELLO` message. 