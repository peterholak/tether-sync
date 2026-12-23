import Foundation

// Data model of a connectivity recording, and the calculations done on it.
//
// A recording is a list of timestamped events. Raw measurements are kept, so that
// positions and dropouts can be worked out later from the complete list.

/// `unknown` means the phone was not reachable, so the mobile connection could not be judged.
public enum Quality: String, Codable, CaseIterable, Sendable {
    case good, slow, down, unknown
}

/// Unix timestamp in milliseconds, as stored in the recording files.
public typealias Milliseconds = Int64

extension Date {
    public init(milliseconds: Milliseconds) {
        self.init(timeIntervalSince1970: Double(milliseconds) / 1000)
    }

    public var milliseconds: Milliseconds {
        Milliseconds((timeIntervalSince1970 * 1000).rounded())
    }
}

public struct Position: Equatable, Sendable {
    public var lat: Double
    public var lon: Double

    public init(lat: Double, lon: Double) {
        self.lat = lat
        self.lon = lon
    }
}

public struct Fix: Equatable, Sendable {
    public var t: Milliseconds
    public var lat: Double
    public var lon: Double
    /// Estimated error in metres.
    public var acc: Double?

    public init(t: Milliseconds, lat: Double, lon: Double, acc: Double?) {
        self.t = t
        self.lat = lat
        self.lon = lon
        self.acc = acc
    }
}

public enum RecordingEvent: Equatable, Sendable {
    case start(t: Milliseconds, name: String)
    case sample(t: Milliseconds, quality: Quality, pingMs: Int?)
    case speed(t: Milliseconds, kbps: Int)
    case fix(Fix)
    case signal(t: Milliseconds, dbm: Int, status: String, network: String)
    case end(t: Milliseconds)
}

extension RecordingEvent: Codable {
    private enum Kind: String, Codable {
        case start, sample, speed, fix, signal, end
    }

    private enum CodingKeys: String, CodingKey {
        case type, version, t, name, quality, pingMs, kbps, lat, lon, acc, dbm, status, network
    }

    public init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        let t = try values.decode(Milliseconds.self, forKey: .t)
        switch try values.decode(Kind.self, forKey: .type) {
        case .start:
            self = .start(t: t, name: try values.decode(String.self, forKey: .name))
        case .sample:
            self = .sample(
                t: t,
                quality: try values.decode(Quality.self, forKey: .quality),
                pingMs: try values.decodeIfPresent(Int.self, forKey: .pingMs)
            )
        case .speed:
            self = .speed(t: t, kbps: try values.decode(Int.self, forKey: .kbps))
        case .fix:
            self = .fix(Fix(
                t: t,
                lat: try values.decode(Double.self, forKey: .lat),
                lon: try values.decode(Double.self, forKey: .lon),
                acc: try values.decodeIfPresent(Double.self, forKey: .acc)
            ))
        case .signal:
            self = .signal(
                t: t,
                dbm: try values.decode(Int.self, forKey: .dbm),
                status: try values.decode(String.self, forKey: .status),
                network: try values.decode(String.self, forKey: .network)
            )
        case .end:
            self = .end(t: t)
        }
    }

    public func encode(to encoder: any Encoder) throws {
        var values = encoder.container(keyedBy: CodingKeys.self)
        switch self {
        case let .start(t, name):
            try values.encode(Kind.start, forKey: .type)
            try values.encode(1, forKey: .version)
            try values.encode(t, forKey: .t)
            try values.encode(name, forKey: .name)
        case let .sample(t, quality, pingMs):
            try values.encode(Kind.sample, forKey: .type)
            try values.encode(t, forKey: .t)
            try values.encode(quality, forKey: .quality)
            try values.encode(pingMs, forKey: .pingMs)
        case let .speed(t, kbps):
            try values.encode(Kind.speed, forKey: .type)
            try values.encode(t, forKey: .t)
            try values.encode(kbps, forKey: .kbps)
        case let .fix(fix):
            try values.encode(Kind.fix, forKey: .type)
            try values.encode(fix.t, forKey: .t)
            try values.encode(fix.lat, forKey: .lat)
            try values.encode(fix.lon, forKey: .lon)
            try values.encode(fix.acc, forKey: .acc)
        case let .signal(t, dbm, status, network):
            try values.encode(Kind.signal, forKey: .type)
            try values.encode(t, forKey: .t)
            try values.encode(dbm, forKey: .dbm)
            try values.encode(status, forKey: .status)
            try values.encode(network, forKey: .network)
        case let .end(t):
            try values.encode(Kind.end, forKey: .type)
            try values.encode(t, forKey: .t)
        }
    }
}

/// A stretch of time with the same quality.
public struct Segment: Equatable, Sendable {
    public var quality: Quality
    public var start: Milliseconds
    public var end: Milliseconds
    public var from: Position?
    public var to: Position?
    /// The mobile networks that the phone was on, such as "LTE" or "No signal".
    public var networks: [String] = []

    public var duration: Milliseconds { end - start }
}

/// A stretch of the route with the same quality, as a line that can be drawn on a map.
public struct RouteStretch: Equatable, Sendable {
    public var quality: Quality
    public var start: Milliseconds
    public var end: Milliseconds
    public var points: [Position]

    public var duration: Milliseconds { end - start }
}

public struct RecordingSummary: Equatable, Sendable {
    public var name: String
    public var start: Milliseconds
    public var end: Milliseconds
    /// Total time spent in each state.
    public var totals: [Quality: Milliseconds]
    public var dropouts: [Segment]
    public var fixCount: Int

    public var duration: Milliseconds { end - start }
}

private let slowPingMs = 500
private let slowKbps = 1000
/// Samples further apart than this mean that the laptop was asleep.
private let maxSampleGap: Milliseconds = 15_000
/// GPS can be missing for a while in a tunnel, so join the fixes on both sides of it.
private let maxInterpolationGap: Milliseconds = 10 * 60_000
private let maxNearestFix: Milliseconds = 60_000
/// Fixes less accurate than this come from cell towers, and would make the route zigzag.
private let maxFixError = 500.0

public func classify(pingMs: Int?, recentKbps: Int?) -> Quality {
    guard let pingMs else { return .down }
    if pingMs > slowPingMs { return .slow }
    if let recentKbps, recentKbps < slowKbps { return .slow }
    return .good
}

/// Parses the contents of a recording file. Skips lines cut short by a crash.
public func parseRecording(_ contents: Data) -> [RecordingEvent] {
    let decoder = JSONDecoder()
    return contents.split(separator: UInt8(ascii: "\n")).compactMap { line in
        try? decoder.decode(RecordingEvent.self, from: line)
    }
}

private func usableFixes(_ events: [RecordingEvent]) -> [Fix] {
    events
        .compactMap { event in
            guard case let .fix(fix) = event, (fix.acc ?? 0) <= maxFixError else { return nil }
            return fix
        }
        .sorted { $0.t < $1.t }
}

private func endTime(_ events: [RecordingEvent]) -> Milliseconds? {
    for case let .end(t) in events { return t }
    return nil
}

/// Estimates the position at a time. `fixes` must be sorted by time.
public func position(at t: Milliseconds, in fixes: [Fix]) -> Position? {
    let nextIndex = fixes.firstIndex { $0.t >= t } ?? fixes.endIndex
    let next = nextIndex < fixes.endIndex ? fixes[nextIndex] : nil
    let previous = nextIndex > fixes.startIndex ? fixes[nextIndex - 1] : nil

    if let previous, let next, next.t - previous.t <= maxInterpolationGap {
        let ratio = Double(t - previous.t) / Double(next.t - previous.t)
        return Position(
            lat: previous.lat + (next.lat - previous.lat) * ratio,
            lon: previous.lon + (next.lon - previous.lon) * ratio
        )
    }

    return [previous, next]
        .compactMap { $0 }
        .filter { abs($0.t - t) <= maxNearestFix }
        .min { abs($0.t - t) < abs($1.t - t) }
        .map { Position(lat: $0.lat, lon: $0.lon) }
}

/// Joins consecutive samples of the same quality into stretches with a position at each end.
public func segments(of events: [RecordingEvent]) -> [Segment] {
    let samples: [(t: Milliseconds, quality: Quality)] = events.compactMap { event in
        guard case let .sample(t, quality, _) = event else { return nil }
        return (t, quality)
    }
    let end = endTime(events)
    let fixes = usableFixes(events)

    var segments: [Segment] = []
    for (i, sample) in samples.enumerated() {
        let until = i + 1 < samples.count ? samples[i + 1].t : end ?? sample.t
        guard until > sample.t else { continue }
        let quality = until - sample.t > maxSampleGap ? .unknown : sample.quality
        if segments.last?.quality == quality {
            segments[segments.count - 1].end = until
        } else {
            segments.append(Segment(quality: quality, start: sample.t, end: until))
        }
    }

    let networks: [(t: Milliseconds, label: String)] = events.compactMap { event in
        guard case let .signal(t, dbm, status, network) = event else { return nil }
        let signal = Signal(dbm: dbm, status: status, type: network)
        return (t, signal.inService ? signal.networkLabel ?? "Unknown network type" : signal.label)
    }

    for i in segments.indices {
        let before = networks.last { $0.t <= segments[i].start }
        let during = networks.filter { $0.t > segments[i].start && $0.t < segments[i].end }
        for (_, label) in [before].compactMap({ $0 }) + during where !segments[i].networks.contains(label) {
            segments[i].networks.append(label)
        }
        segments[i].from = position(at: segments[i].start, in: fixes)
        segments[i].to = position(at: segments[i].end, in: fixes)
    }
    return segments
}

/// Works out the travelled route. Leaves out stretches where the position isn't known.
public func route(of events: [RecordingEvent]) -> [RouteStretch] {
    let fixes = usableFixes(events)
    var route: [RouteStretch] = []

    for segment in segments(of: events) {
        var timed = fixes
            .filter { $0.t > segment.start && $0.t < segment.end }
            .map { (t: $0.t, position: Position(lat: $0.lat, lon: $0.lon)) }
        if let from = segment.from { timed.insert((segment.start, from), at: 0) }
        if let to = segment.to { timed.append((segment.end, to)) }

        // Don't draw a straight line across a long time without a position
        var previousTime: Milliseconds?
        for (t, position) in timed {
            if let previousTime, t - previousTime <= maxInterpolationGap {
                route[route.count - 1].points.append(position)
            } else {
                route.append(RouteStretch(
                    quality: segment.quality, start: segment.start, end: segment.end, points: [position]
                ))
            }
            previousTime = t
        }
    }
    return route
}

/// Returns nil if the events don't start with a `start` event, so aren't a recording.
public func summarize(_ events: [RecordingEvent]) -> RecordingSummary? {
    guard case let .start(start, name) = events.first else { return nil }

    let segments = segments(of: events)
    return RecordingSummary(
        name: name,
        start: start,
        end: endTime(events) ?? segments.last?.end ?? start,
        totals: segments.reduce(into: [:]) { $0[$1.quality, default: 0] += $1.duration },
        dropouts: segments.filter { $0.quality == .down },
        fixCount: events.count { if case .fix = $0 { true } else { false } }
    )
}
