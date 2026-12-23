import Darwin
import Foundation
import Network
import TetherSyncCore

/// Waits for phones to announce themselves, by UDP broadcast or over a direct TCP connection.
/// The latter is for the Android emulator, which can't broadcast to the Mac.
@MainActor
final class DiscoveryListener {
    private let port: UInt16
    private let secret: String
    private let onPhoneFound: (_ host: String, _ port: UInt16) -> Void
    private var udpSource: (any DispatchSourceRead)?
    private var tcpListener: NWListener?

    init(port: UInt16, secret: String, onPhoneFound: @escaping (_ host: String, _ port: UInt16) -> Void) {
        self.port = port
        self.secret = secret
        self.onPhoneFound = onPhoneFound
    }

    /// Throws if the port can't be used, for example because another copy of the app is running.
    func start() throws {
        try startUDP()
        startTCP()
    }

    func stop() {
        udpSource?.cancel()
        udpSource = nil
        tcpListener?.cancel()
        tcpListener = nil
    }

    // Uses a plain socket, because the Network framework doesn't support receiving broadcasts
    private func startUDP() throws {
        let descriptor = socket(AF_INET, SOCK_DGRAM, 0)
        guard descriptor >= 0 else { throw POSIXError.current }

        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = port.bigEndian
        address.sin_addr.s_addr = INADDR_ANY
        let result = withUnsafePointer(to: address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(descriptor, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard result == 0, fcntl(descriptor, F_SETFL, O_NONBLOCK) == 0 else {
            let error = POSIXError.current
            close(descriptor)
            throw error
        }

        let source = DispatchSource.makeReadSource(fileDescriptor: descriptor, queue: .main)
        source.setEventHandler { [weak self] in
            MainActor.assumeIsolated {
                while let (message, host) = receiveDatagram(from: descriptor) {
                    self?.handle(message, from: host)
                }
            }
        }
        source.setCancelHandler { close(descriptor) }
        source.activate()
        udpSource = source
    }

    private func startTCP() {
        guard let port = NWEndpoint.Port(rawValue: port),
              let listener = try? NWListener(using: .tcp, on: port) else { return }
        listener.newConnectionHandler = { [weak self] connection in
            MainActor.assumeIsolated { self?.receiveHello(from: connection) }
        }
        listener.start(queue: .main)
        tcpListener = listener
    }

    private func receiveHello(from connection: NWConnection) {
        connection.start(queue: .main)
        connection.receive(minimumIncompleteLength: 1, maximumLength: 1024) { [weak self] data, _, _, _ in
            MainActor.assumeIsolated {
                if let data, case let .hostPort(host, _) = connection.endpoint {
                    self?.handle(String(decoding: data, as: UTF8.self), from: "\(host)")
                }
                connection.cancel()
            }
        }
        Task {
            try? await Task.sleep(for: .seconds(5))
            connection.cancel()
        }
    }

    private func handle(_ message: String, from host: String) {
        guard let hello = Hello(message) else { return }
        guard hello.secret == secret else {
            log.warning("Ignored a phone with a different secret at \(host)")
            return
        }
        onPhoneFound(host, hello.port)
    }
}

/// Returns nil when there are no more datagrams to read.
private func receiveDatagram(from descriptor: Int32) -> (message: String, host: String)? {
    var buffer = [UInt8](repeating: 0, count: 1024)
    var address = sockaddr_in()
    var addressLength = socklen_t(MemoryLayout<sockaddr_in>.size)
    let count = withUnsafeMutablePointer(to: &address) {
        $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
            recvfrom(descriptor, &buffer, buffer.count, 0, $0, &addressLength)
        }
    }
    guard count >= 0, let host = inet_ntoa(address.sin_addr) else { return nil }
    return (String(decoding: buffer.prefix(count), as: UTF8.self), String(cString: host))
}

private extension POSIXError {
    static var current: POSIXError { POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
}
