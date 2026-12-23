import Foundation
import Network

/// The WebSocket connection to the phone, which runs the server.
@MainActor
final class PhoneConnection {
    enum Event {
        case connected
        case message(Data)
        /// Also sent when a connection attempt fails.
        case disconnected(reason: String, isLocalNetworkDenied: Bool)
    }

    private static let connectTimeout: Duration = .seconds(10)
    private static let maxMissedPings = 5

    var onEvent: ((Event) -> Void)?
    private(set) var isConnected = false
    private var connection: NWConnection?
    private var missedPings = 0

    /// Does nothing if already connected or connecting.
    func connect(host: String, port: UInt16) {
        let urlHost = host.contains(":") ? "[\(host)]" : host
        guard connection == nil, let url = URL(string: "ws://\(urlHost):\(port)/") else { return }

        // Notices when the phone goes out of range, even if nothing is being sent
        let tcp = NWProtocolTCP.Options()
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 30
        tcp.keepaliveInterval = 5
        tcp.keepaliveCount = 3
        let webSocket = NWProtocolWebSocket.Options()
        webSocket.autoReplyPing = true
        let parameters = NWParameters(tls: nil, tcp: tcp)
        parameters.defaultProtocolStack.applicationProtocols.insert(webSocket, at: 0)
        parameters.preferNoProxies = true

        let connection = NWConnection(to: .url(url), using: parameters)
        self.connection = connection
        connection.stateUpdateHandler = { [weak self, weak connection] state in
            MainActor.assumeIsolated {
                guard let self, let connection, connection === self.connection else { return }
                self.handle(state, of: connection)
            }
        }
        connection.start(queue: .main)
        receive(from: connection)

        Task { [weak self, weak connection] in
            try? await Task.sleep(for: Self.connectTimeout)
            guard let self, let connection, connection === self.connection, !self.isConnected else { return }
            self.disconnect(reason: "Timed out")
        }
    }

    func close() {
        guard connection != nil else { return }
        disconnect(reason: "Closed by the app")
    }

    /// Returns false if there is no connection.
    @discardableResult
    func send(_ text: String) -> Bool {
        guard let connection, isConnected else { return false }
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "text", metadata: [metadata])
        // A failure also ends the connection, which is handled by its state
        connection.send(content: Data(text.utf8), contentContext: context, completion: .idempotent)
        return true
    }

    /// Checks that the phone still responds. A lost Wi-Fi connection can otherwise go unnoticed
    /// for a while, because the connection stays open.
    func ping(timeout: Duration = .seconds(3)) async -> Bool {
        guard let connection, isConnected else { return false }

        let responded = await withCheckedContinuation { continuation in
            let result = OneTimeResult(continuation)
            let metadata = NWProtocolWebSocket.Metadata(opcode: .ping)
            metadata.setPongHandler(.main) { error in
                MainActor.assumeIsolated { result.finish(error == nil) }
            }
            let context = NWConnection.ContentContext(identifier: "ping", metadata: [metadata])
            connection.send(content: Data("ping".utf8), contentContext: context, completion: .idempotent)
            Task {
                try? await Task.sleep(for: timeout)
                result.finish(false)
            }
        }

        guard connection === self.connection else { return false }
        missedPings = responded ? 0 : missedPings + 1
        if missedPings >= Self.maxMissedPings {
            // Closing the dead connection lets the phone be discovered again
            disconnect(reason: "The phone stopped responding")
        }
        return responded
    }

    private func handle(_ state: NWConnection.State, of connection: NWConnection) {
        switch state {
        case .ready:
            isConnected = true
            missedPings = 0
            onEvent?(.connected)
        case let .waiting(error):
            // The phone announces itself again soon, so don't keep trying an outdated address
            let isDenied = connection.currentPath?.unsatisfiedReason == .localNetworkDenied
            disconnect(reason: error.localizedDescription, isLocalNetworkDenied: isDenied)
        case let .failed(error):
            disconnect(reason: error.localizedDescription)
        default:
            break
        }
    }

    private func receive(from connection: NWConnection) {
        connection.receiveMessage { [weak self, weak connection] data, context, _, error in
            let metadata = context?.protocolMetadata(definition: NWProtocolWebSocket.definition)
            let opcode = (metadata as? NWProtocolWebSocket.Metadata)?.opcode
            MainActor.assumeIsolated {
                guard let self, let connection, connection === self.connection else { return }
                if let error {
                    self.disconnect(reason: error.localizedDescription)
                } else if opcode == .close || context?.isFinal == true {
                    self.disconnect(reason: "Closed by the phone")
                } else {
                    if opcode == .text, let data { self.onEvent?(.message(data)) }
                    self.receive(from: connection)
                }
            }
        }
    }

    private func disconnect(reason: String, isLocalNetworkDenied: Bool = false) {
        connection?.cancel()
        connection = nil
        isConnected = false
        missedPings = 0
        onEvent?(.disconnected(reason: reason, isLocalNetworkDenied: isLocalNetworkDenied))
    }
}

/// Resumes a continuation with the first of several possible results.
@MainActor
private final class OneTimeResult {
    private var continuation: CheckedContinuation<Bool, Never>?

    init(_ continuation: CheckedContinuation<Bool, Never>) {
        self.continuation = continuation
    }

    func finish(_ result: Bool) {
        continuation?.resume(returning: result)
        continuation = nil
    }
}
