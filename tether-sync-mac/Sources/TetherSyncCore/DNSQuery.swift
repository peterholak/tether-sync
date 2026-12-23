import Foundation

/// A minimal DNS query for the address of example.com, used to check that the internet responds.
public struct DNSQuery: Sendable {
    private let id: UInt16

    public init(id: UInt16 = .random(in: .min ... .max)) {
        self.id = id
    }

    public var packet: Data {
        var packet = Data([UInt8(id >> 8), UInt8(id & 0xFF)])
        packet.append(contentsOf: [0x01, 0x00]) // Standard query, recursion desired
        packet.append(contentsOf: [0, 1, 0, 0, 0, 0, 0, 0]) // One question
        for label in ["example", "com"] {
            packet.append(UInt8(label.utf8.count))
            packet.append(contentsOf: label.utf8)
        }
        packet.append(contentsOf: [0, 0, 1, 0, 1]) // End of name, type A, class IN
        return packet
    }

    /// Whether the data is a successful response to this query.
    public func isAnswered(by response: Data) -> Bool {
        let header = [UInt8](response.prefix(12))
        return header.count == 12
            && header[0] == UInt8(id >> 8) && header[1] == UInt8(id & 0xFF)
            && header[2] & 0x80 != 0 // Is a response
            && header[3] & 0x0F == 0 // No error
            && (header[6] != 0 || header[7] != 0) // Has an answer
    }
}
