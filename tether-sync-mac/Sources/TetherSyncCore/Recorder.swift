import Foundation
import Observation

/// Records the quality of the internet connection along with the phone's location and signal.
/// Each recording is a separate file with one JSON event per line, written as it happens.
@MainActor
@Observable
public final class Recorder {
    /// The checks a recording is made of.
    public struct Probes: Sendable {
        /// Returns false if the phone itself does not respond over the hotspot.
        public var pingPhone: @MainActor () async -> Bool
        /// Returns the response time in milliseconds, or nil if the internet does not respond.
        public var pingInternet: @MainActor () async -> Int?
        /// Returns the speed in kbit/s, or nil if it could not be measured.
        public var measureSpeed: @MainActor () async -> Int?

        public init(
            pingPhone: @escaping @MainActor () async -> Bool,
            pingInternet: @escaping @MainActor () async -> Int?,
            measureSpeed: @escaping @MainActor () async -> Int?
        ) {
            self.pingPhone = pingPhone
            self.pingInternet = pingInternet
            self.measureSpeed = measureSpeed
        }
    }

    private struct Session {
        let url: URL
        let file: FileHandle
        let startedAt: Date
        var quality: Quality?
        var pingMs: Int?
        var speed: (time: Date, kbps: Int)?
        var lastSpeedAttempt = Date.distantPast
        var lastFixTime = Date.distantPast
    }

    private static let speedInterval: TimeInterval = 30
    /// How long a speed measurement still says something about the current connection.
    private static let speedValidity: TimeInterval = 45

    public let store: RecordingStore
    private let probes: Probes
    private let sampleInterval: TimeInterval
    private var session: Session?
    private var sampling: Task<Void, Never>?

    /// Called whenever a recording ends, with the error if it could not be written.
    @ObservationIgnored public var onStop: ((_ error: (any Error)?) -> Void)?

    public init(store: RecordingStore, probes: Probes, sampleInterval: TimeInterval = 3) {
        self.store = store
        self.probes = probes
        self.sampleInterval = sampleInterval
    }

    public var isRecording: Bool { session != nil }
    public var startedAt: Date? { session?.startedAt }
    /// Nil when not recording, or before the first check has finished.
    public var quality: Quality? { session?.quality }
    public var pingMs: Int? { session?.pingMs }
    public var currentFile: URL? { session?.url }

    public var recentKbps: Int? {
        guard let speed = session?.speed, Date.now.timeIntervalSince(speed.time) <= Self.speedValidity else {
            return nil
        }
        return speed.kbps
    }

    public func start(name: String) throws {
        guard session == nil else { return }

        let now = Date.now
        let url = try store.createFile(at: now)
        let file = try FileHandle(forWritingTo: url)
        session = Session(url: url, file: file, startedAt: now)
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        append(.start(t: now.milliseconds, name: trimmedName))

        sampling = Task { [weak self] in
            while !Task.isCancelled, let interval = self?.sampleInterval {
                let next = ContinuousClock.now + .seconds(interval)
                await self?.sample()
                try? await Task.sleep(until: next, clock: .continuous)
            }
        }
    }

    public func stop() {
        guard isRecording else { return }
        append(.end(t: Date.now.milliseconds))
        if isRecording { finish(error: nil) }
    }

    /// Adds a location or signal update from the phone to the current recording.
    public func handle(_ update: StatusUpdate) {
        guard let session else { return }
        switch update {
        case let .location(location?):
            // The phone repeats old locations
            guard location.time > session.lastFixTime else { return }
            self.session?.lastFixTime = location.time
            append(.fix(Fix(t: location.time.milliseconds, lat: location.lat, lon: location.lon, acc: location.acc)))
        case let .signal(signal):
            append(.signal(t: Date.now.milliseconds, dbm: signal.dbm, status: signal.status, network: signal.type))
        case .location(nil), .battery:
            break
        }
    }

    private func sample() async {
        let time = Date.now
        async let phoneResponse = probes.pingPhone()
        async let internetResponse = probes.pingInternet()
        let (phoneResponds, internetPingMs) = await (phoneResponse, internetResponse)
        // The recording may have been stopped during the check
        guard !Task.isCancelled, let session else { return }

        let pingMs = phoneResponds ? internetPingMs : nil
        let quality = phoneResponds ? classify(pingMs: pingMs, recentKbps: recentKbps) : .unknown
        self.session?.quality = quality
        self.session?.pingMs = pingMs
        append(.sample(t: time.milliseconds, quality: quality, pingMs: pingMs))

        if pingMs != nil, time.timeIntervalSince(session.lastSpeedAttempt) >= Self.speedInterval {
            self.session?.lastSpeedAttempt = time
            Task { await sampleSpeed(for: session.url) }
        }
    }

    private func sampleSpeed(for url: URL) async {
        guard let kbps = await probes.measureSpeed(), session?.url == url else { return }
        let now = Date.now
        session?.speed = (now, kbps)
        append(.speed(t: now.milliseconds, kbps: kbps))
    }

    /// Ends the recording if it can't be written, for example because the disk is full.
    private func append(_ event: RecordingEvent) {
        guard let session else { return }
        do {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
            try session.file.write(contentsOf: encoder.encode(event) + Data("\n".utf8))
        } catch {
            finish(error: error)
        }
    }

    private func finish(error: (any Error)?) {
        sampling?.cancel()
        sampling = nil
        try? session?.file.close()
        session = nil
        onStop?(error)
    }
}
