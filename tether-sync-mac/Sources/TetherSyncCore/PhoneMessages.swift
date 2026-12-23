import Foundation

/// The message a phone sends to announce itself, `HELLO port=<port> secret=<secret>`.
public struct Hello: Equatable, Sendable {
    public var port: UInt16
    public var secret: String

    public init?(_ message: String) {
        let words = message.split(whereSeparator: \.isWhitespace)
        guard words.first == "HELLO" else { return nil }

        var fields: [Substring: Substring] = [:]
        for word in words.dropFirst() {
            let parts = word.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            if parts.count == 2 { fields[parts[0]] = parts[1] }
        }
        guard let port = fields["port"].flatMap({ UInt16($0) }), port > 0, let secret = fields["secret"] else {
            return nil
        }
        self.port = port
        self.secret = String(secret)
    }
}

/// The raw value is what's sent to the phone.
public enum PhoneCommand: String, Sendable {
    case locate = "LOCATE"
    case trackStart = "TRACK_START"
    case trackStop = "TRACK_STOP"

    // The phone looks for this exact text, so it can't contain spaces
    public var json: String { #"{"cmd":"\#(rawValue)"}"# }
}

public struct Battery: Decodable, Equatable, Sendable {
    public var level: Int
    public var charging: Bool
}

public struct PhoneLocation: Equatable, Sendable {
    public var lat: Double
    public var lon: Double
    /// Estimated error in metres.
    public var acc: Double?
    public var time: Date
}

public struct Signal: Decodable, Equatable, Sendable {
    public var dbm: Int
    public var status: String
    public var type: String

    public init(dbm: Int, status: String, type: String) {
        self.dbm = dbm
        self.status = status
        self.type = type
    }

    public var inService: Bool { status == "IN_SERVICE" || status == "ROAMING" }

    /// The phone sends 0 or a very low number when it can't read the strength.
    public var strength: Int? { inService && dbm < 0 && dbm > -200 ? dbm : nil }

    /// Based on typical LTE signal strengths.
    public var quality: Quality {
        if let strength { return strength >= -90 ? .good : strength >= -105 ? .slow : .down }
        if inService { return .good }
        return ["OUT_OF_SERVICE", "EMERGENCY_ONLY", "POWER_OFF"].contains(status) ? .down : .unknown
    }

    public var label: String {
        if let strength { return strength >= -90 ? "Strong" : strength >= -105 ? "Fair" : "Weak" }
        if inService { return "Connected" }
        return switch status {
        case "OUT_OF_SERVICE": "No signal"
        case "EMERGENCY_ONLY": "Emergency calls only"
        case "POWER_OFF": "Mobile network is off"
        default: "Unknown"
        }
    }

    public var networkLabel: String? {
        guard inService else { return nil }
        return switch type {
        case "5G_NR": "5G"
        case "LTE", "3G", "2G": type
        default: nil
        }
    }
}

public enum StatusUpdate: Equatable, Sendable {
    case battery(Battery)
    /// Nil when the phone has no location, in which case it sends zeros without a timestamp.
    case location(PhoneLocation?)
    case signal(Signal)
}

extension StatusUpdate: Decodable {
    private enum CodingKeys: String, CodingKey {
        case evt, battery, location, signal
    }

    private struct RawLocation: Decodable {
        var lat: Double
        var lon: Double
        var acc: Double?
        var timestamp: String?
    }

    public init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        switch try values.decode(String.self, forKey: .evt) {
        case "BATTERY":
            self = .battery(try values.decode(Battery.self, forKey: .battery))
        case "LOC":
            let raw = try values.decode(RawLocation.self, forKey: .location)
            self = .location(raw.timestamp.flatMap(parseISO8601).map {
                PhoneLocation(lat: raw.lat, lon: raw.lon, acc: raw.acc, time: $0)
            })
        case "SIGNAL":
            self = .signal(try values.decode(Signal.self, forKey: .signal))
        case let evt:
            throw DecodingError.dataCorruptedError(
                forKey: .evt, in: values, debugDescription: "Unknown event \(evt)"
            )
        }
    }
}

/// Reads times with or without fractions of a second. The phone leaves them out when they're zero.
func parseISO8601(_ string: String) -> Date? {
    (try? Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse(string))
        ?? (try? Date.ISO8601FormatStyle().parse(string))
}
