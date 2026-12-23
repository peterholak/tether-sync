import Foundation
import Network
import TetherSyncCore

/// Checks whether the internet responds, with a tiny DNS query to each server.
///
/// The queries go straight to the servers over new sockets, unlike normal lookups, which can be
/// answered from a cache or hang for long when offline.
final class InternetPing: @unchecked Sendable { // All state is only used on `queue`
    private static let servers: [NWEndpoint.Host] = ["1.1.1.1", "8.8.8.8"]
    private static let timeout = 3.0
    /// A lost packet makes the response slow, but doesn't count as a dropout.
    private static let sendTimes = [0.0, 1.0, 2.0]

    private let queue = DispatchQueue(label: "InternetPing")
    private var connections: [NWConnection] = []
    private var continuation: CheckedContinuation<Int?, Never>?

    /// Returns the fastest response time in milliseconds, or nil if nothing responded.
    static func run() async -> Int? {
        let ping = InternetPing()
        return await withCheckedContinuation { continuation in
            ping.queue.async { ping.start(continuation) }
        }
    }

    private func start(_ continuation: CheckedContinuation<Int?, Never>) {
        self.continuation = continuation
        let startTime = ContinuousClock.now
        connections = Self.servers.map { server in
            let connection = NWConnection(host: server, port: 53, using: .udp)
            let query = DNSQuery()
            connection.receiveMessage { data, _, _, _ in
                guard let data, query.isAnswered(by: data) else { return }
                self.finish(Int((startTime.duration(to: .now) / .milliseconds(1)).rounded()))
            }
            connection.start(queue: queue)
            for time in Self.sendTimes {
                queue.asyncAfter(deadline: .now() + time) {
                    guard self.continuation != nil else { return }
                    connection.send(content: query.packet, completion: .idempotent)
                }
            }
            return connection
        }
        queue.asyncAfter(deadline: .now() + Self.timeout) { self.finish(nil) }
    }

    private func finish(_ milliseconds: Int?) {
        continuation?.resume(returning: milliseconds)
        continuation = nil
        connections.forEach { $0.cancel() }
        connections = []
    }
}
