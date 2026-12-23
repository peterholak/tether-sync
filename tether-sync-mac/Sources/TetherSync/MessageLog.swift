import Foundation

/// Everything exchanged with the phone since the app was opened, for the raw data export.
@MainActor
final class MessageLog {
    enum Direction: String {
        case received, sent
    }

    private let startTime = Date.now
    private var entries: [[String: Any]] = []

    /// `json` is a message as it was sent or received.
    func add(_ direction: Direction, json: Data) {
        guard let data = try? JSONSerialization.jsonObject(with: json) else { return }
        add(direction, data)
    }

    func addEvent(_ event: String, reason: String? = nil) {
        var data = ["event": event]
        data["reason"] = reason
        add(.received, data)
    }

    private func add(_ direction: Direction, _ data: Any) {
        entries.append(["timestamp": Self.format(.now), "direction": direction.rawValue, "data": data])
    }

    func export() throws -> Data {
        let contents: [String: Any] = [
            "sessionStartTime": Self.format(startTime),
            "exportTime": Self.format(.now),
            "log": entries,
        ]
        return try JSONSerialization.data(withJSONObject: contents, options: [.prettyPrinted, .sortedKeys])
    }

    var suggestedFileName: String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyyMMdd_HHmmss"
        return "tether-sync-data_localtime_\(formatter.string(from: startTime))_to_\(formatter.string(from: .now)).json"
    }

    private static func format(_ date: Date) -> String {
        date.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true))
    }
}
