import Foundation
import Network
import Testing
@testable import TetherSync

/// Runs the discovery and connection code against a simulated phone on this Mac.
@MainActor
@Suite(.serialized)
struct PhoneConnectionTests {
    private static let discoveryPort: UInt16 = 45958

    @Test(arguments: [NWParameters.udp, .tcp])
    func findsPhoneAndExchangesMessages(discoveryProtocol: NWParameters) async throws {
        let server = try await SimulatedPhone()
        defer { server.stop() }
        let phone = PhoneConnection()
        defer { phone.close() }
        var received: [String] = []
        phone.onEvent = { if case let .message(data) = $0 { received.append(String(decoding: data, as: UTF8.self)) } }

        let discovery = DiscoveryListener(port: Self.discoveryPort, secret: "test") { phone.connect(host: $0, port: $1) }
        try discovery.start()
        defer { discovery.stop() }

        await announce("HELLO port=\(server.port) secret=wrong\n", using: discoveryProtocol)
        try await Task.sleep(for: .milliseconds(300))
        #expect(!phone.isConnected)

        await announce("HELLO port=\(server.port) secret=test\n", using: discoveryProtocol)
        try await waitUntil("connects") { phone.isConnected }
        #expect(await phone.ping())

        phone.send("to phone")
        try await waitUntil("phone receives a message") { server.received == ["to phone"] }
        server.send("from phone")
        try await waitUntil("receives a message") { received == ["from phone"] }

        server.stop()
        try await waitUntil("notices the disconnection") { !phone.isConnected }
        #expect(await phone.ping() == false)
    }

    @Test func reportsPortInUse() throws {
        let first = DiscoveryListener(port: Self.discoveryPort, secret: "") { _, _ in }
        try first.start()
        defer { first.stop() }
        let second = DiscoveryListener(port: Self.discoveryPort, secret: "") { _, _ in }
        #expect(throws: POSIXError.self) { try second.start() }
    }

    private func announce(_ hello: String, using parameters: NWParameters) async {
        let connection = NWConnection(
            host: "127.0.0.1", port: NWEndpoint.Port(rawValue: Self.discoveryPort)!, using: parameters
        )
        connection.start(queue: .main)
        await withCheckedContinuation { continuation in
            connection.send(content: Data(hello.utf8), completion: .contentProcessed { _ in continuation.resume() })
        }
    }
}

@MainActor
private func waitUntil(
    _ comment: Comment, sourceLocation: SourceLocation = #_sourceLocation, _ condition: () -> Bool
) async throws {
    for _ in 0..<500 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
    try #require(condition(), comment, sourceLocation: sourceLocation)
}

@MainActor
private final class SimulatedPhone {
    private let listener: NWListener
    private var connection: NWConnection?
    private(set) var received: [String] = []

    var port: UInt16 { listener.port!.rawValue }

    init() async throws {
        let parameters = NWParameters.tcp
        let options = NWProtocolWebSocket.Options()
        options.autoReplyPing = true
        parameters.defaultProtocolStack.applicationProtocols.insert(options, at: 0)
        listener = try NWListener(using: parameters)
        listener.newConnectionHandler = { [weak self] connection in
            MainActor.assumeIsolated {
                self?.connection = connection
                connection.start(queue: .main)
                self?.receive(from: connection)
            }
        }
        listener.start(queue: .main)
        try await waitUntil("simulated phone starts") { listener.state == .ready }
    }

    func send(_ text: String) {
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "text", metadata: [metadata])
        connection?.send(content: Data(text.utf8), contentContext: context, completion: .idempotent)
    }

    func stop() {
        connection?.cancel()
        listener.cancel()
    }

    private func receive(from connection: NWConnection) {
        connection.receiveMessage { [weak self] data, context, _, error in
            let metadata = context?.protocolMetadata(definition: NWProtocolWebSocket.definition)
            let opcode = (metadata as? NWProtocolWebSocket.Metadata)?.opcode
            MainActor.assumeIsolated {
                guard let self, error == nil else { return }
                // Pings also end up here
                if opcode == .text, let data { self.received.append(String(decoding: data, as: UTF8.self)) }
                self.receive(from: connection)
            }
        }
    }
}
